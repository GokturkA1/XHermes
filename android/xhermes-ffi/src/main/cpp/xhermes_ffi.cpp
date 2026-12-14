#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include <sstream>
#include <iomanip>
#include <deque>
#include <mutex>
#include <chrono>

#define LOG_TAG "XHermes-FFI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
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
    return env->NewStringUTF(oss.str().c_str());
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

    std::string err;
    void* handle = openLib(libPath, err);
    if (!handle) return JNI_FALSE;

    dlerror();
    void* sym = dlsym(handle, symName.c_str());
    return sym != nullptr ? JNI_TRUE : JNI_FALSE;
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

    std::string err;
    void* handle = openLib(libPath, err);
    if (!handle) {
        return env->NewStringUTF(makeErrorJson("dlopen failed: " + err).c_str());
    }

    dlerror();
    void* fnPtr = dlsym(handle, symName.c_str());
    if (!fnPtr) {
        const char* dlErr = dlerror();
        return env->NewStringUTF(makeErrorJson(std::string("Symbol not found: ") + symName + (dlErr ? std::string(" (") + dlErr + ")" : "")).c_str());
    }

    jsize argCount = jArgTypes ? env->GetArrayLength(jArgTypes) : 0;
    if (argCount > 8) {
        return env->NewStringUTF(makeErrorJson("Maximum 8 arguments supported").c_str());
    }

    std::vector<std::string> argTypes;
    std::vector<std::string> argRawValues;
    argTypes.reserve(argCount);
    argRawValues.reserve(argCount);

    bool allFloat = argCount > 0;
    bool allDouble = argCount > 0;
    bool hasAnyFloat = false;

    for (jsize i = 0; i < argCount; ++i) {
        auto jType = static_cast<jstring>(env->GetObjectArrayElement(jArgTypes, i));
        auto jVal = static_cast<jstring>(env->GetObjectArrayElement(jArgValues, i));
        const char* tC = jType ? env->GetStringUTFChars(jType, nullptr) : nullptr;
        const char* vC = jVal ? env->GetStringUTFChars(jVal, nullptr) : nullptr;
        std::string t(tC ? tC : "i32");
        std::string v(vC ? vC : "0");
        if (tC) env->ReleaseStringUTFChars(jType, tC);
        if (vC) env->ReleaseStringUTFChars(jVal, vC);
        if (jType) env->DeleteLocalRef(jType);
        if (jVal) env->DeleteLocalRef(jVal);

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

        argTypes.push_back(std::move(t));
        argRawValues.push_back(std::move(v));
    }

    try {
        // Pure double arguments & double return
        if (allDouble && argCount <= 4 && retType == "f64") {
            std::vector<double> dArgs;
            for (const auto& v : argRawValues) dArgs.push_back(std::stod(v));
            double res = invokeDoubleArgs(fnPtr, dArgs);
            std::ostringstream oss;
            oss << std::setprecision(15) << res;
            return env->NewStringUTF(makeOkRawJson(oss.str()).c_str());
        }

        // Pure float arguments & float return
        if (allFloat && argCount <= 4 && retType == "f32") {
            std::vector<float> fArgs;
            for (const auto& v : argRawValues) fArgs.push_back(std::stof(v));
            float res = invokeFloatArgs(fnPtr, fArgs);
            std::ostringstream oss;
            oss << std::setprecision(9) << res;
            return env->NewStringUTF(makeOkRawJson(oss.str()).c_str());
        }

        if (hasAnyFloat) {
            return env->NewStringUTF(makeErrorJson("Mixed int/float argument lists are not supported yet; use pure f64/f32 or integer/pointer/str args").c_str());
        }

        // Integer / Pointer / String / Bool arguments (up to 8)
        std::vector<std::string> ownedStrings;
        ownedStrings.reserve(argCount);
        std::vector<intptr_t> intArgs;
        intArgs.reserve(argCount);

        for (jsize i = 0; i < argCount; ++i) {
            const auto& t = argTypes[i];
            const auto& v = argRawValues[i];
            if (t == "str") {
                ownedStrings.push_back(v);
                intArgs.push_back(reinterpret_cast<intptr_t>(ownedStrings.back().c_str()));
            } else if (t == "bool") {
                intArgs.push_back((v == "true" || v == "1") ? 1 : 0);
            } else if (t == "i64" || t == "u64" || t == "ptr") {
                intArgs.push_back(static_cast<intptr_t>(std::stoll(v, nullptr, 0)));
            } else {
                // Default: i32
                intArgs.push_back(static_cast<intptr_t>(static_cast<int32_t>(std::stoll(v, nullptr, 0))));
            }
        }

        if (retType == "void") {
            invokeIntArgsVoid(fnPtr, intArgs);
            return env->NewStringUTF(makeOkRawJson("null").c_str());
        } else if (retType == "bool") {
            int32_t res = invokeIntArgs<int32_t>(fnPtr, intArgs);
            return env->NewStringUTF(makeOkRawJson(res ? "true" : "false").c_str());
        } else if (retType == "i64" || retType == "ptr") {
            int64_t res = invokeIntArgs<int64_t>(fnPtr, intArgs);
            return env->NewStringUTF(makeOkRawJson(std::to_string(res)).c_str());
        } else if (retType == "f64") {
            double res = invokeIntArgs<double>(fnPtr, intArgs);
            std::ostringstream oss;
            oss << std::setprecision(15) << res;
            return env->NewStringUTF(makeOkRawJson(oss.str()).c_str());
        } else if (retType == "f32") {
            float res = invokeIntArgs<float>(fnPtr, intArgs);
            std::ostringstream oss;
            oss << std::setprecision(9) << res;
            return env->NewStringUTF(makeOkRawJson(oss.str()).c_str());
        } else if (retType == "str") {
            const char* res = invokeIntArgs<const char*>(fnPtr, intArgs);
            if (!res) {
                return env->NewStringUTF(makeOkRawJson("null").c_str());
            }
            return env->NewStringUTF(makeOkRawJson("\"" + jsonEscape(std::string(res)) + "\"").c_str());
        } else {
            // Default: i32
            int32_t res = invokeIntArgs<int32_t>(fnPtr, intArgs);
            return env->NewStringUTF(makeOkRawJson(std::to_string(res)).c_str());
        }
    } catch (const std::exception& e) {
        return env->NewStringUTF(makeErrorJson(std::string("FFI exception: ") + e.what()).c_str());
    } catch (...) {
        return env->NewStringUTF(makeErrorJson("Unknown native FFI exception").c_str());
    }
}
