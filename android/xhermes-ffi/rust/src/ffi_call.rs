use crate::dl;
use libc::{c_char, c_void};
use libffi::middle::{arg, Arg, Cif, CodePtr, Type};
use serde_json::{json, Number, Value};
use std::ffi::{CStr, CString};

const MAX_ARGS: usize = 32;

pub fn make_error_json(msg: &str) -> String {
    json!({
        "ok": false,
        "error": msg,
    })
    .to_string()
}

fn make_ok_value(val: Value) -> String {
    json!({
        "ok": true,
        "value": val,
    })
    .to_string()
}

fn f64_to_json(v: f64) -> Value {
    if v.is_finite() {
        Number::from_f64(v).map(Value::Number).unwrap_or(Value::Null)
    } else {
        Value::Null
    }
}

/// Parses a flat JSON array of primitives/strings (from JSI `JSON.stringify`)
/// into stringified argument tokens, handling UTF-16 surrogates, numbers,
/// booleans, and `null` cleanly via `serde_json`.
pub fn parse_json_flat_array(raw: &str) -> Result<Vec<String>, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(Vec::new());
    }
    let parsed: Value =
        serde_json::from_str(trimmed).map_err(|e| format!("Invalid JSON array: {e}"))?;
    let arr = parsed
        .as_array()
        .ok_or_else(|| "Expected JSON array for FFI arguments".to_owned())?;

    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        match item {
            Value::Null => out.push("0".to_owned()),
            Value::Bool(b) => out.push(if *b { "true" } else { "false" }.to_owned()),
            Value::Number(n) => out.push(n.to_string()),
            Value::String(s) => out.push(s.clone()),
            other => out.push(other.to_string()),
        }
    }
    Ok(out)
}

/// Parses signed integer strings in decimal, `0x`/`-0x` hex, or `0o` octal.
pub fn parse_i64(raw: &str) -> Result<i64, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Ok(0);
    }
    if let Some(hex) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        return u64::from_str_radix(hex, 16)
            .map(|v| v as i64)
            .map_err(|e| format!("Invalid hex i64 '{raw}': {e}"));
    }
    if let Some(hex) = s.strip_prefix("-0x").or_else(|| s.strip_prefix("-0X")) {
        let mag = u64::from_str_radix(hex, 16)
            .map_err(|e| format!("Invalid signed hex i64 '{raw}': {e}"))?;
        if mag == (i64::MAX as u64) + 1 {
            return Ok(i64::MIN);
        }
        if mag <= i64::MAX as u64 {
            return Ok(-(mag as i64));
        }
        return Err(format!("Signed hex i64 overflow '{raw}'"));
    }
    if let Some(oct) = s.strip_prefix("0o").or_else(|| s.strip_prefix("0O")) {
        return i64::from_str_radix(oct, 8)
            .map_err(|e| format!("Invalid octal i64 '{raw}': {e}"));
    }
    if let Ok(v) = s.parse::<i64>() {
        return Ok(v);
    }
    if let Ok(f) = s.parse::<f64>() {
        if f.is_finite() {
            return Ok(f as i64);
        }
    }
    Err(format!("Invalid i64 value '{raw}'"))
}

/// Parses unsigned 64-bit integer / pointer strings safely so ARM64 TBI tagged
/// pointers (e.g. `0xb4000072...` with bit 63 set) never overflow.
pub fn parse_u64(raw: &str) -> Result<u64, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Ok(0);
    }
    if let Some(hex) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        return u64::from_str_radix(hex, 16)
            .map_err(|e| format!("Invalid hex u64/ptr '{raw}': {e}"));
    }
    if let Some(oct) = s.strip_prefix("0o").or_else(|| s.strip_prefix("0O")) {
        return u64::from_str_radix(oct, 8)
            .map_err(|e| format!("Invalid octal u64/ptr '{raw}': {e}"));
    }
    if let Ok(v) = s.parse::<u64>() {
        return Ok(v);
    }
    if let Ok(v) = s.parse::<i64>() {
        return Ok(v as u64);
    }
    Err(format!("Invalid u64/ptr value '{raw}'"))
}

pub fn parse_f64(raw: &str) -> Result<f64, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Ok(0.0);
    }
    s.parse::<f64>()
        .map_err(|e| format!("Invalid f64 value '{raw}': {e}"))
}

pub fn parse_f32(raw: &str) -> Result<f32, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Ok(0.0);
    }
    s.parse::<f32>()
        .map_err(|e| format!("Invalid f32 value '{raw}': {e}"))
}

enum MarshalledArg {
    I8(i8),
    U8(u8),
    I16(i16),
    U16(u16),
    I32(i32),
    U32(u32),
    I64(i64),
    U64(u64),
    Ptr(usize),
    F32(f32),
    F64(f64),
    StrPtr(*const c_char),
}

fn ret_type_to_ffi(ret_type: &str) -> Type {
    match ret_type {
        "void" => Type::void(),
        "bool" => Type::u8(),
        "i32" => Type::i32(),
        "i8" => Type::i8(),
        "u8" => Type::u8(),
        "i16" => Type::i16(),
        "u16" => Type::u16(),
        "u32" => Type::u32(),
        "i64" => Type::i64(),
        "u64" => Type::u64(),
        "ptr" | "str" => Type::pointer(),
        "f32" => Type::f32(),
        "f64" => Type::f64(),
        _ => Type::i32(),
    }
}

/// Invokes a resolved function pointer via `libffi` (`ffi_call`), supporting
/// arbitrary mixed integer/pointer/string/float/double argument lists up to
/// `MAX_ARGS` (32) with full ABI compliance across all 4 Android ABIs.
pub fn invoke_fn_ptr(
    fn_ptr: *mut c_void,
    ret_type: &str,
    arg_types: &[String],
    arg_values: &[String],
) -> String {
    if fn_ptr.is_null() {
        return make_error_json("Function pointer is null");
    }

    let arg_count = arg_types.len();
    if arg_count > MAX_ARGS {
        return make_error_json(&format!("Maximum {MAX_ARGS} arguments supported"));
    }

    // Keep owned CStrings alive across the entire libffi call!
    let mut owned_strings: Vec<CString> = Vec::new();
    let mut ffi_types: Vec<Type> = Vec::with_capacity(arg_count);
    let mut values: Vec<MarshalledArg> = Vec::with_capacity(arg_count);

    for i in 0..arg_count {
        let t = arg_types[i].as_str();
        let v = arg_values.get(i).map(String::as_str).unwrap_or("0");
        match t {
            "str" => {
                let cstr = match CString::new(v) {
                    Ok(c) => c,
                    Err(_) => {
                        let sanitized = v.replace('\0', "");
                        CString::new(sanitized).unwrap_or_default()
                    }
                };
                let ptr = cstr.as_ptr();
                owned_strings.push(cstr);
                ffi_types.push(Type::pointer());
                values.push(MarshalledArg::StrPtr(ptr));
            }
            "bool" => {
                let b: i32 = if v == "true" || v == "1" { 1 } else { 0 };
                ffi_types.push(Type::i32());
                values.push(MarshalledArg::I32(b));
            }
            "i8" => match parse_i64(v) {
                Ok(n) => {
                    ffi_types.push(Type::i8());
                    values.push(MarshalledArg::I8(n as i8));
                }
                Err(e) => return make_error_json(&e),
            },
            "u8" => match parse_u64(v) {
                Ok(n) => {
                    ffi_types.push(Type::u8());
                    values.push(MarshalledArg::U8(n as u8));
                }
                Err(e) => return make_error_json(&e),
            },
            "i16" => match parse_i64(v) {
                Ok(n) => {
                    ffi_types.push(Type::i16());
                    values.push(MarshalledArg::I16(n as i16));
                }
                Err(e) => return make_error_json(&e),
            },
            "u16" => match parse_u64(v) {
                Ok(n) => {
                    ffi_types.push(Type::u16());
                    values.push(MarshalledArg::U16(n as u16));
                }
                Err(e) => return make_error_json(&e),
            },
            "u32" => match parse_u64(v) {
                Ok(n) => {
                    ffi_types.push(Type::u32());
                    values.push(MarshalledArg::U32(n as u32));
                }
                Err(e) => return make_error_json(&e),
            },
            "i64" => match parse_i64(v) {
                Ok(n) => {
                    ffi_types.push(Type::i64());
                    values.push(MarshalledArg::I64(n));
                }
                Err(e) => return make_error_json(&e),
            },
            "u64" => match parse_u64(v) {
                Ok(n) => {
                    ffi_types.push(Type::u64());
                    values.push(MarshalledArg::U64(n));
                }
                Err(e) => return make_error_json(&e),
            },
            "ptr" => match parse_u64(v) {
                Ok(n) => {
                    ffi_types.push(Type::pointer());
                    values.push(MarshalledArg::Ptr(n as usize));
                }
                Err(e) => return make_error_json(&e),
            },
            "f32" => match parse_f32(v) {
                Ok(f) => {
                    ffi_types.push(Type::f32());
                    values.push(MarshalledArg::F32(f));
                }
                Err(e) => return make_error_json(&e),
            },
            "f64" => match parse_f64(v) {
                Ok(f) => {
                    ffi_types.push(Type::f64());
                    values.push(MarshalledArg::F64(f));
                }
                Err(e) => return make_error_json(&e),
            },
            _ => match parse_i64(v) {
                Ok(n) => {
                    ffi_types.push(Type::i32());
                    values.push(MarshalledArg::I32(n as i32));
                }
                Err(e) => return make_error_json(&e),
            },
        }
    }

    let ffi_args: Vec<Arg> = values
        .iter()
        .map(|v| match v {
            MarshalledArg::I8(x) => arg(x),
            MarshalledArg::U8(x) => arg(x),
            MarshalledArg::I16(x) => arg(x),
            MarshalledArg::U16(x) => arg(x),
            MarshalledArg::I32(x) => arg(x),
            MarshalledArg::U32(x) => arg(x),
            MarshalledArg::I64(x) => arg(x),
            MarshalledArg::U64(x) => arg(x),
            MarshalledArg::Ptr(x) => arg(x),
            MarshalledArg::F32(x) => arg(x),
            MarshalledArg::F64(x) => arg(x),
            MarshalledArg::StrPtr(x) => arg(x),
        })
        .collect();

    let cif = Cif::new(ffi_types, ret_type_to_ffi(ret_type));
    let code = CodePtr(fn_ptr);

    // Note: For integer return types narrower than `ffi_arg`/`ffi_sarg` (`usize`/`isize`),
    // `libffi` writes a full register-width word into the return slot. Receiving as
    // `isize`/`usize` and narrowing avoids any return-buffer overflow on 64-bit targets.
    let result = unsafe {
        match ret_type {
            "void" => {
                cif.call::<()>(code, &ffi_args);
                make_ok_value(Value::Null)
            }
            "bool" => {
                let raw: usize = cif.call(code, &ffi_args);
                make_ok_value(Value::Bool((raw as u8) != 0))
            }
            "i8" => {
                let raw: isize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as i8))
            }
            "u8" => {
                let raw: usize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as u8))
            }
            "i16" => {
                let raw: isize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as i16))
            }
            "u16" => {
                let raw: usize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as u16))
            }
            "u32" => {
                let raw: usize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as u32))
            }
            "i64" => {
                let res: i64 = cif.call(code, &ffi_args);
                const MAX_SAFE: i64 = 9_007_199_254_740_991;
                if res > MAX_SAFE || res < -MAX_SAFE {
                    make_ok_value(Value::String(res.to_string()))
                } else {
                    make_ok_value(json!(res))
                }
            }
            "u64" => {
                let res: u64 = cif.call(code, &ffi_args);
                const MAX_SAFE: u64 = 9_007_199_254_740_991;
                if res > MAX_SAFE {
                    make_ok_value(Value::String(format!("0x{res:x}")))
                } else {
                    make_ok_value(json!(res))
                }
            }
            "ptr" => {
                let res: usize = cif.call(code, &ffi_args);
                let as_u64 = res as u64;
                const MAX_SAFE: u64 = 9_007_199_254_740_991;
                if as_u64 > MAX_SAFE {
                    make_ok_value(Value::String(format!("0x{as_u64:x}")))
                } else {
                    make_ok_value(json!(as_u64))
                }
            }
            "f64" => {
                let res: f64 = cif.call(code, &ffi_args);
                make_ok_value(f64_to_json(res))
            }
            "f32" => {
                let res: f32 = cif.call(code, &ffi_args);
                make_ok_value(f64_to_json(res as f64))
            }
            "str" => {
                let res: *const c_char = cif.call(code, &ffi_args);
                if res.is_null() {
                    make_ok_value(Value::Null)
                } else {
                    let s = CStr::from_ptr(res).to_string_lossy().into_owned();
                    make_ok_value(Value::String(s))
                }
            }
            _ => {
                let raw: isize = cif.call(code, &ffi_args);
                make_ok_value(json!(raw as i32))
            }
        }
    };

    drop(owned_strings);
    result
}

pub fn call_symbol(
    lib_path: &str,
    sym_name: &str,
    ret_type: &str,
    arg_types: &[String],
    arg_values: &[String],
) -> String {
    let fn_ptr: *mut c_void = match dl::open_lib(lib_path).and_then(|h| dl::resolve_symbol(h, sym_name)) {
        Ok(p) => p,
        Err(dl_err) => match crate::introspect::get_symbol_ptr(lib_path, sym_name) {
            Ok(addr) if addr != 0 => addr as *mut c_void,
            _ => return make_error_json(&dl_err),
        },
    };

    invoke_fn_ptr(fn_ptr, ret_type, arg_types, arg_values)
}

#[cfg(test)]
mod tests {
    use super::*;

    extern "C" fn test_sum(a: i32, b: i32) -> i32 {
        a + b
    }

    extern "C" fn test_mixed_signature(
        label: *const c_char,
        scale: f64,
        count: i32,
        bias: f32,
        flag: i32,
        extra: u64,
    ) -> f64 {
        let len = if label.is_null() {
            0
        } else {
            unsafe { CStr::from_ptr(label).to_bytes().len() }
        };
        let base = (len as f64) * scale + (count as f64) + (bias as f64) + (extra as f64);
        if flag != 0 {
            base
        } else {
            -base
        }
    }

    extern "C" fn test_12_args(
        a1: i32,
        a2: f64,
        a3: i32,
        a4: f32,
        a5: i64,
        a6: u32,
        a7: i16,
        a8: u8,
        a9: i32,
        a10: f64,
        a11: i32,
        a12: i32,
    ) -> f64 {
        (a1 as f64)
            + a2
            + (a3 as f64)
            + (a4 as f64)
            + (a5 as f64)
            + (a6 as f64)
            + (a7 as f64)
            + (a8 as f64)
            + (a9 as f64)
            + a10
            + (a11 as f64)
            + (a12 as f64)
    }

    extern "C" fn test_echo_str(s: *const c_char) -> *const c_char {
        s
    }

    extern "C" fn test_null_str() -> *const c_char {
        std::ptr::null()
    }

    extern "C" fn test_nan() -> f64 {
        f64::NAN
    }

    #[test]
    fn parses_arm64_tbi_tagged_pointer() {
        let p = parse_u64("0xb40000727a1f67d8").expect("tbi pointer");
        assert_eq!(p, 0xb400_0072_7a1f_67d8_u64);
    }

    #[test]
    fn parses_json_flat_array_unicode_and_primitives() {
        let parsed =
            parse_json_flat_array(r#"["merhaba \u00fc", 42, true, null, -7]"#).expect("valid");
        assert_eq!(parsed, vec!["merhaba ü", "42", "true", "0", "-7"]);
    }

    #[test]
    fn invokes_mixed_str_f64_i32_f32_bool_u64() {
        let out = invoke_fn_ptr(
            test_mixed_signature as *mut c_void,
            "f64",
            &[
                "str".into(),
                "f64".into(),
                "i32".into(),
                "f32".into(),
                "bool".into(),
                "u64".into(),
            ],
            &[
                "XHermes".into(), // len = 7
                "2.5".into(),     // 7 * 2.5 = 17.5
                "10".into(),      // + 10 = 27.5
                "0.5".into(),     // + 0.5 = 28.0
                "true".into(),    // flag = 1
                "100".into(),     // + 100 = 128.0
            ],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["ok"], true);
        assert!((v["value"].as_f64().unwrap() - 128.0).abs() < 1e-9);
    }

    #[test]
    fn invokes_12_mixed_args() {
        let out = invoke_fn_ptr(
            test_12_args as *mut c_void,
            "f64",
            &[
                "i32".into(),
                "f64".into(),
                "i32".into(),
                "f32".into(),
                "i64".into(),
                "u32".into(),
                "i16".into(),
                "u8".into(),
                "i32".into(),
                "f64".into(),
                "i32".into(),
                "i32".into(),
            ],
            &[
                "1".into(),
                "2.5".into(),
                "3".into(),
                "4.5".into(),
                "5".into(),
                "6".into(),
                "7".into(),
                "8".into(),
                "9".into(),
                "10.0".into(),
                "11".into(),
                "12".into(),
            ],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["ok"], true);
        assert!((v["value"].as_f64().unwrap() - 79.0).abs() < 1e-9);
    }

    #[test]
    fn invokes_i32_cstr_and_nan() {
        let out = invoke_fn_ptr(
            test_sum as *mut c_void,
            "i32",
            &["i32".into(), "i32".into()],
            &["19".into(), "23".into()],
        );
        assert_eq!(serde_json::from_str::<Value>(&out).unwrap(), json!({"ok": true, "value": 42}));

        let echo = invoke_fn_ptr(
            test_echo_str as *mut c_void,
            "str",
            &["str".into()],
            &["selam".into()],
        );
        assert_eq!(serde_json::from_str::<Value>(&echo).unwrap(), json!({"ok": true, "value": "selam"}));

        let null_out = invoke_fn_ptr(test_null_str as *mut c_void, "str", &[], &[]);
        assert_eq!(serde_json::from_str::<Value>(&null_out).unwrap(), json!({"ok": true, "value": null}));

        let nan_out = invoke_fn_ptr(test_nan as *mut c_void, "f64", &[], &[]);
        assert_eq!(serde_json::from_str::<Value>(&nan_out).unwrap(), json!({"ok": true, "value": null}));
    }

    #[test]
    fn rejects_more_than_max_args() {
        let out = invoke_fn_ptr(
            test_sum as *mut c_void,
            "i32",
            &vec!["i32".into(); MAX_ARGS + 1],
            &vec!["1".into(); MAX_ARGS + 1],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["ok"], false);
    }

    extern "C" fn test_return_bool_false() -> bool {
        false
    }

    extern "C" fn test_return_bool_true() -> bool {
        true
    }

    extern "C" fn test_return_tbi_u64() -> u64 {
        0xb400_0072_7a1f_67d8
    }

    extern "C" fn test_return_i64_min() -> i64 {
        i64::MIN
    }

    #[test]
    fn parses_i64_min_hex_and_preserves_64bit_and_bool_returns() {
        assert_eq!(parse_i64("-0x8000000000000000").unwrap(), i64::MIN);
        assert!(parse_i64("-0x8000000000000001").is_err());

        let b_false = invoke_fn_ptr(test_return_bool_false as *mut c_void, "bool", &[], &[]);
        assert_eq!(serde_json::from_str::<Value>(&b_false).unwrap(), json!({"ok": true, "value": false}));

        let b_true = invoke_fn_ptr(test_return_bool_true as *mut c_void, "bool", &[], &[]);
        assert_eq!(serde_json::from_str::<Value>(&b_true).unwrap(), json!({"ok": true, "value": true}));

        // ARM64 TBI u64 > 2^53-1 must be encoded as hex string to prevent JS float64 rounding
        let tbi = invoke_fn_ptr(test_return_tbi_u64 as *mut c_void, "u64", &[], &[]);
        assert_eq!(
            serde_json::from_str::<Value>(&tbi).unwrap(),
            json!({"ok": true, "value": "0xb40000727a1f67d8"})
        );

        let min_i64 = invoke_fn_ptr(test_return_i64_min as *mut c_void, "i64", &[], &[]);
        assert_eq!(
            serde_json::from_str::<Value>(&min_i64).unwrap(),
            json!({"ok": true, "value": i64::MIN.to_string()})
        );
    }
}
