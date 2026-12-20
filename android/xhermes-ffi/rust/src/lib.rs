pub mod ctl;
pub mod dl;
pub mod elf_parser;
pub mod events;
pub mod ffi_call;
pub mod introspect;
pub mod jni_bridge;
pub mod memory;

use libc::c_char;
use std::ffi::{CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};

unsafe fn cstr_to_lossy(ptr: *const c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    CStr::from_ptr(ptr).to_string_lossy().into_owned()
}

fn string_into_raw_c(s: String) -> *mut c_char {
    let clean = if s.contains('\0') {
        s.replace('\0', "")
    } else {
        s
    };
    match CString::new(clean) {
        Ok(c) => c.into_raw(),
        Err(_) => CString::new(r#"{"ok":false,"error":"CString allocation failed"}"#)
            .expect("static valid")
            .into_raw(),
    }
}

/// Public C ABI exported by `libxhermes_ffi.so` for user native `.so` libraries
/// to push asynchronous events into Hermes JS (`globalThis.__XHermes.onEvent`).
#[no_mangle]
pub extern "C" fn xhermes_emit_event(topic: *const c_char, payload: *const c_char) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let t = unsafe { cstr_to_lossy(topic) };
        let p = unsafe { cstr_to_lossy(payload) };
        events::push_event(&t, &p);
    }));
}

// --- Internal C ABI called by the thin C++20 JSI HostFunction shim ---

#[no_mangle]
pub extern "C" fn xhermes_rs_has_symbol(
    lib_path: *const c_char,
    sym_name: *const c_char,
) -> i32 {
    let exists = catch_unwind(AssertUnwindSafe(|| {
        let lib = unsafe { cstr_to_lossy(lib_path) };
        let sym = unsafe { cstr_to_lossy(sym_name) };
        dl::has_symbol(&lib, &sym)
    }))
    .unwrap_or(false);
    if exists { 1 } else { 0 }
}

#[no_mangle]
pub extern "C" fn xhermes_rs_call_symbol_json(
    lib_path: *const c_char,
    sym_name: *const c_char,
    ret_type: *const c_char,
    arg_types_json: *const c_char,
    arg_values_json: *const c_char,
) -> *mut c_char {
    let out = catch_unwind(AssertUnwindSafe(|| {
        let lib = unsafe { cstr_to_lossy(lib_path) };
        let sym = unsafe { cstr_to_lossy(sym_name) };
        let ret = unsafe { cstr_to_lossy(ret_type) };
        let types_raw = unsafe { cstr_to_lossy(arg_types_json) };
        let vals_raw = unsafe { cstr_to_lossy(arg_values_json) };

        let arg_types = match ffi_call::parse_json_flat_array(&types_raw) {
            Ok(v) => v,
            Err(e) => return ffi_call::make_error_json(&e),
        };
        let arg_values = match ffi_call::parse_json_flat_array(&vals_raw) {
            Ok(v) => v,
            Err(e) => return ffi_call::make_error_json(&e),
        };

        let ret_effective = if ret.is_empty() { "i32" } else { ret.as_str() };
        ffi_call::call_symbol(&lib, &sym, ret_effective, &arg_types, &arg_values)
    }))
    .unwrap_or_else(|_| ffi_call::make_error_json("Rust panic in xhermes_rs_call_symbol_json"));

    string_into_raw_c(out)
}

#[no_mangle]
pub extern "C" fn xhermes_rs_drain_events(after_id: u64) -> *mut c_char {
    let out = catch_unwind(AssertUnwindSafe(|| events::drain_events_json(after_id)))
        .unwrap_or_else(|_| r#"{"ok":false,"error":"Rust panic in xhermes_rs_drain_events"}"#.to_owned());
    string_into_raw_c(out)
}

#[no_mangle]
pub extern "C" fn xhermes_rs_ffi_control(
    op: *const c_char,
    payload_json: *const c_char,
) -> *mut c_char {
    let out = catch_unwind(AssertUnwindSafe(|| {
        let op_str = unsafe { cstr_to_lossy(op) };
        let payload_str = unsafe { cstr_to_lossy(payload_json) };
        ctl::dispatch_control(&op_str, &payload_str)
    }))
    .unwrap_or_else(|_| ffi_call::make_error_json("Rust panic in xhermes_rs_ffi_control"));
    string_into_raw_c(out)
}

#[no_mangle]
pub extern "C" fn xhermes_rs_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            drop(CString::from_raw(ptr));
        }));
    }
}
