#include "jsi_adapter_common.h"

#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

namespace {

std::mutex g_jsiInstallMutex;

#if defined(__LP64__)
using XElfDyn = Elf64_Dyn;
using XElfHalf = Elf64_Half;
#else
using XElfDyn = Elf32_Dyn;
using XElfHalf = Elf32_Half;
#endif

bool isRnSharedLibraryName(const char* name) {
    if (!name || name[0] == '\0') return false;
    return std::strstr(name, "libjsi.so") != nullptr ||
           std::strstr(name, "libreactnative.so") != nullptr ||
           std::strstr(name, "libhermesvm.so") != nullptr ||
           std::strstr(name, "libhermes.so") != nullptr ||
           std::strstr(name, "libhermestooling.so") != nullptr;
}

bool matchDynSymInPhdr(const struct dl_phdr_info* info, const char* needle, bool exactMatch) {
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
                ptr >= static_cast<uintptr_t>(info->dlpi_addr)
                    ? ptr
                    : static_cast<uintptr_t>(info->dlpi_addr) + ptr
            );
        } else if (d->d_tag == DT_STRSZ) {
            strsz = static_cast<size_t>(d->d_un.d_val);
        }
    }
    if (!strtab || strsz == 0 || strsz > 32 * 1024 * 1024) return false;

    const size_t needleLen = std::strlen(needle);
    size_t pos = 0;
    while (pos < strsz) {
        const char* cur = strtab + pos;
        size_t len = strnlen(cur, strsz - pos);
        if (exactMatch) {
            if (len == needleLen && std::memcmp(cur, needle, needleLen) == 0) {
                return true;
            }
        } else {
            if (len >= needleLen && std::strstr(cur, needle) != nullptr) {
                return true;
            }
        }
        pos += len + 1;
    }
    return false;
}

bool findSymbolInRnLibs(const char* symName, bool exactMatch = true, std::string* foundInOut = nullptr) {
    if (exactMatch && dlsym(RTLD_DEFAULT, symName) != nullptr) {
        if (foundInOut) *foundInOut = "RTLD_DEFAULT";
        return true;
    }

    // Walk loaded ELF headers directly via dl_iterate_phdr so Android linker namespaces
    // (e.g. Xposed module clns vs target app clns) and RTLD_LOCAL never hide libjsi.so symbols.
    struct PhdrCtx {
        const char* needle;
        bool exactMatch;
        bool found;
        std::string foundIn;
    };
    PhdrCtx ctx{symName, exactMatch, false, ""};
    dl_iterate_phdr(
        [](struct dl_phdr_info* info, size_t, void* data) -> int {
            auto* c = static_cast<PhdrCtx*>(data);
            if (!info || !isRnSharedLibraryName(info->dlpi_name)) return 0;
            if (matchDynSymInPhdr(info, c->needle, c->exactMatch)) {
                c->found = true;
                c->foundIn = info->dlpi_name;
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

bool findSizedSymbolInRnLibs(const char* sym64, const char* sym32, std::string* foundInOut = nullptr) {
#if defined(__LP64__)
    return findSymbolInRnLibs(sym64, true, foundInOut);
#else
    return findSymbolInRnLibs(sym32, true, foundInOut);
#endif
}

enum class JsiAbiTier {
    Unknown,
    Pre79,   // RN 0.75 - 0.77 (71+ virtuals, no ICast, no createObjectWithPrototype; requires positive queueMicrotask + createValueFromJsonUtf8)
    Rn79_80, // RN 0.79 - 0.80 (80 virtuals, UTF-16 + prototype, no ICast)
    Rn81,    // RN 0.81        (82 virtuals, ICast + setRuntimeDataImpl, no deleteProperty)
    Rn82_85, // RN 0.82 - 0.85 (88 virtuals, ICast + setRuntimeDataImpl + deleteProperty, no IRuntime/TypedArray)
    Rn86_89, // RN 0.86 - 0.89 (109 virtuals, IRuntime : ICast + isTypedArray + detached)
};

const char* tierName(JsiAbiTier tier) {
    switch (tier) {
        case JsiAbiTier::Pre79:   return "abi_pre79 (RN 0.75-0.77)";
        case JsiAbiTier::Rn79_80: return "abi_79_80 (RN 0.79-0.80)";
        case JsiAbiTier::Rn81:    return "abi_81 (RN 0.81)";
        case JsiAbiTier::Rn82_85: return "abi_82_85 (RN 0.82-0.85)";
        case JsiAbiTier::Rn86_89: return "abi_86_89 (RN 0.86-0.89)";
        case JsiAbiTier::Unknown: return "unknown";
    }
    return "unknown";
}

JsiAbiTier detectJsiAbiTier() {
    // 1. RN 0.86-0.89 anchors (IRuntime : ICast + TypedArray / ArrayBuffer::detached)
    const bool hasIsTypedArray = findSymbolInRnLibs("_ZNK8facebook3jsi7Runtime12isTypedArrayERKNS0_6ObjectE");
    const bool hasDetached = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime8detachedERKNS0_11ArrayBufferE");

    // 2. RN 0.81+ ICast & RuntimeData anchors, RN 0.82+ deleteProperty anchor
    const bool hasCast = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime13castInterfaceERKNS0_4UUIDE");
    const bool hasRtData = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime18setRuntimeDataImplERKNS0_4UUIDEPKvPFvS6_E");
    const bool hasDel = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime14deletePropertyERKNS0_6ObjectERKNS0_5ValueE");

    // 3. RN 0.78+ / 0.79+ prototype & UTF-16 anchors
    const bool hasCreateObjProto = findSymbolInRnLibs("_ZN8facebook3jsi7Runtime25createObjectWithPrototypeERKNS0_5ValueE");
    const bool hasUtf16Prop = findSizedSymbolInRnLibs(
        "_ZN8facebook3jsi7Runtime25createPropNameIDFromUtf16EPKDsm",
        "_ZN8facebook3jsi7Runtime25createPropNameIDFromUtf16EPKDsj"
    );

    // 4. Positive anchors for RN 0.75-0.77 (prevents matching <=0.74 or non-standard JSI)
    const bool hasJsonUtf8 = findSizedSymbolInRnLibs(
        "_ZN8facebook3jsi7Runtime23createValueFromJsonUtf8EPKhm",
        "_ZN8facebook3jsi7Runtime23createValueFromJsonUtf8EPKhj"
    );
    const bool hasQueueMicrotask = findSymbolInRnLibs("14queueMicrotaskERK", /*exactMatch=*/false);

    JsiAbiTier detected = JsiAbiTier::Unknown;
    if (hasCast && hasIsTypedArray && hasDetached) {
        detected = JsiAbiTier::Rn86_89;
    } else if (hasCast && hasRtData && hasDel && !hasIsTypedArray && !hasDetached) {
        detected = JsiAbiTier::Rn82_85;
    } else if (hasCast && hasRtData && !hasDel && !hasIsTypedArray && !hasDetached) {
        detected = JsiAbiTier::Rn81;
    } else if (hasUtf16Prop && hasCreateObjProto && !hasCast && !hasRtData && !hasDel && !hasIsTypedArray) {
        detected = JsiAbiTier::Rn79_80;
    } else if (hasJsonUtf8 && hasQueueMicrotask && !hasCreateObjProto && !hasUtf16Prop &&
               !hasCast && !hasRtData && !hasDel && !hasIsTypedArray) {
        detected = JsiAbiTier::Pre79;
    }

    XH_LOGI(
        "JSI ABI probe -> %s [typedArr=%d detached=%d cast=%d rtData=%d del=%d utf16=%d objProto=%d jsonUtf8=%d microtask=%d]",
        tierName(detected),
        hasIsTypedArray ? 1 : 0,
        hasDetached ? 1 : 0,
        hasCast ? 1 : 0,
        hasRtData ? 1 : 0,
        hasDel ? 1 : 0,
        hasUtf16Prop ? 1 : 0,
        hasCreateObjProto ? 1 : 0,
        hasJsonUtf8 ? 1 : 0,
        hasQueueMicrotask ? 1 : 0
    );
    return detected;
}

} // namespace

extern "C" int xhermes_jsi_install_cpp(uintptr_t runtimePtr) {
    if (runtimePtr == 0) {
        XH_LOGW("xhermes_jsi_install_cpp called with null runtime pointer.");
        return 0;
    }

    std::lock_guard<std::mutex> lock(g_jsiInstallMutex);

    switch (detectJsiAbiTier()) {
        case JsiAbiTier::Rn86_89:
            return xhermes_jsi_install_86_89(runtimePtr);
        case JsiAbiTier::Rn82_85:
            return xhermes_jsi_install_82_85(runtimePtr);
        case JsiAbiTier::Rn81:
            return xhermes_jsi_install_81(runtimePtr);
        case JsiAbiTier::Rn79_80:
            return xhermes_jsi_install_79_80(runtimePtr);
        case JsiAbiTier::Pre79:
            return xhermes_jsi_install_pre79(runtimePtr);
        case JsiAbiTier::Unknown:
            XH_LOGI("Target process JSI ABI did not match any verified vtable tier; using HTTP loopback fallback.");
            return 0;
    }
    return 0;
}
