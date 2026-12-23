#pragma once

#include <android/log.h>
#include <cstdint>

#define XH_LOG_TAG "XHermes-FFI"
#define XH_LOGI(...) __android_log_print(ANDROID_LOG_INFO, XH_LOG_TAG, __VA_ARGS__)
#define XH_LOGW(...) __android_log_print(ANDROID_LOG_WARN, XH_LOG_TAG, __VA_ARGS__)
#define XH_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, XH_LOG_TAG, __VA_ARGS__)

extern "C" {
void xhermes_emit_event(const char* topic, const char* payload);
int xhermes_rs_has_symbol(const char* lib_path, const char* sym_name);
char* xhermes_rs_call_symbol_json(
    const char* lib_path,
    const char* sym_name,
    const char* ret_type,
    const char* arg_types_json,
    const char* arg_values_json
);
char* xhermes_rs_drain_events(uint64_t after_id);
char* xhermes_rs_ffi_control(const char* op, const char* payload_json);
void xhermes_rs_free_string(char* ptr);

int xhermes_jsi_install_pre79(uintptr_t runtimePtr);
int xhermes_jsi_install_79_80(uintptr_t runtimePtr);
int xhermes_jsi_install_81(uintptr_t runtimePtr);
int xhermes_jsi_install_82_85(uintptr_t runtimePtr);
int xhermes_jsi_install_86_89(uintptr_t runtimePtr);
}

namespace xhermes_ffi_internal {

struct RustOwnedString {
    char* ptr;
    explicit RustOwnedString(char* p) : ptr(p) {}
    RustOwnedString(const RustOwnedString&) = delete;
    RustOwnedString& operator=(const RustOwnedString&) = delete;
    RustOwnedString(RustOwnedString&& other) noexcept : ptr(other.ptr) {
        other.ptr = nullptr;
    }
    RustOwnedString& operator=(RustOwnedString&& other) noexcept {
        if (this != &other) {
            if (ptr) xhermes_rs_free_string(ptr);
            ptr = other.ptr;
            other.ptr = nullptr;
        }
        return *this;
    }
    ~RustOwnedString() {
        if (ptr) {
            xhermes_rs_free_string(ptr);
        }
    }
    const char* c_str() const {
        return ptr ? ptr : "{\"ok\":false,\"error\":\"Null Rust string\"}";
    }
};

} // namespace xhermes_ffi_internal
