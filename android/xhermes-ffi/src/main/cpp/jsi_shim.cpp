#include <dlfcn.h>
#include <android/log.h>
#include <jsi/jsi.h>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_set>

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
void xhermes_rs_free_string(char* ptr);
}

namespace {

std::mutex g_jsiInstallMutex;
std::unordered_set<uintptr_t> g_installedRuntimes;

struct RustOwnedString {
    char* ptr;
    explicit RustOwnedString(char* p) : ptr(p) {}
    ~RustOwnedString() {
        if (ptr) {
            xhermes_rs_free_string(ptr);
        }
    }
    const char* c_str() const {
        return ptr ? ptr : "{\"ok\":false,\"error\":\"Null Rust string\"}";
    }
};

bool isModernJsiAbiCompatible() {
    // RN 0.80+ introduced ICast + IRuntime::castInterface and Runtime::deleteProperty(Object, Value)
    void* castSym = dlsym(RTLD_DEFAULT, "_ZN8facebook3jsi7Runtime13castInterfaceERKNS0_4UUIDE");
    void* delSym = dlsym(RTLD_DEFAULT, "_ZN8facebook3jsi7Runtime14deletePropertyERKNS0_6ObjectERKNS0_5ValueE");
    return castSym != nullptr && delSym != nullptr;
}

} // namespace

extern "C" int xhermes_jsi_install_cpp(uintptr_t runtimePtr) {
    if (runtimePtr == 0) {
        LOGW("xhermes_jsi_install_cpp called with null runtime pointer.");
        return 0;
    }

    {
        std::lock_guard<std::mutex> lock(g_jsiInstallMutex);
        if (g_installedRuntimes.count(runtimePtr) > 0) {
            return 1;
        }
    }

    if (!isModernJsiAbiCompatible()) {
        LOGI("Target process uses pre-ICast JSI ABI; skipping direct JSI install (loopback fallback active).");
        return 0;
    }

    try {
        auto* rt = reinterpret_cast<facebook::jsi::Runtime*>(runtimePtr);
        auto global = rt->global();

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
                    if (d > 0) afterId = static_cast<uint64_t>(d);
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

        {
            std::lock_guard<std::mutex> lock(g_jsiInstallMutex);
            g_installedRuntimes.insert(runtimePtr);
        }
        LOGI("Installed Rust-backed synchronous JSI HostFunctions (__xhermesJsiCall/Has/Events/Emit) on Hermes runtime.");
        return 1;
    } catch (const std::exception& e) {
        LOGE("xhermes_jsi_install_cpp exception: %s", e.what());
        return 0;
    } catch (...) {
        LOGE("xhermes_jsi_install_cpp unknown exception.");
        return 0;
    }
}
