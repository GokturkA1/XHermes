use crate::{ctl, dl, events, ffi_call};
use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[cfg(target_os = "android")]
extern "C" {
    fn xhermes_jsi_install_cpp(runtime_ptr: usize) -> i32;
}

#[cfg(not(target_os = "android"))]
unsafe fn xhermes_jsi_install_cpp(_runtime_ptr: usize) -> i32 {
    0
}

fn clear_pending_exception(env: &mut JNIEnv) {
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
}

fn jstring_to_string(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    match env.get_string(s) {
        Ok(js) => js.to_string_lossy().into_owned(),
        Err(_) => {
            clear_pending_exception(env);
            String::new()
        }
    }
}

fn string_to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => {
            clear_pending_exception(env);
            std::ptr::null_mut()
        }
    }
}

fn jstring_array_to_vec(env: &mut JNIEnv, arr: &JObjectArray, default_val: &str) -> Vec<String> {
    if arr.is_null() {
        return Vec::new();
    }
    let len = match env.get_array_length(arr) {
        Ok(l) if l > 0 => l,
        Ok(_) => return Vec::new(),
        Err(_) => {
            clear_pending_exception(env);
            return Vec::new();
        }
    };
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let val = match env.get_object_array_element(arr, i) {
            Ok(obj) if !obj.is_null() => {
                let js = JString::from(obj);
                let s = match env.get_string(&js) {
                    Ok(java_str) => java_str.to_string_lossy().into_owned(),
                    Err(_) => {
                        clear_pending_exception(env);
                        default_val.to_owned()
                    }
                };
                let _ = env.delete_local_ref(js);
                s
            }
            Ok(obj) => {
                let _ = env.delete_local_ref(obj);
                default_val.to_owned()
            }
            Err(_) => {
                clear_pending_exception(env);
                default_val.to_owned()
            }
        };
        out.push(val);
    }
    out
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeEmitEvent<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_topic: JString<'local>,
    j_payload: JString<'local>,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let topic = jstring_to_string(&mut env, &j_topic);
        let payload = jstring_to_string(&mut env, &j_payload);
        events::push_event(&topic, &payload);
    }));
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeDrainEvents<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_after_id: jlong,
) -> jstring {
    let json_str = catch_unwind(AssertUnwindSafe(|| {
        let after_id = if j_after_id > 0 { j_after_id as u64 } else { 0 };
        events::drain_events_json(after_id)
    }))
    .unwrap_or_else(|_| r#"{"ok":false,"error":"Rust panic in nativeDrainEvents"}"#.to_owned());

    string_to_jstring(&mut env, &json_str)
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeHasSymbol<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_lib_path: JString<'local>,
    j_symbol_name: JString<'local>,
) -> jboolean {
    let exists = catch_unwind(AssertUnwindSafe(|| {
        let lib_path = jstring_to_string(&mut env, &j_lib_path);
        let sym_name = jstring_to_string(&mut env, &j_symbol_name);
        dl::has_symbol(&lib_path, &sym_name)
    }))
    .unwrap_or(false);

    if exists {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeCallSymbol<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_lib_path: JString<'local>,
    j_symbol_name: JString<'local>,
    j_ret_type: JString<'local>,
    j_arg_types: JObjectArray<'local>,
    j_arg_values: JObjectArray<'local>,
) -> jstring {
    let result_json = catch_unwind(AssertUnwindSafe(|| {
        let lib_path = jstring_to_string(&mut env, &j_lib_path);
        let sym_name = jstring_to_string(&mut env, &j_symbol_name);
        let ret_type_raw = jstring_to_string(&mut env, &j_ret_type);
        let ret_type = if ret_type_raw.is_empty() {
            "i32".to_owned()
        } else {
            ret_type_raw
        };
        let arg_types = jstring_array_to_vec(&mut env, &j_arg_types, "i32");
        let arg_values = jstring_array_to_vec(&mut env, &j_arg_values, "0");

        ffi_call::call_symbol(&lib_path, &sym_name, &ret_type, &arg_types, &arg_values)
    }))
    .unwrap_or_else(|_| ffi_call::make_error_json("Rust panic in nativeCallSymbol"));

    string_to_jstring(&mut env, &result_json)
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeFfiControl<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_op: JString<'local>,
    j_payload_json: JString<'local>,
) -> jstring {
    let result_json = catch_unwind(AssertUnwindSafe(|| {
        let op = jstring_to_string(&mut env, &j_op);
        let payload_json = jstring_to_string(&mut env, &j_payload_json);
        ctl::dispatch_control(&op, &payload_json)
    }))
    .unwrap_or_else(|_| ffi_call::make_error_json("Rust panic in nativeFfiControl"));

    string_to_jstring(&mut env, &result_json)
}

#[no_mangle]
pub extern "system" fn Java_net_gokturka_xhermes_module_NativeFfiBridge_nativeInstallJsi<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    j_runtime_ptr: jlong,
) -> jboolean {
    if j_runtime_ptr == 0 {
        return JNI_FALSE;
    }
    let ok = catch_unwind(AssertUnwindSafe(|| unsafe {
        xhermes_jsi_install_cpp(j_runtime_ptr as usize) != 0
    }))
    .unwrap_or(false);

    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
