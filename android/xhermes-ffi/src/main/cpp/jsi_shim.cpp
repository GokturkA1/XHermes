#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <android/log.h>
#include <jsi/jsi.h>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

#define LOG_TAG "XHermes-FFI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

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
}

namespace {

std::mutex g_jsiInstallMutex;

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

#if defined(__LP64__)
using XElfDyn = Elf64_Dyn;
using XElfHalf = Elf64_Half;
#else
using XElfDyn = Elf32_Dyn;
using XElfHalf = Elf32_Half;
#endif

bool hasDynSymInPhdr(const struct dl_phdr_info* info, const char* symName) {
    if (!info || !info->dlpi_phdr || info->dlpi_phnum == 0) return false;
    const XElfDyn* dyn = nullptr;
    for (XElfHalf i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const XElfDyn*>(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return false;

    const char* strtab = nullptr;
    size_t strsz = 0;
    for (const XElfDyn* d = dyn; d->d_tag != DT_NULL; ++d) {
        if (d->d_tag == DT_STRTAB) {
            uintptr_t ptr = static_cast<uintptr_t>(d->d_un.d_ptr);
            strtab = reinterpret_cast<const char*>(
                ptr >= static_cast<uintptr_t>(info->dlpi_addr) ? ptr : static_cast<uintptr_t>(info->dlpi_addr) + ptr
            );
        } else if (d->d_tag == DT_STRSZ) {
            strsz = static_cast<size_t>(d->d_un.d_val);
        }
    }
    if (!strtab || strsz == 0 || strsz > 32 * 1024 * 1024) return false;

    const size_t needleLen = std::strlen(symName);
    size_t pos = 0;
    while (pos < strsz) {
        const char* cur = strtab + pos;
        size_t len = strnlen(cur, strsz - pos);
        if (len == needleLen && std::memcmp(cur, symName, needleLen) == 0) {
            return true;
        }
        pos += len + 1;
    }
    return false;
}

bool findSymbolInRnLibs(const char* symName, std::string* foundInOut = nullptr) {
    if (dlsym(RTLD_DEFAULT, symName) != nullptr) {
        if (foundInOut) *foundInOut = "RTLD_DEFAULT";
        return true;
    }

    // Walk loaded ELF headers directly via dl_iterate_phdr so Android linker namespaces
    // (e.g. Xposed module clns vs target app clns) and RTLD_LOCAL never hide libjsi.so symbols.
    struct PhdrCtx {
        const char* symName;
        bool found;
        std::string foundIn;
    };
    PhdrCtx ctx{symName, false, ""};
    dl_iterate_phdr(
        [](struct dl_phdr_info* info, size_t, void* data) -> int {
            auto* c = static_cast<PhdrCtx*>(data);
            if (!info || !info->dlpi_name || info->dlpi_name[0] == '\0') return 0;
            const char* name = info->dlpi_name;
            if (!std::strstr(name, "libjsi.so") &&
                !std::strstr(name, "libreactnative.so") &&
                !std::strstr(name, "libhermesvm.so") &&
                !std::strstr(name, "libhermes.so") &&
                !std::strstr(name, "libhermestooling.so")) {
                return 0;
            }
            if (hasDynSymInPhdr(info, c->symName)) {
                c->found = true;
                c->foundIn = name;
                return 1;
            }
            return 0;
        },
        &ctx
    );
    if (ctx.found && foundInOut) {
        *foundInOut = ctx.foundIn;
    }
    return ctx.found;
}

bool isModernJsiAbiCompatible() {
    // RN 0.80+ introduced ICast + Runtime::castInterface and Runtime::deleteProperty(Object, Value).
    // RN 0.84+ also added Runtime::setRuntimeDataImpl / getRuntimeDataImpl to the vtable.
    std::string libCast, libDel, libRtData;
    bool hasCast = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime13castInterfaceERKNS0_4UUIDE", &libCast);
    bool hasDel = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime14deletePropertyERKNS0_6ObjectERKNS0_5ValueE", &libDel);
    bool hasRtData = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime18setRuntimeDataImplERKNS0_4UUIDEPKvPFvS6_E", &libRtData);

    LOGI(
        "JSI ABI probe: castInterface=%d(%s), deleteProperty=%d(%s), setRuntimeDataImpl=%d(%s)",
        hasCast ? 1 : 0, libCast.c_str(),
        hasDel ? 1 : 0, libDel.c_str(),
        hasRtData ? 1 : 0, libRtData.c_str()
    );
    return hasCast && hasDel && hasRtData;
}

} // namespace

extern "C" int xhermes_jsi_install_cpp(uintptr_t runtimePtr) {
    if (runtimePtr == 0) {
        LOGW("xhermes_jsi_install_cpp called with null runtime pointer.");
        return 0;
    }

    std::lock_guard<std::mutex> lock(g_jsiInstallMutex);

    if (!isModernJsiAbiCompatible()) {
        LOGI("Target process uses pre-ICast JSI ABI; skipping direct JSI install (loopback fallback active).");
        return 0;
    }

    try {
        auto* rt = reinterpret_cast<facebook::jsi::Runtime*>(runtimePtr);
        auto global = rt->global();
        if (global.hasProperty(*rt, "__xhermesJsiCall")) {
            return 1;
        }

        // 1. __xhermesJsiHas(libPath, symbolName) -> boolean
        auto hasName = facebook::jsi::PropNameID::forAscii(*rt, "__xhermesJsiHas");
        auto hasFn = facebook::jsi::Function::createFromHostFunction(
            *rt,
            hasName,
            2,
            [](facebook::jsi::Runtime& r,
               const facebook::jsi::Value&,
               const facebook::jsi::Value* args,
               size_t count) -> facebook::jsi::Value {
                if (count < 2 || !args[0].isString() || !args[1].isString()) {
                    return facebook::jsi::Value(false);
                }
                std::string libPath = args[0].asString(r).utf8(r);
                std::string symName = args[1].asString(r).utf8(r);
                return facebook::jsi::Value(
                    xhermes_rs_has_symbol(libPath.c_str(), symName.c_str()) != 0
                );
            }
        );
        global.setProperty(*rt, hasName, std::move(hasFn));

        // 2. __xhermesJsiCall(libPath, symbolName, retType, argTypesJson, argValuesJson) -> string (JSON)
        auto callName = facebook::jsi::PropNameID::forAscii(*rt, "__xhermesJsiCall");
        auto callFn = facebook::jsi::Function::createFromHostFunction(
            *rt,
            callName,
            5,
            [](facebook::jsi::Runtime& r,
               const facebook::jsi::Value&,
               const facebook::jsi::Value* args,
               size_t count) -> facebook::jsi::Value {
                if (count < 3 || !args[0].isString() || !args[1].isString() || !args[2].isString()) {
                    return facebook::jsi::String::createFromUtf8(
                        r, "{\"ok\":false,\"error\":\"Invalid JSI FFI arguments\"}"
                    );
                }
                std::string libPath = args[0].asString(r).utf8(r);
                std::string symName = args[1].asString(r).utf8(r);
                std::string retType = args[2].asString(r).utf8(r);
                std::string typesJson = (count >= 4 && args[3].isString()) ? args[3].asString(r).utf8(r) : "[]";
                std::string valsJson = (count >= 5 && args[4].isString()) ? args[4].asString(r).utf8(r) : "[]";

                RustOwnedString res(xhermes_rs_call_symbol_json(
                    libPath.c_str(),
                    symName.c_str(),
                    retType.c_str(),
                    typesJson.c_str(),
                    valsJson.c_str()
                ));
                return facebook::jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, callName, std::move(callFn));

        // 3. __xhermesJsiEvents(afterId) -> string (JSON)
        auto eventsName = facebook::jsi::PropNameID::forAscii(*rt, "__xhermesJsiEvents");
        auto eventsFn = facebook::jsi::Function::createFromHostFunction(
            *rt,
            eventsName,
            1,
            [](facebook::jsi::Runtime& r,
               const facebook::jsi::Value&,
               const facebook::jsi::Value* args,
               size_t count) -> facebook::jsi::Value {
                uint64_t afterId = 0;
                if (count >= 1 && args[0].isNumber()) {
                    double d = args[0].asNumber();
                    if (std::isfinite(d) && d > 0.0 && d < 18446744073709551616.0) {
                        afterId = static_cast<uint64_t>(d);
                    }
                }
                RustOwnedString res(xhermes_rs_drain_events(afterId));
                return facebook::jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, eventsName, std::move(eventsFn));

        // 4. __xhermesJsiEmit(topic, payload) -> boolean
        auto emitName = facebook::jsi::PropNameID::forAscii(*rt, "__xhermesJsiEmit");
        auto emitFn = facebook::jsi::Function::createFromHostFunction(
            *rt,
            emitName,
            2,
            [](facebook::jsi::Runtime& r,
               const facebook::jsi::Value&,
               const facebook::jsi::Value* args,
               size_t count) -> facebook::jsi::Value {
                std::string topic = (count >= 1 && args[0].isString()) ? args[0].asString(r).utf8(r) : "";
                std::string payload = (count >= 2 && args[1].isString()) ? args[1].asString(r).utf8(r) : "";
                xhermes_emit_event(topic.c_str(), payload.c_str());
                return facebook::jsi::Value(true);
            }
        );
        global.setProperty(*rt, emitName, std::move(emitFn));

        // 5. __xhermesJsiCtl(op, payloadJson) -> string (JSON)
        auto ctlName = facebook::jsi::PropNameID::forAscii(*rt, "__xhermesJsiCtl");
        auto ctlFn = facebook::jsi::Function::createFromHostFunction(
            *rt,
            ctlName,
            2,
            [](facebook::jsi::Runtime& r,
               const facebook::jsi::Value&,
               const facebook::jsi::Value* args,
               size_t count) -> facebook::jsi::Value {
                if (count < 1 || !args[0].isString()) {
                    return facebook::jsi::String::createFromUtf8(
                        r, "{\"ok\":false,\"error\":\"Invalid JSI control operation\"}"
                    );
                }
                std::string op = args[0].asString(r).utf8(r);
                std::string payloadJson = (count >= 2 && args[1].isString())
                    ? args[1].asString(r).utf8(r)
                    : "{}";
                RustOwnedString res(xhermes_rs_ffi_control(op.c_str(), payloadJson.c_str()));
                return facebook::jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, ctlName, std::move(ctlFn));

        LOGI("Installed Rust-backed synchronous JSI HostFunctions (__xhermesJsiCall/Has/Events/Emit/Ctl) on Hermes runtime.");
        return 1;
    } catch (const std::exception& e) {
        LOGE("xhermes_jsi_install_cpp exception: %s", e.what());
        return 0;
    } catch (...) {
        LOGE("xhermes_jsi_install_cpp unknown exception.");
        return 0;
    }
}
