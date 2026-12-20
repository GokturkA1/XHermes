use crate::{ffi_call, introspect, memory};
use serde_json::{json, Value};

fn parse_ptr_arg(val: &Value) -> Result<usize, String> {
    match val {
        Value::Null => Ok(0),
        Value::Number(n) => {
            if let Some(u) = n.as_u64() {
                Ok(u as usize)
            } else if let Some(i) = n.as_i64() {
                if i < 0 {
                    Err(format!("Negative pointer address: {i}"))
                } else {
                    Ok(i as usize)
                }
            } else {
                Err(format!("Invalid numeric pointer: {n}"))
            }
        }
        Value::String(s) => ffi_call::parse_u64(s).map(|u| u as usize),
        other => Err(format!("Unsupported pointer representation: {other}")),
    }
}

fn ok_json(val: Value) -> String {
    json!({
        "ok": true,
        "value": val,
    })
    .to_string()
}

/// Unified panic-safe control dispatcher shared by both synchronous JSI (`__xhermesJsiCtl`)
/// and loopback HTTP (`POST /ffi/ctl` -> `NativeFfiBridge.nativeFfiControl`).
pub fn dispatch_control(op: &str, payload_json: &str) -> String {
    let payload: Value = if payload_json.trim().is_empty() {
        json!({})
    } else {
        match serde_json::from_str(payload_json) {
            Ok(v) => v,
            Err(e) => return ffi_call::make_error_json(&format!("Invalid control JSON: {e}")),
        }
    };

    match op {
        "get_symbols" => {
            let lib = payload.get("lib").and_then(Value::as_str).unwrap_or("");
            match introspect::get_symbols(lib) {
                Ok(syms) => ok_json(serde_json::to_value(syms).unwrap_or_else(|_| json!({}))),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "get_ptr" => {
            let lib = payload.get("lib").and_then(Value::as_str).unwrap_or("");
            let symbol = payload.get("symbol").and_then(Value::as_str).unwrap_or("");
            match introspect::get_symbol_ptr(lib, symbol) {
                Ok(addr) => ok_json(Value::String(introspect::format_hex_ptr(addr))),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "get_base_addr" => {
            let lib = payload.get("lib").and_then(Value::as_str).unwrap_or("");
            let addr = introspect::get_base_address(lib);
            ok_json(Value::String(introspect::format_hex_ptr(addr)))
        }
        "is_loaded" => {
            let lib = payload.get("lib").and_then(Value::as_str).unwrap_or("");
            ok_json(Value::Bool(introspect::is_loaded(lib)))
        }
        "is_jni" => {
            let lib = payload.get("lib").and_then(Value::as_str).unwrap_or("");
            ok_json(Value::Bool(introspect::is_jni(lib)))
        }
        "is_frida" => ok_json(Value::Bool(introspect::is_frida_active())),
        "mem_alloc" => {
            let min_size = payload
                .get("size")
                .and_then(Value::as_u64)
                .unwrap_or(0) as usize;
            let addr_res = if let Some(b64) = payload.get("bytesB64").and_then(Value::as_str) {
                match memory::base64_decode(b64) {
                    Ok(bytes) => memory::alloc_with_bytes(&bytes, min_size),
                    Err(e) => Err(e),
                }
            } else {
                memory::alloc_zeroed(min_size)
            };
            match addr_res {
                Ok(addr) => ok_json(Value::String(introspect::format_hex_ptr(addr))),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "mem_free" => {
            let ptr_val = payload.get("ptr").unwrap_or(&Value::Null);
            match parse_ptr_arg(ptr_val) {
                Ok(addr) => ok_json(Value::Bool(memory::free_managed(addr))),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "mem_read" => {
            let ptr_val = payload.get("ptr").unwrap_or(&Value::Null);
            let len = payload.get("len").and_then(Value::as_u64).unwrap_or(0) as usize;
            let addr = match parse_ptr_arg(ptr_val) {
                Ok(a) => a,
                Err(e) => return ffi_call::make_error_json(&e),
            };
            match memory::read_bytes(addr, len) {
                Ok(bytes) => ok_json(Value::String(memory::base64_encode(&bytes))),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "mem_read_utf8" => {
            let ptr_val = payload.get("ptr").unwrap_or(&Value::Null);
            let max_len = payload
                .get("maxLen")
                .and_then(Value::as_u64)
                .unwrap_or(65536) as usize;
            let addr = match parse_ptr_arg(ptr_val) {
                Ok(a) => a,
                Err(e) => return ffi_call::make_error_json(&e),
            };
            match memory::read_utf8(addr, max_len) {
                Ok(Some(s)) => ok_json(Value::String(s)),
                Ok(None) => ok_json(Value::Null),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        "mem_write" => {
            let ptr_val = payload.get("ptr").unwrap_or(&Value::Null);
            let b64 = payload.get("bytesB64").and_then(Value::as_str).unwrap_or("");
            let addr = match parse_ptr_arg(ptr_val) {
                Ok(a) => a,
                Err(e) => return ffi_call::make_error_json(&e),
            };
            let bytes = match memory::base64_decode(b64) {
                Ok(b) => b,
                Err(e) => return ffi_call::make_error_json(&e),
            };
            match memory::write_bytes(addr, &bytes) {
                Ok(written) => ok_json(json!(written)),
                Err(e) => ffi_call::make_error_json(&e),
            }
        }
        other => ffi_call::make_error_json(&format!("Unknown FFI control operation: {other}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn control_mem_lifecycle_round_trip() {
        let alloc_res: Value = serde_json::from_str(&dispatch_control(
            "mem_alloc",
            &json!({ "size": 32 }).to_string(),
        ))
        .unwrap();
        assert_eq!(alloc_res["ok"], true);
        let ptr_hex = alloc_res["value"].as_str().unwrap().to_owned();
        assert!(ptr_hex.starts_with("0x"));
        assert_ne!(ptr_hex, "0x0");

        let b64 = memory::base64_encode(b"merhaba\0");
        let write_res: Value = serde_json::from_str(&dispatch_control(
            "mem_write",
            &json!({ "ptr": ptr_hex, "bytesB64": b64 }).to_string(),
        ))
        .unwrap();
        assert_eq!(write_res["ok"], true);
        assert_eq!(write_res["value"], 8);

        let utf8_res: Value = serde_json::from_str(&dispatch_control(
            "mem_read_utf8",
            &json!({ "ptr": ptr_hex, "maxLen": 64 }).to_string(),
        ))
        .unwrap();
        assert_eq!(utf8_res["ok"], true);
        assert_eq!(utf8_res["value"], "merhaba");

        let read_res: Value = serde_json::from_str(&dispatch_control(
            "mem_read",
            &json!({ "ptr": ptr_hex, "len": 7 }).to_string(),
        ))
        .unwrap();
        assert_eq!(read_res["ok"], true);
        let decoded = memory::base64_decode(read_res["value"].as_str().unwrap()).unwrap();
        assert_eq!(decoded, b"merhaba");

        let free1: Value = serde_json::from_str(&dispatch_control(
            "mem_free",
            &json!({ "ptr": ptr_hex }).to_string(),
        ))
        .unwrap();
        assert_eq!(free1, json!({ "ok": true, "value": true }));

        let free2: Value = serde_json::from_str(&dispatch_control(
            "mem_free",
            &json!({ "ptr": ptr_hex }).to_string(),
        ))
        .unwrap();
        assert_eq!(free2, json!({ "ok": true, "value": false }));
    }

    #[test]
    fn control_rejects_unknown_op() {
        let res: Value = serde_json::from_str(&dispatch_control("nonexistent", "{}")).unwrap();
        assert_eq!(res["ok"], false);
    }
}
