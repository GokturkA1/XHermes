#include "jsi_adapter_common.h"

#include <jsi/jsi.h>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <string>
#include <utility>

#if !defined(XHERMES_JSI_ENTRY) || !defined(XHERMES_JSI_ABI_LABEL)
#error "XHERMES_JSI_ENTRY and XHERMES_JSI_ABI_LABEL must be defined by CMake for each ABI adapter."
#endif

// Note: Each CMake OBJECT library compiles this TU and its matching vendored jsi.cpp
// with -Dfacebook=xhermes_fb_<abi>, guaranteeing zero duplicate symbols, zero ODR
// violations, and zero COMDAT merging across ABI tiers.
extern "C" int XHERMES_JSI_ENTRY(uintptr_t runtimePtr) {
    using xhermes_ffi_internal::RustOwnedString;
    namespace jsi = facebook::jsi;

    try {
        auto* rt = reinterpret_cast<jsi::Runtime*>(runtimePtr);
        auto global = rt->global();
        if (global.hasProperty(*rt, "__xhermesJsiCall")) {
            return 1;
        }

        // 1. __xhermesJsiHas(libPath, symbolName) -> boolean
        auto hasName = jsi::PropNameID::forAscii(*rt, "__xhermesJsiHas");
        auto hasFn = jsi::Function::createFromHostFunction(
            *rt,
            hasName,
            2,
            [](jsi::Runtime& r,
               const jsi::Value&,
               const jsi::Value* args,
               size_t count) -> jsi::Value {
                if (count < 2 || !args[0].isString() || !args[1].isString()) {
                    return jsi::Value(false);
                }
                std::string libPath = args[0].asString(r).utf8(r);
                std::string symName = args[1].asString(r).utf8(r);
                return jsi::Value(
                    xhermes_rs_has_symbol(libPath.c_str(), symName.c_str()) != 0
                );
            }
        );
        global.setProperty(*rt, hasName, std::move(hasFn));

        // 2. __xhermesJsiCall(libPath, symbolName, retType, argTypesJson, argValuesJson) -> string (JSON)
        auto callName = jsi::PropNameID::forAscii(*rt, "__xhermesJsiCall");
        auto callFn = jsi::Function::createFromHostFunction(
            *rt,
            callName,
            5,
            [](jsi::Runtime& r,
               const jsi::Value&,
               const jsi::Value* args,
               size_t count) -> jsi::Value {
                if (count < 3 || !args[0].isString() || !args[1].isString() || !args[2].isString()) {
                    return jsi::String::createFromUtf8(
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
                return jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, callName, std::move(callFn));

        // 3. __xhermesJsiEvents(afterId) -> string (JSON)
        auto eventsName = jsi::PropNameID::forAscii(*rt, "__xhermesJsiEvents");
        auto eventsFn = jsi::Function::createFromHostFunction(
            *rt,
            eventsName,
            1,
            [](jsi::Runtime& r,
               const jsi::Value&,
               const jsi::Value* args,
               size_t count) -> jsi::Value {
                uint64_t afterId = 0;
                if (count >= 1 && args[0].isNumber()) {
                    double d = args[0].asNumber();
                    if (std::isfinite(d) && d > 0.0 && d < 18446744073709551616.0) {
                        afterId = static_cast<uint64_t>(d);
                    }
                }
                RustOwnedString res(xhermes_rs_drain_events(afterId));
                return jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, eventsName, std::move(eventsFn));

        // 4. __xhermesJsiEmit(topic, payload) -> boolean
        auto emitName = jsi::PropNameID::forAscii(*rt, "__xhermesJsiEmit");
        auto emitFn = jsi::Function::createFromHostFunction(
            *rt,
            emitName,
            2,
            [](jsi::Runtime& r,
               const jsi::Value&,
               const jsi::Value* args,
               size_t count) -> jsi::Value {
                std::string topic = (count >= 1 && args[0].isString()) ? args[0].asString(r).utf8(r) : "";
                std::string payload = (count >= 2 && args[1].isString()) ? args[1].asString(r).utf8(r) : "";
                xhermes_emit_event(topic.c_str(), payload.c_str());
                return jsi::Value(true);
            }
        );
        global.setProperty(*rt, emitName, std::move(emitFn));

        // 5. __xhermesJsiCtl(op, payloadJson) -> string (JSON)
        auto ctlName = jsi::PropNameID::forAscii(*rt, "__xhermesJsiCtl");
        auto ctlFn = jsi::Function::createFromHostFunction(
            *rt,
            ctlName,
            2,
            [](jsi::Runtime& r,
               const jsi::Value&,
               const jsi::Value* args,
               size_t count) -> jsi::Value {
                if (count < 1 || !args[0].isString()) {
                    return jsi::String::createFromUtf8(
                        r, "{\"ok\":false,\"error\":\"Invalid JSI control operation\"}"
                    );
                }
                std::string op = args[0].asString(r).utf8(r);
                std::string payloadJson = (count >= 2 && args[1].isString())
                    ? args[1].asString(r).utf8(r)
                    : "{}";
                RustOwnedString res(xhermes_rs_ffi_control(op.c_str(), payloadJson.c_str()));
                return jsi::String::createFromUtf8(r, res.c_str());
            }
        );
        global.setProperty(*rt, ctlName, std::move(ctlFn));

        XH_LOGI(
            "Installed Rust-backed synchronous JSI HostFunctions (__xhermesJsiCall/Has/Events/Emit/Ctl) using adapter '%s'.",
            XHERMES_JSI_ABI_LABEL
        );
        return 1;
    } catch (const std::exception& e) {
        XH_LOGE("JSI adapter '%s' exception: %s", XHERMES_JSI_ABI_LABEL, e.what());
        return 0;
    } catch (...) {
        XH_LOGE("JSI adapter '%s' unknown exception.", XHERMES_JSI_ABI_LABEL);
        return 0;
    }
}
