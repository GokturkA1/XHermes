#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <jsi/jsi.h>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include <sstream>
#include <iomanip>
#include <deque>
#include <mutex>
#include <chrono>
#include <unordered_set>

#define LOG_TAG "XHermes-FFI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::string jsonEscape(const std::string& input) {
    std::ostringstream oss;
    for (unsigned char c : input) {
        switch (c) {
            case '\"': oss << "\\\""; break;
            case '\\': oss << "\\\\"; break;
            case '\b': oss << "\\b"; break;
            case '\f': oss << "\\f"; break;
            case '\n': oss << "\\n"; break;
            case '\r': oss << "\\r"; break;
            case '\t': oss << "\\t"; break;
            default:
                if (c < 0x20) {
                    oss << "\\u" << std::hex << std::setw(4) << std::setfill('0') << static_cast<int>(c);
                } else {
                    oss << static_cast<char>(c);
                }
        }
    }
    return oss.str();
}

std::string makeErrorJson(const std::string& msg) {
    return "{\"ok\":false,\"error\":\"" + jsonEscape(msg) + "\"}";
}

std::string makeOkRawJson(const std::string& rawJsonValue) {
    return "{\"ok\":true,\"value\":" + rawJsonValue + "}";
}

void* openLib(const std::string& path, std::string& errOut) {
    dlerror();
    void* handle = dlopen(path.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!handle) {
        const char* err = dlerror();
        errOut = err ? err : "dlopen failed";
    }
    return handle;
}

template <typename Ret>
Ret invokeIntArgs(void* fnPtr, const std::vector<intptr_t>& a) {
    switch (a.size()) {
        case 0: return reinterpret_cast<Ret (*)()>(fnPtr)();
        case 1: return reinterpret_cast<Ret (*)(intptr_t)>(fnPtr)(a[0]);
        case 2: return reinterpret_cast<Ret (*)(intptr_t, intptr_t)>(fnPtr)(a[0], a[1]);
        case 3: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2]);
        case 4: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3]);
        case 5: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4]);
        case 6: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5]);
        case 7: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
        default: return reinterpret_cast<Ret (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]);
    }
}

void invokeIntArgsVoid(void* fnPtr, const std::vector<intptr_t>& a) {
    switch (a.size()) {
        case 0: reinterpret_cast<void (*)()>(fnPtr)(); break;
        case 1: reinterpret_cast<void (*)(intptr_t)>(fnPtr)(a[0]); break;
        case 2: reinterpret_cast<void (*)(intptr_t, intptr_t)>(fnPtr)(a[0], a[1]); break;
        case 3: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2]); break;
        case 4: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3]); break;
        case 5: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4]); break;
        case 6: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5]); break;
        case 7: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]); break;
        default: reinterpret_cast<void (*)(intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t, intptr_t)>(fnPtr)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]); break;
    }
}

double invokeDoubleArgs(void* fnPtr, const std::vector<double>& a) {
    switch (a.size()) {
        case 0: return reinterpret_cast<double (*)()>(fnPtr)();
        case 1: return reinterpret_cast<double (*)(double)>(fnPtr)(a[0]);
        case 2: return reinterpret_cast<double (*)(double, double)>(fnPtr)(a[0], a[1]);
        case 3: return reinterpret_cast<double (*)(double, double, double)>(fnPtr)(a[0], a[1], a[2]);
        default: return reinterpret_cast<double (*)(double, double, double, double)>(fnPtr)(a[0], a[1], a[2], a[3]);
    }
}

float invokeFloatArgs(void* fnPtr, const std::vector<float>& a) {
    switch (a.size()) {
        case 0: return reinterpret_cast<float (*)()>(fnPtr)();
        case 1: return reinterpret_cast<float (*)(float)>(fnPtr)(a[0]);
        case 2: return reinterpret_cast<float (*)(float, float)>(fnPtr)(a[0], a[1]);
        case 3: return reinterpret_cast<float (*)(float, float, float)>(fnPtr)(a[0], a[1], a[2]);
        default: return reinterpret_cast<float (*)(float, float, float, float)>(fnPtr)(a[0], a[1], a[2], a[3]);
    }
}

struct NativeEvent {
    uint64_t id;
    int64_t ts;
    std::string topic;
    std::string payload;
};

std::mutex g_eventMutex;
std::deque<NativeEvent> g_eventQueue;
uint64_t g_nextEventId = 1;
constexpr size_t MAX_NATIVE_EVENTS = 256;

void pushNativeEvent(const char* topic, const char* payload) {
    std::lock_guard<std::mutex> lock(g_eventMutex);
    auto nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()
    ).count();
    NativeEvent ev;
    ev.id = g_nextEventId++;
    ev.ts = static_cast<int64_t>(nowMs);
    ev.topic = topic ? topic : "";
    ev.payload = payload ? payload : "";
    g_eventQueue.push_back(std::move(ev));
    while (g_eventQueue.size() > MAX_NATIVE_EVENTS) {
        g_eventQueue.pop_front();
    }
}

std::string drainEventsInternal(uint64_t afterId) {
    std::vector<NativeEvent> batch;
    uint64_t lastId = afterId;
    {
        std::lock_guard<std::mutex> lock(g_eventMutex);
        for (const auto& ev : g_eventQueue) {
            if (ev.id > afterId) {
                batch.push_back(ev);
                if (ev.id > lastId) lastId = ev.id;
            }
        }
    }
    std::ostringstream oss;
    oss << "{\"ok\":true,\"lastId\":" << lastId << ",\"events\":[";
    for (size_t i = 0; i < batch.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "{\"id\":" << batch[i].id
            << ",\"ts\":" << batch[i].ts
            << ",\"topic\":\"" << jsonEscape(batch[i].topic) << "\""
            << ",\"payload\":\"" << jsonEscape(batch[i].payload) << "\"}";
    }
    oss << "]}";
    return oss.str();
}

bool hasSymbolInternal(const std::string& libPath, const std::string& symName) {
    std::string err;
    void* handle = openLib(libPath, err);
    if (!handle) return false;
    dlerror();
    void* sym = dlsym(handle, symName.c_str());
    return sym != nullptr;
}

std::string callSymbolInternal(
    const std::string& libPath,
    const std::string& symName,
    const std::string& retType,
    const std::vector<std::string>& argTypes,
    const std::vector<std::string>& argRawValues
) {
    std::string err;
    void* handle = openLib(libPath, err);
    if (!handle) {
        return makeErrorJson("dlopen failed: " + err);
    }

    dlerror();
    void* fnPtr = dlsym(handle, symName.c_str());
    if (!fnPtr) {
        const char* dlErr = dlerror();
        return makeErrorJson(std::string("Symbol not found: ") + symName + (dlErr ? std::string(" (") + dlErr + ")" : ""));
    }

    size_t argCount = argTypes.size();
    if (argCount > 8) {
        return makeErrorJson("Maximum 8 arguments supported");
    }

    bool allFloat = argCount > 0;
    bool allDouble = argCount > 0;
    bool hasAnyFloat = false;
    for (size_t i = 0; i < argCount; ++i) {
        const auto& t = argTypes[i];
        if (t == "f32") {
            allDouble = false;
            hasAnyFloat = true;
        } else if (t == "f64") {
            allFloat = false;
            hasAnyFloat = true;
        } else {
            allFloat = false;
            allDouble = false;
        }
    }

    try {
        if (allDouble && argCount <= 4 && retType == "f64") {
            std::vector<double> dArgs;
            for (size_t i = 0; i < argCount; ++i) dArgs.push_back(std::stod(i < argRawValues.size() ? argRawValues[i] : "0"));
            double res = invokeDoubleArgs(fnPtr, dArgs);
            std::ostringstream oss;
            oss << std::setprecision(15) << res;
            return makeOkRawJson(oss.str());
        }

        if (allFloat && argCount <= 4 && retType == "f32") {
            std::vector<float> fArgs;
            for (size_t i = 0; i < argCount; ++i) fArgs.push_back(std::stof(i < argRawValues.size() ? argRawValues[i] : "0"));
            float res = invokeFloatArgs(fnPtr, fArgs);
            std::ostringstream oss;
            oss << std::setprecision(9) << res;
            return makeOkRawJson(oss.str());
        }

        if (hasAnyFloat) {
            return makeErrorJson("Mixed int/float argument lists are not supported yet; use pure f64/f32 or integer/pointer/str args");
        }

        std::vector<std::string> ownedStrings;
        ownedStrings.reserve(argCount);
        std::vector<intptr_t> intArgs;
        intArgs.reserve(argCount);

        for (size_t i = 0; i < argCount; ++i) {
            const auto& t = argTypes[i];
            const std::string v = i < argRawValues.size() ? argRawValues[i] : "0";
            if (t == "str") {
                ownedStrings.push_back(v);
                intArgs.push_back(reinterpret_cast<intptr_t>(ownedStrings.back().c_str()));
            } else if (t == "bool") {
                intArgs.push_back((v == "true" || v == "1") ? 1 : 0);
            } else if (t == "u64" || t == "ptr") {
                // Use stoull so ARM64 tagged pointers (e.g. 0xb4000072...) with bit 63 set never overflow
                intArgs.push_back(static_cast<intptr_t>(std::stoull(v, nullptr, 0)));
            } else if (t == "i64") {
                intArgs.push_back(static_cast<intptr_t>(std::stoll(v, nullptr, 0)));
            } else {
                intArgs.push_back(static_cast<intptr_t>(static_cast<int32_t>(std::stoll(v, nullptr, 0))));
            }
        }

        if (retType == "void") {
            invokeIntArgsVoid(fnPtr, intArgs);
            return makeOkRawJson("null");
        } else if (retType == "bool") {
            int32_t res = invokeIntArgs<int32_t>(fnPtr, intArgs);
            return makeOkRawJson(res ? "true" : "false");
        } else if (retType == "i64" || retType == "ptr") {
            int64_t res = invokeIntArgs<int64_t>(fnPtr, intArgs);
            return makeOkRawJson(std::to_string(res));
        } else if (retType == "f64") {
            double res = invokeIntArgs<double>(fnPtr, intArgs);
            std::ostringstream oss;
            oss << std::setprecision(15) << res;
            return makeOkRawJson(oss.str());
        } else if (retType == "f32") {
            float res = invokeIntArgs<float>(fnPtr, intArgs);
            std::ostringstream oss;
            oss << std::setprecision(9) << res;
            return makeOkRawJson(oss.str());
        } else if (retType == "str") {
            const char* res = invokeIntArgs<const char*>(fnPtr, intArgs);
            if (!res) return makeOkRawJson("null");
            return makeOkRawJson("\"" + jsonEscape(std::string(res)) + "\"");
        } else {
            int32_t res = invokeIntArgs<int32_t>(fnPtr, intArgs);
            return makeOkRawJson(std::to_string(res));
        }
    } catch (const std::exception& e) {
        return makeErrorJson(std::string("FFI exception: ") + e.what());
    } catch (...) {
        return makeErrorJson("Unknown native FFI exception");
    }
}

// Lightweight JSON string/primitive array parser for JSI bridge arguments
std::vector<std::string> parseJsonFlatArray(const std::string& json) {
    std::vector<std::string> out;
    size_t i = 0;
    const size_t n = json.size();
    auto skipWs = [&]() {
        while (i < n && (json[i] == ' ' || json[i] == '\t' || json[i] == '\n' || json[i] == '\r')) ++i;
    };
    skipWs();
    if (i >= n || json[i] != '[') return out;
    ++i;
    while (i < n) {
        skipWs();
        if (i >= n || json[i] == ']') break;
        if (json[i] == '\"') {
            ++i;
            std::string s;
            while (i < n && json[i] != '\"') {
                if (json[i] == '\\' && i + 1 < n) {
                    ++i;
                    switch (json[i]) {
                        case '\"': s.push_back('\"'); break;
                        case '\\': s.push_back('\\'); break;
                        case '/': s.push_back('/'); break;
                        case 'b': s.push_back('\b'); break;
                        case 'f': s.push_back('\f'); break;
                        case 'n': s.push_back('\n'); break;
                        case 'r': s.push_back('\r'); break;
                        case 't': s.push_back('\t'); break;
                        case 'u':
                            if (i + 4 < n) {
                                unsigned int cp = 0;
                                try {
                                    cp = static_cast<unsigned int>(std::stoul(json.substr(i + 1, 4), nullptr, 16));
                                } catch (...) {
                                    cp = '?';
                                }
                                if (cp < 0x80) {
                                    s.push_back(static_cast<char>(cp));
                                } else if (cp < 0x800) {
                                    s.push_back(static_cast<char>(0xC0 | (cp >> 6)));
                                    s.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                                } else {
                                    s.push_back(static_cast<char>(0xE0 | (cp >> 12)));
                                    s.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
                                    s.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
                                }
                                i += 4;
                            }
                            break;
                        default: s.push_back(json[i]); break;
                    }
                } else {
                    s.push_back(json[i]);
                }
                ++i;
            }
            if (i < n && json[i] == '\"') ++i;
            out.push_back(std::move(s));
        } else {
            size_t start = i;
            while (i < n && json[i] != ',' && json[i] != ']' && json[i] != ' ' && json[i] != '\t' && json[i] != '\n' && json[i] != '\r') {
                ++i;
            }
            std::string tok = json.substr(start, i - start);
            if (tok == "null") tok = "0";
            out.push_back(std::move(tok));
        }
        skipWs();
        if (i < n && json[i] == ',') ++i;
    }
    return out;
}

std::mutex g_jsiInstallMutex;
std::unordered_set<uintptr_t> g_installedRuntimes;

bool isModernJsiAbiCompatible() {
    // RN 0.80+ introduced ICast + IRuntime::castInterface and Runtime::deleteProperty(Object, Value)
    void* castSym = dlsym(RTLD_DEFAULT, "_ZN8facebook3jsi7Runtime13castInterfaceERKNS0_4UUIDE");
    void* delSym = dlsym(RTLD_DEFAULT, "_ZN8facebook3jsi7Runtime14deletePropertyERKNS0_6ObjectERKNS0_5ValueE");
    return castSym != nullptr && delSym != nullptr;
}

} // namespace

extern "C" __attribute__((visibility("default")))
void xhermes_emit_event(const char* topic, const char* payload) {
    pushNativeEvent(topic, payload);
}

extern "C" JNIEXPORT void JNICALL
Java_com_xhermes_module_NativeFfiBridge_nativeEmitEvent(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jTopic,
    jstring jPayload
) {
    const char* tC = jTopic ? env->GetStringUTFChars(jTopic, nullptr) : nullptr;
    const char* pC = jPayload ? env->GetStringUTFChars(jPayload, nullptr) : nullptr;
    pushNativeEvent(tC ? tC : "", pC ? pC : "");
    if (tC) env->ReleaseStringUTFChars(jTopic, tC);
    if (pC) env->ReleaseStringUTFChars(jPayload, pC);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xhermes_module_NativeFfiBridge_nativeDrainEvents(
    JNIEnv* env,
    jobject /* thiz */,
    jlong jAfterId
) {
    uint64_t afterId = jAfterId > 0 ? static_cast<uint64_t>(jAfterId) : 0;
    return env->NewStringUTF(drainEventsInternal(afterId).c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xhermes_module_NativeFfiBridge_nativeHasSymbol(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jLibPath,
    jstring jSymbolName
) {
    const char* libPathC = env->GetStringUTFChars(jLibPath, nullptr);
    const char* symNameC = env->GetStringUTFChars(jSymbolName, nullptr);
    std::string libPath(libPathC ? libPathC : "");
    std::string symName(symNameC ? symNameC : "");
    env->ReleaseStringUTFChars(jLibPath, libPathC);
    env->ReleaseStringUTFChars(jSymbolName, symNameC);

    return hasSymbolInternal(libPath, symName) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xhermes_module_NativeFfiBridge_nativeCallSymbol(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jLibPath,
    jstring jSymbolName,
    jstring jRetType,
    jobjectArray jArgTypes,
    jobjectArray jArgValues
) {
    const char* libPathC = env->GetStringUTFChars(jLibPath, nullptr);
    const char* symNameC = env->GetStringUTFChars(jSymbolName, nullptr);
    const char* retTypeC = env->GetStringUTFChars(jRetType, nullptr);

    std::string libPath(libPathC ? libPathC : "");
    std::string symName(symNameC ? symNameC : "");
    std::string retType(retTypeC ? retTypeC : "i32");

    env->ReleaseStringUTFChars(jLibPath, libPathC);
    env->ReleaseStringUTFChars(jSymbolName, symNameC);
    env->ReleaseStringUTFChars(jRetType, retTypeC);

    jsize argCount = jArgTypes ? env->GetArrayLength(jArgTypes) : 0;
    std::vector<std::string> argTypes;
    std::vector<std::string> argRawValues;
    argTypes.reserve(argCount);
    argRawValues.reserve(argCount);

    for (jsize i = 0; i < argCount; ++i) {
        auto jType = static_cast<jstring>(env->GetObjectArrayElement(jArgTypes, i));
        auto jVal = static_cast<jstring>(env->GetObjectArrayElement(jArgValues, i));
        const char* tC = jType ? env->GetStringUTFChars(jType, nullptr) : nullptr;
        const char* vC = jVal ? env->GetStringUTFChars(jVal, nullptr) : nullptr;
        argTypes.emplace_back(tC ? tC : "i32");
        argRawValues.emplace_back(vC ? vC : "0");
        if (tC) env->ReleaseStringUTFChars(jType, tC);
        if (vC) env->ReleaseStringUTFChars(jVal, vC);
        if (jType) env->DeleteLocalRef(jType);
        if (jVal) env->DeleteLocalRef(jVal);
    }

    std::string resultJson = callSymbolInternal(libPath, symName, retType, argTypes, argRawValues);
    return env->NewStringUTF(resultJson.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xhermes_module_NativeFfiBridge_nativeInstallJsi(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong jRuntimePtr
) {
    if (jRuntimePtr == 0) {
        LOGW("nativeInstallJsi called with null runtime pointer.");
        return JNI_FALSE;
    }

    const auto rtKey = static_cast<uintptr_t>(jRuntimePtr);
    {
        std::lock_guard<std::mutex> lock(g_jsiInstallMutex);
        if (g_installedRuntimes.count(rtKey) > 0) {
            return JNI_TRUE;
        }
    }

    if (!isModernJsiAbiCompatible()) {
        LOGI("Target process uses pre-ICast JSI ABI; skipping direct JSI install (loopback fallback active).");
        return JNI_FALSE;
    }

    try {
        auto* rt = reinterpret_cast<facebook::jsi::Runtime*>(static_cast<uintptr_t>(jRuntimePtr));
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
                return facebook::jsi::Value(hasSymbolInternal(libPath, symName));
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
                    return facebook::jsi::String::createFromUtf8(r, makeErrorJson("Invalid JSI FFI arguments"));
                }
                std::string libPath = args[0].asString(r).utf8(r);
                std::string symName = args[1].asString(r).utf8(r);
                std::string retType = args[2].asString(r).utf8(r);
                std::string typesJson = (count >= 4 && args[3].isString()) ? args[3].asString(r).utf8(r) : "[]";
                std::string valsJson = (count >= 5 && args[4].isString()) ? args[4].asString(r).utf8(r) : "[]";

                auto argTypes = parseJsonFlatArray(typesJson);
                auto argValues = parseJsonFlatArray(valsJson);
                std::string res = callSymbolInternal(libPath, symName, retType, argTypes, argValues);
                return facebook::jsi::String::createFromUtf8(r, res);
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
                return facebook::jsi::String::createFromUtf8(r, drainEventsInternal(afterId));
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
                pushNativeEvent(topic.c_str(), payload.c_str());
                return facebook::jsi::Value(true);
            }
        );
        global.setProperty(*rt, emitName, std::move(emitFn));

        {
            std::lock_guard<std::mutex> lock(g_jsiInstallMutex);
            g_installedRuntimes.insert(rtKey);
        }
        LOGI("Installed synchronous JSI HostFunctions (__xhermesJsiCall/Has/Events/Emit) on Hermes runtime.");
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("nativeInstallJsi exception: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("nativeInstallJsi unknown exception.");
        return JNI_FALSE;
    }
}
