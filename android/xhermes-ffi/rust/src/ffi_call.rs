use crate::dl;
use libc::{c_char, c_void};
use serde_json::{json, Number, Value};
use std::ffi::{CStr, CString};

const MAX_ARGS: usize = 8;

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
        return i64::from_str_radix(hex, 16)
            .map(|v| -v)
            .map_err(|e| format!("Invalid signed hex i64 '{raw}': {e}"));
    }
    if let Some(oct) = s.strip_prefix("0o").or_else(|| s.strip_prefix("0O")) {
        return i64::from_str_radix(oct, 8)
            .map_err(|e| format!("Invalid octal i64 '{raw}': {e}"));
    }
    if let Ok(v) = s.parse::<i64>() {
        return Ok(v);
    }
    // Fallback for JS numbers formatted as floats like "42.0"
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

macro_rules! invoke_int_args {
    ($fn_ptr:expr, $args:expr, $ret:ty) => {{
        let p = $fn_ptr;
        let a = $args;
        match a.len() {
            0 => std::mem::transmute::<*mut c_void, extern "C" fn() -> $ret>(p)(),
            1 => std::mem::transmute::<*mut c_void, extern "C" fn(isize) -> $ret>(p)(a[0]),
            2 => std::mem::transmute::<*mut c_void, extern "C" fn(isize, isize) -> $ret>(p)(
                a[0], a[1],
            ),
            3 => std::mem::transmute::<*mut c_void, extern "C" fn(isize, isize, isize) -> $ret>(p)(
                a[0], a[1], a[2],
            ),
            4 => std::mem::transmute::<
                *mut c_void,
                extern "C" fn(isize, isize, isize, isize) -> $ret,
            >(p)(a[0], a[1], a[2], a[3]),
            5 => std::mem::transmute::<
                *mut c_void,
                extern "C" fn(isize, isize, isize, isize, isize) -> $ret,
            >(p)(a[0], a[1], a[2], a[3], a[4]),
            6 => std::mem::transmute::<
                *mut c_void,
                extern "C" fn(isize, isize, isize, isize, isize, isize) -> $ret,
            >(p)(a[0], a[1], a[2], a[3], a[4], a[5]),
            7 => std::mem::transmute::<
                *mut c_void,
                extern "C" fn(isize, isize, isize, isize, isize, isize, isize) -> $ret,
            >(p)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]),
            _ => std::mem::transmute::<
                *mut c_void,
                extern "C" fn(isize, isize, isize, isize, isize, isize, isize, isize) -> $ret,
            >(p)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]),
        }
    }};
}

unsafe fn invoke_f64_args(fn_ptr: *mut c_void, a: &[f64]) -> f64 {
    match a.len() {
        0 => std::mem::transmute::<*mut c_void, extern "C" fn() -> f64>(fn_ptr)(),
        1 => std::mem::transmute::<*mut c_void, extern "C" fn(f64) -> f64>(fn_ptr)(a[0]),
        2 => std::mem::transmute::<*mut c_void, extern "C" fn(f64, f64) -> f64>(fn_ptr)(a[0], a[1]),
        3 => std::mem::transmute::<*mut c_void, extern "C" fn(f64, f64, f64) -> f64>(fn_ptr)(
            a[0], a[1], a[2],
        ),
        4 => std::mem::transmute::<*mut c_void, extern "C" fn(f64, f64, f64, f64) -> f64>(fn_ptr)(
            a[0], a[1], a[2], a[3],
        ),
        5 => std::mem::transmute::<*mut c_void, extern "C" fn(f64, f64, f64, f64, f64) -> f64>(
            fn_ptr,
        )(a[0], a[1], a[2], a[3], a[4]),
        6 => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f64, f64, f64, f64, f64, f64) -> f64,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5]),
        7 => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f64, f64, f64, f64, f64, f64, f64) -> f64,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]),
        _ => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f64, f64, f64, f64, f64, f64, f64, f64) -> f64,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]),
    }
}

unsafe fn invoke_f32_args(fn_ptr: *mut c_void, a: &[f32]) -> f32 {
    match a.len() {
        0 => std::mem::transmute::<*mut c_void, extern "C" fn() -> f32>(fn_ptr)(),
        1 => std::mem::transmute::<*mut c_void, extern "C" fn(f32) -> f32>(fn_ptr)(a[0]),
        2 => std::mem::transmute::<*mut c_void, extern "C" fn(f32, f32) -> f32>(fn_ptr)(a[0], a[1]),
        3 => std::mem::transmute::<*mut c_void, extern "C" fn(f32, f32, f32) -> f32>(fn_ptr)(
            a[0], a[1], a[2],
        ),
        4 => std::mem::transmute::<*mut c_void, extern "C" fn(f32, f32, f32, f32) -> f32>(fn_ptr)(
            a[0], a[1], a[2], a[3],
        ),
        5 => std::mem::transmute::<*mut c_void, extern "C" fn(f32, f32, f32, f32, f32) -> f32>(
            fn_ptr,
        )(a[0], a[1], a[2], a[3], a[4]),
        6 => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f32, f32, f32, f32, f32, f32) -> f32,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5]),
        7 => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f32, f32, f32, f32, f32, f32, f32) -> f32,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]),
        _ => std::mem::transmute::<
            *mut c_void,
            extern "C" fn(f32, f32, f32, f32, f32, f32, f32, f32) -> f32,
        >(fn_ptr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]),
    }
}

/// Invokes a resolved function pointer with marshalled arguments and formats the
/// result as an XHermes JSON envelope (`{"ok":true,"value":...}` or `{"ok":false,"error":...}`).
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

    let mut all_f32 = arg_count > 0;
    let mut all_f64 = arg_count > 0;
    let mut has_any_float = false;

    for t in arg_types {
        match t.as_str() {
            "f32" => {
                all_f64 = false;
                has_any_float = true;
            }
            "f64" => {
                all_f32 = false;
                has_any_float = true;
            }
            _ => {
                all_f32 = false;
                all_f64 = false;
            }
        }
    }

    if all_f64 && ret_type == "f64" {
        let mut d_args = Vec::with_capacity(arg_count);
        for i in 0..arg_count {
            let raw = arg_values.get(i).map(String::as_str).unwrap_or("0");
            match parse_f64(raw) {
                Ok(v) => d_args.push(v),
                Err(e) => return make_error_json(&e),
            }
        }
        let res = unsafe { invoke_f64_args(fn_ptr, &d_args) };
        return make_ok_value(f64_to_json(res));
    }

    if all_f32 && ret_type == "f32" {
        let mut f_args = Vec::with_capacity(arg_count);
        for i in 0..arg_count {
            let raw = arg_values.get(i).map(String::as_str).unwrap_or("0");
            match parse_f32(raw) {
                Ok(v) => f_args.push(v),
                Err(e) => return make_error_json(&e),
            }
        }
        let res = unsafe { invoke_f32_args(fn_ptr, &f_args) };
        return make_ok_value(f64_to_json(res as f64));
    }

    if has_any_float {
        return make_error_json(
            "Mixed int/float argument lists are not supported; use pure f64/f32 or integer/pointer/str args",
        );
    }

    // Keep owned CStrings alive across the native call!
    let mut owned_strings: Vec<CString> = Vec::with_capacity(arg_count);
    let mut int_args: Vec<isize> = Vec::with_capacity(arg_count);

    for i in 0..arg_count {
        let t = arg_types[i].as_str();
        let v = arg_values.get(i).map(String::as_str).unwrap_or("0");
        match t {
            "str" => {
                let cstr = match CString::new(v) {
                    Ok(c) => c,
                    Err(_) => {
                        // Sanitize interior NUL bytes instead of failing silently
                        let sanitized = v.replace('\0', "");
                        CString::new(sanitized).unwrap_or_default()
                    }
                };
                let ptr = cstr.as_ptr() as isize;
                owned_strings.push(cstr);
                int_args.push(ptr);
            }
            "bool" => {
                let b = if v == "true" || v == "1" { 1 } else { 0 };
                int_args.push(b);
            }
            "u64" | "ptr" => match parse_u64(v) {
                Ok(n) => int_args.push(n as isize),
                Err(e) => return make_error_json(&e),
            },
            "i64" => match parse_i64(v) {
                Ok(n) => int_args.push(n as isize),
                Err(e) => return make_error_json(&e),
            },
            _ => match parse_i64(v) {
                Ok(n) => int_args.push((n as i32) as isize),
                Err(e) => return make_error_json(&e),
            },
        }
    }

    let result = unsafe {
        match ret_type {
            "void" => {
                invoke_int_args!(fn_ptr, &int_args, ());
                make_ok_value(Value::Null)
            }
            "bool" => {
                let res = invoke_int_args!(fn_ptr, &int_args, i32);
                make_ok_value(Value::Bool(res != 0))
            }
            "i8" => {
                let res = invoke_int_args!(fn_ptr, &int_args, i8);
                make_ok_value(json!(res))
            }
            "u8" => {
                let res = invoke_int_args!(fn_ptr, &int_args, u8);
                make_ok_value(json!(res))
            }
            "i16" => {
                let res = invoke_int_args!(fn_ptr, &int_args, i16);
                make_ok_value(json!(res))
            }
            "u16" => {
                let res = invoke_int_args!(fn_ptr, &int_args, u16);
                make_ok_value(json!(res))
            }
            "u32" => {
                let res = invoke_int_args!(fn_ptr, &int_args, u32);
                make_ok_value(json!(res))
            }
            "i64" => {
                let res = invoke_int_args!(fn_ptr, &int_args, i64);
                make_ok_value(json!(res))
            }
            "u64" => {
                let res = invoke_int_args!(fn_ptr, &int_args, u64);
                make_ok_value(json!(res))
            }
            "ptr" => {
                let res = invoke_int_args!(fn_ptr, &int_args, usize);
                make_ok_value(json!(res as u64))
            }
            "f64" => {
                let res = invoke_int_args!(fn_ptr, &int_args, f64);
                make_ok_value(f64_to_json(res))
            }
            "f32" => {
                let res = invoke_int_args!(fn_ptr, &int_args, f32);
                make_ok_value(f64_to_json(res as f64))
            }
            "str" => {
                let res = invoke_int_args!(fn_ptr, &int_args, *const c_char);
                if res.is_null() {
                    make_ok_value(Value::Null)
                } else {
                    let s = CStr::from_ptr(res).to_string_lossy().into_owned();
                    make_ok_value(Value::String(s))
                }
            }
            _ => {
                let res = invoke_int_args!(fn_ptr, &int_args, i32);
                make_ok_value(json!(res))
            }
        }
    };

    // Explicitly keep `owned_strings` alive until after the native call completes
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
    let handle = match dl::open_lib(lib_path) {
        Ok(h) => h,
        Err(e) => return make_error_json(&format!("dlopen failed: {e}")),
    };

    let fn_ptr = match dl::resolve_symbol(handle, sym_name) {
        Ok(p) => p,
        Err(e) => return make_error_json(&e),
    };

    invoke_fn_ptr(fn_ptr, ret_type, arg_types, arg_values)
}

#[cfg(test)]
mod tests {
    use super::*;

    extern "C" fn test_sum(a: i32, b: i32) -> i32 {
        a + b
    }

    extern "C" fn test_sum_8(
        a: isize,
        b: isize,
        c: isize,
        d: isize,
        e: isize,
        f: isize,
        g: isize,
        h: isize,
    ) -> i64 {
        (a + b + c + d + e + f + g + h) as i64
    }

    extern "C" fn test_strlen(s: *const c_char) -> i32 {
        if s.is_null() {
            return -1;
        }
        unsafe { CStr::from_ptr(s).to_bytes().len() as i32 }
    }

    extern "C" fn test_echo_str(s: *const c_char) -> *const c_char {
        s
    }

    extern "C" fn test_null_str() -> *const c_char {
        std::ptr::null()
    }

    extern "C" fn test_f64_6(a: f64, b: f64, c: f64, d: f64, e: f64, f: f64) -> f64 {
        a + b + c + d + e + f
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
    fn invokes_i32_and_8_args() {
        let out = invoke_fn_ptr(
            test_sum as *mut c_void,
            "i32",
            &["i32".into(), "i32".into()],
            &["19".into(), "23".into()],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v, json!({"ok": true, "value": 42}));

        let out8 = invoke_fn_ptr(
            test_sum_8 as *mut c_void,
            "i64",
            &vec!["i32".into(); 8],
            &["1".into(), "2".into(), "3".into(), "4".into(), "5".into(), "6".into(), "7".into(), "8".into()],
        );
        let v8: Value = serde_json::from_str(&out8).unwrap();
        assert_eq!(v8, json!({"ok": true, "value": 36}));
    }

    #[test]
    fn invokes_cstr_and_null_str() {
        let out = invoke_fn_ptr(
            test_strlen as *mut c_void,
            "i32",
            &["str".into()],
            &["XHermes-Rust".into()],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v, json!({"ok": true, "value": 12}));

        let echo = invoke_fn_ptr(
            test_echo_str as *mut c_void,
            "str",
            &["str".into()],
            &["selam".into()],
        );
        let ve: Value = serde_json::from_str(&echo).unwrap();
        assert_eq!(ve, json!({"ok": true, "value": "selam"}));

        let null_out = invoke_fn_ptr(test_null_str as *mut c_void, "str", &[], &[]);
        let vn: Value = serde_json::from_str(&null_out).unwrap();
        assert_eq!(vn, json!({"ok": true, "value": null}));
    }

    #[test]
    fn invokes_6_f64_and_handles_nan_safely() {
        let out = invoke_fn_ptr(
            test_f64_6 as *mut c_void,
            "f64",
            &vec!["f64".into(); 6],
            &["1.5".into(), "2.5".into(), "3.0".into(), "4.0".into(), "5.0".into(), "6.0".into()],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["ok"], true);
        assert!((v["value"].as_f64().unwrap() - 22.0).abs() < 1e-9);

        let nan_out = invoke_fn_ptr(test_nan as *mut c_void, "f64", &[], &[]);
        let vnan: Value = serde_json::from_str(&nan_out).unwrap();
        assert_eq!(vnan, json!({"ok": true, "value": null}));
    }

    #[test]
    fn rejects_more_than_8_args() {
        let out = invoke_fn_ptr(
            test_sum as *mut c_void,
            "i32",
            &vec!["i32".into(); 9],
            &vec!["1".into(); 9],
        );
        let v: Value = serde_json::from_str(&out).unwrap();
        assert_eq!(v["ok"], false);
    }
}
