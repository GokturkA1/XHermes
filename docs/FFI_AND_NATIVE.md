<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="FFI_AND_NATIVE.tr.md">Türkçe</a>
</p>

# XHermes Native `.so` Injection, `JNI_OnLoad` & FFI Reference

This document provides a complete reference for injecting native C/C++/Rust `.so` libraries into React Native processes with **XHermes**, covering both integration paths (**`JNI_OnLoad`** and **`extern "C"` FFI**), the **Rust + `libffi` + Synchronous JSI `HostFunction`** layer, the **Native → JS Event Queue**, and the full **`globalThis.__XHermes`** API.

> **Note:** In React Native / Hermes, always access the global object via **`globalThis`** rather than `global` (`globalThis.__XHermes`).

---

## 1. Two Native Integration Paths

XHermes transfers all configured `.so` libraries (manual or `.xhermes` bundle) over Binder IPC (`SettingsProvider`) into the target app's private directory (`/data/user/0/<targetPkg>/files/xhermes_libs/...`), verifies ABI compatibility, and loads them into the target process via Android's **`System.load(path)`** at the configured stage (`early`, `before_bundle`, `after_bundle`).

### Path A: Direct `JNI_OnLoad` (Zero-Overhead, HTTP-Free, Full Native Control)

As soon as a `.so` is loaded with `System.load()`, Android ART automatically invokes **`JNI_OnLoad(JavaVM* vm, void* reserved)`** if exported.

- **When to use:**
  - Installing native C/C++ hooks (Dobby, ShadowHook, PLT/GOT, inline hooks, etc.).
  - Interacting directly with the target app's Java/Kotlin classes via JNI.
  - Running background native threads or C++ SDKs (e.g. audio/network engines) that push events to JS.
  - Zero-latency execution with no HTTP or loopback bridge.

#### Example C++ (`JNI_OnLoad` + Native → JS Event Emission)
```cpp
#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "MyNativeMod", __VA_ARGS__)

// Optional access to XHermes's built-in libxhermes_ffi.so event queue
using EmitEventFn = void (*)(const char* topic, const char* payload);

static void emitToJs(const char* topic, const char* jsonPayload) {
    auto fn = reinterpret_cast<EmitEventFn>(dlsym(RTLD_DEFAULT, "xhermes_emit_event"));
    if (fn) {
        fn(topic, jsonPayload);
    }
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    LOGI("MyNativeMod loaded in target process via JNI_OnLoad!");

    // Initialize your native hooks, JNI RegisterNatives, or SDK threads here
    emitToJs("mymod.ready", "{\"status\":\"initialized\"}");

    return JNI_VERSION_1_6;
}
```

---

### Path B: Plain `extern "C"` Functions & Built-in FFI Bridge (`libxhermes_ffi.so`)

To call plain C/C++/Rust functions directly from Hermes JS without writing JNI boilerplate, use XHermes's built-in **Rust + `libffi` (`xhermes_ffi_core`)** bridge (**`libxhermes_ffi.so`**). The FFI call engine (`libffi` `ffi_call` with mixed types & up to 32 arguments), `dlopen` handle cache, panic guard (`catch_unwind`), `serde_json` marshalling, and event ring buffer are implemented in memory-safe **Rust**, paired with a vendored multi-ABI C++20 JSI adapter layer (`android/xhermes-ffi/third_party/jsi/` with Meta MIT `LICENSE`, zero `node_modules` dependency) and linker `--version-script` symbol isolation.

#### Transport Layer (`ffiMode`)
1. **Synchronous Multi-ABI JSI `HostFunction` (`ffiMode === "jsi"`, Primary)**:
   - XHermes captures the target React Native process's `facebook::jsi::Runtime*` and probes the loaded `libjsi.so` / `libreactnative.so` ELF `PT_DYNAMIC` → `DT_STRTAB` directly via `dl_iterate_phdr` (bypassing Android linker namespace / `RTLD_LOCAL` isolation).
   - `libxhermes_ffi.so` embeds **5 namespace-isolated vendored JSI ABI adapters** selected dynamically at runtime:
     - `pre79` (RN `0.75–0.77`, validated via positive anchor symbol)
     - `79_80` (RN `0.79–0.80`)
     - `81` (RN `0.81`)
     - `82_85` (RN `0.82–0.85`)
     - `86_89` (RN `0.86–0.89`)
   - When an adapter matches, XHermes installs C++ `HostFunction`s directly onto Hermes `globalThis` (`__xhermesJsiCall`, `__xhermesJsiHas`, `__xhermesJsiCtl`, `__xhermesJsiEvents`, `__xhermesJsiEmit`).
   - **No HTTP server, port, or `fetch` is used** — calls execute synchronously in memory with microsecond latency (`bindSync`, `callSymbolSync`, `hasSymbolSync`, `*Sync` helpers).
   - Universal async methods (`bind`, `callSymbol`, `hasSymbol`, introspection & memory helpers) also route directly through JSI when active.
2. **Loopback HTTP Bridge (`ffiMode === "loopback"`, Automatic Fallback)**:
   - On unmatched or older RN JSI ABIs (`<=0.74`, `0.78`, etc.) or unknown future RN releases with breaking vtable changes, XHermes safely skips JSI installation and automatically falls back to the local `127.0.0.1:<random_port>` loopback HTTP bridge (`Promise`-based async API) without crashing.

#### Example C/C++ Library (`libdemo.so`)
```cpp
#include <cstdint>
#include <cstdio>

extern "C" {

// visibility("default") ensures symbols appear in .dynsym
__attribute__((visibility("default")))
int32_t sum(int32_t a, int32_t b) {
    return a + b;
}

__attribute__((visibility("default")))
double multiply_f64(double a, double b) {
    return a * b;
}

// NOTE: For "str" (const char*) returns, XHermes copies the string and NEVER calls free()!
// Always return a static or thread_local buffer.
__attribute__((visibility("default")))
const char* greet(const char* name) {
    static thread_local char buf[256];
    std::snprintf(buf, sizeof(buf), "Hello, %s!", name ? name : "world");
    return buf;
}

} // extern "C"
```

#### Example Hermes JS Usage
```js
const xh = globalThis.__XHermes;

// 1. Synchronous JSI calls (when ffiMode === "jsi")
if (xh.jsiReady) {
  const sumSync = xh.bindSync("libdemo.so", "sum", "i32", ["i32", "i32"]);
  const greetSync = xh.bindSync("libdemo.so", "greet", "str", ["str"]);
  console.log("sumSync:", sumSync(7, 5));         // 12
  console.log("greetSync:", greetSync("Hermes")); // "Hello, Hermes!"
}

// 2. Universal Async API (works on both JSI and Loopback fallback)
const mul = xh.bind("libdemo.so", "multiply_f64", "f64", ["f64", "f64"]);
mul(3.5, 2.0).then(res => console.log("mul:", res)); // 7
```

---

## 2. Supported FFI Types, Argument Limits & Return Values

### Type Table
| Type Name | C / C++ Equivalent | As Parameter | As Return Type | JS Representation |
| :--- | :--- | :---: | :---: | :--- |
| `"void"` | `void` | — | ✓ | `null` |
| `"i8"` / `"u8"` | `int8_t` / `uint8_t` | ✓ | ✓ | `number` |
| `"i16"` / `"u16"` | `int16_t` / `uint16_t` | ✓ | ✓ | `number` |
| `"i32"` / `"u32"` | `int32_t` / `uint32_t` | ✓ | ✓ | `number` |
| `"i64"` | `int64_t` | ✓ | ✓ | `number` *(±2⁵³ precision)* |
| `"u64"` | `uint64_t` | ✓ | ✓ | `number` *(accepts `"0x..."` hex string)* |
| `"ptr"` | `void*` / `uintptr_t` | ✓ *(ARM64 TBI tagged-ptr safe)* | ✓ | `number` *(or `"0x..."` string arg)* |
| `"bool"` | `bool` / `int32_t` | ✓ (`true`/`1` → `1`, else `0`) | ✓ | `boolean` |
| `"str"` | `const char*` (UTF-8) | ✓ *(valid for call duration)* | ✓ *(copied, never `free()`'d)* | `string \| null` |
| `"f32"` | `float` | ✓ *(mixed lists supported)* | ✓ | `number` |
| `"f64"` | `double` | ✓ *(mixed lists supported)* | ✓ | `number` |

### Argument Limits & `libffi` Dynamic Calling
- **Maximum Arguments:** **0 to 32 arguments** (`argTypes.length <= 32`).
- **Arbitrary Mixed Types:** Powered by `libffi` (`ffi_call`), `str`, `f64`, `i32`, `f32`, `u64`, `ptr`, `bool`, and `i8`–`u32` arguments can be mixed in any order (e.g. `fn(const char*, double, int32_t, float, uint64_t)`).
- **Full 32-bit & 64-bit ABI Compliance:** Register pairs and stack alignment for 64-bit `i64`/`u64`/`f64` values across `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64` are handled automatically by `libffi` (`NaN`/`Infinity` returns serialize safely as `null`).
- **ExecMem / W^X Safe:** Uses `ffi_call` exclusively (no `ffi_closure` or executable JIT trampolines).
- **String Memory Management (`"str"` return):** XHermes reads the returned `const char*` into a JS string and **never calls `free()`**. Returning `NULL` yields `null` in JS.

---

## 3. Load Stages (`loadStage`) & `DT_NEEDED` Dependencies

| Stage | Trigger Point | Typical Use |
| :--- | :--- | :--- |
| `"early"` | Immediately after `Application.attach` (before `Application.onCreate` & `SoLoader`) | Frida Gadget, early native/SSL/anti-tamper hooks |
| `"before_bundle"` | Right before Hermes JS bundle & Pre-Script *(default)* | FFI libraries called from Pre-Script, SDK bridges |
| `"after_bundle"` | After original JS bundle, before Post-Script | Plugins requiring app JS to be initialized first |

- **Bundle Directory Isolation & `DT_NEEDED`**:
  - Libraries from `.xhermes` bundles are extracted under `xhermes_libs/bundles/<bundleId>/libxxx.so` with their original filenames and loaded in `manifest.json` `libraries` array order with `RTLD_NOW | RTLD_GLOBAL`.
  - If `libchild.so` depends on `libparent.so`, list **`libparent.so` first** and **`libchild.so` second** in `manifest.json`.

---

## 4. `globalThis.__XHermes` Complete API Reference

### 4.1. Properties

| Property | Type | Description |
| :--- | :--- | :--- |
| `version` | `string` | Active XHermes runtime prelude version string. |
| `abi` | `string` | Actual ABI of the target Android process (`"arm64-v8a"`, `"armeabi-v7a"`, `"x86_64"`, `"x86"`). |
| `ffiReady` | `boolean` | Whether JSI or Loopback FFI bridge is ready for calls. |
| `jsiReady` | `boolean` | Whether synchronous JSI `HostFunction` bridge is active in this process. |
| `ffiMode` | `"jsi" \| "loopback" \| "none"` | Active FFI transport (`"jsi"` → zero-HTTP sync, `"loopback"` → local fallback). |
| `replReady` | `boolean` | Whether the Live Hermes REPL channel is active. |
| `libs` | `LibInfo[]` | List of all staged `.so` libraries and their load status. |
| `bundleOptions` | `Record<string, Record<string, any>>` | User option values of active `.xhermes` modules keyed by `bundleId`. |
| `fridaGadget` | `object \| null` | `{ enabled, mode, address, port, loadStage, configPath }` when Frida Gadget Ready Mode is enabled, else `null`. |

#### `LibInfo` Shape (`__XHermes.libs[i]`)
```ts
{
  id: string;               // Unique library ID
  name: string;             // Display name (e.g. "libsum.so")
  fileName: string;         // Relative path (e.g. "bundles/my-mod/libsum.so")
  abi: string;              // "any" | "arm64-v8a" | ...
  loadStage: string;        // "early" | "before_bundle" | "after_bundle"
  path: string;             // Absolute path inside target process
  loaded: boolean;          // Whether System.load() succeeded
  error: string | null;     // Error message if load failed, else null
  hermesExportHint: string; // Optional NativeModule/TurboModule export hint
}
```

---

### 4.2. Library & Module Helpers

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `getLib(nameOrId)` | `nameOrId: string` | `LibInfo \| null` | Finds a library entry by `id`, `name`, `fileName`, or basename (`libfoo.so`). |
| `hasLib(nameOrId)` | `nameOrId: string` | `boolean` | Returns `true` if the library exists and `loaded === true`. |
| `getBundleOptions(bundleId)` | `bundleId: string` | `Record<string, any>` | Returns saved user options for the given `.xhermes` module (or `{}`). |

---

### 4.3. Synchronous JSI FFI Methods *(HTTP-Free — requires `jsiReady === true`)*

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `hasSymbolSync(lib, sym)` | `lib: string`, `sym: string` | `boolean` | Synchronously checks whether `sym` is exported by `lib`. |
| `callSymbolSync(lib, sym, retType, argTypes, args)` | `lib: string`, `sym: string`, `retType?: string` *(default `"i32"`)*, `argTypes?: string[]`, `args?: any[]` | JS value per return type | Synchronously invokes the symbol via JSI `HostFunction`. Throws JS `Error` on failure. |
| `bindSync(lib, sym, retType, argTypes)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]` | `(...args: any[]) => any` | Returns a reusable synchronous JS wrapper function. |

```js
const add = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
const total = add(10, 25); // 35 (synchronous, no Promise)
```

---

### 4.4. Universal Async FFI Methods *(Zero-HTTP via JSI when available, Loopback fallback otherwise)*

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `hasSymbol(lib, sym)` | `lib: string`, `sym: string` | `Promise<boolean>` | Checks whether `sym` is exported by `lib`. |
| `callSymbol(lib, sym, retType, argTypes, args)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]`, `args?: any[]` | `Promise<any>` | Invokes the symbol; rejects on error. |
| `bind(lib, sym, retType, argTypes)` | `lib: string`, `sym: string`, `retType?: string`, `argTypes?: string[]` | `(...args: any[]) => Promise<any>` | Returns a reusable `Promise`-returning wrapper function. |

```js
const addAsync = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
const total = await addAsync(10, 25); // 35
```

---

### 4.5. Native → JS Event / Callback Queue

When a native `.so` calls `xhermes_emit_event(topic, payload)` from any thread, events are queued in a thread-safe 256-entry ring buffer and dispatched to JS listeners (zero background CPU usage when no listeners are registered).

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `onEvent(topic, fn)` | `topic: string` *(use `"*"` for all topics)*, `fn: (payload, rawEvent) => void` | `() => void` *(unsubscribe function)* | Subscribes to native events. Valid JSON payloads are auto-parsed; `rawEvent` contains `{ id, ts, topic, payload }`. |
| `offEvent(topic, fn?)` | `topic: string`, `fn?: Function` | `void` | Removes a specific listener (or all listeners for `topic` if `fn` is omitted). |
| `emitEvent(topic, payload)` | `topic: string`, `payload: any` | `Promise<{ ok: boolean }>` | Pushes a test or inter-module event from JS into the queue. |

```js
const unsub = globalThis.__XHermes.onEvent("vivox.login", (data, ev) => {
  console.log("Vivox event:", ev.id, data);
});

// To stop listening:
unsub();
```

---

### 4.6. Library & Runtime Introspection Helpers

All introspection helpers are available as universal `Promise`-returning methods (zero-HTTP via JSI when active, Loopback fallback otherwise) **and** synchronous `*Sync` counterparts when `jsiReady === true`. The `lib` argument accepts XHermes-injected `.so` names/IDs **as well as** system and target-app libraries already loaded in the process (`"libc.so"`, `"libreactnative.so"`, `"libhermesvm.so"`, etc.).

| Method (Async / Sync) | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `getSymbols(lib)` / `getSymbolsSync(lib)` | `lib: string` | `{ functions, objects, other, total }` | Lists exported ELF dynamic symbols of a loaded `.so` (via in-memory `PT_DYNAMIC` + on-disk `.dynsym` fallback). |
| `getPtr(lib, symbol)` / `getPtrSync(lib, symbol)` | `lib: string \| "*"`, `symbol: string` | `NativePointer` | Resolves a symbol's native runtime address (`dlsym` + namespace-independent `PT_DYNAMIC` fallback) as a safe `NativePointer` (`0x0` if not found). |
| `getBaseAddress(lib)` / `getBaseAddressSync(lib)` | `lib: string` | `NativePointer` | Returns the in-memory base address of a loaded library (`dl_iterate_phdr` / `/proc/self/maps`) as a `NativePointer`. |
| `isLoaded(lib)` / `isLoadedSync(lib)` | `lib: string` | `boolean` | Checks whether a `.so` library is currently loaded in the target process (never triggers `dlopen`). |
| `isJNI(lib)` / `isJNISync(lib)` | `lib: string` | `boolean` | Detects whether a library exports `JNI_OnLoad`, `JNI_OnUnload`, or any `Java_*` JNI entry points. |
| `isFrida()` / `isFridaSync()` | — | `boolean` | Checks whether Frida Gadget or Frida Agent runtime is active in the current process without blocking network probes. |

---

### 4.7. Pointer & Memory Marshalling Toolkit (`NativePointer`)

| Method (Async / Sync) | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `wrapPtr(addr)` *(always sync)* | `addr: string \| number \| bigint \| NativePointer \| null` | `NativePointer` | Wraps a raw address into an ARM64 TBI-safe 64-bit `NativePointer` handle. |
| `unwrapPtr(ptr)` *(always sync)* | `ptr: any` | `string` (`"0x..."`) | Unwraps a `NativePointer` or raw address to its canonical `"0x..."` hex string. |
| `isNullPtr(ptr)` *(always sync)* | `ptr: any` | `boolean` | Returns `true` if `ptr` represents `null` / `0x0`. |
| `alloc(size)` / `allocSync(size)` | `size: number` | `NativePointer` | Allocates a zero-initialized managed native buffer (safely released with `free`). |
| `free(ptr)` / `freeSync(ptr)` | `ptr: NativePointer \| string \| number` | `boolean` | Releases a buffer allocated by `alloc` / `convertPtr` (safe against double-free and invalid pointers, returning `false`). |
| `convertPtr(value, type?)` / `convertPtrSync(value, type?)` | `value: string \| TypedArray \| ArrayBuffer \| any[] \| object \| number`, `type?: string \| object` | `NativePointer` | Marshals JS values (UTF-8 / `"utf16"` strings, `TypedArray`/`ArrayBuffer`, typed arrays `"i32"`/`"f64"`, ABI-aligned C `struct` schemas, or JSON objects) into a managed native buffer and returns its `NativePointer`. |

#### `NativePointer` Handle Methods
- **Always Synchronous:** `isNull()`, `add(offset)`, `sub(offset)`, `equals(other)`, `toHex()`, `toString()`, `toJSON()` (can be passed directly as a `"ptr"` argument to `callSymbol` / `bind`).
- **Memory Read / Write (Async + `*Sync`):** `readUtf8(maxLen?)`, `readBytes(len)` (`Uint8Array`), `writeBytes(buf)`, `writeUtf8(str)`, `free()`.

```js
const xh = globalThis.__XHermes;

// Library & runtime introspection
const loaded = await xh.isLoaded("libreactnative.so");
const base = await xh.getBaseAddress("libc.so");
const getpidPtr = await xh.getPtr("libc.so", "getpid");
console.log("RN loaded:", loaded, "libc:", base.toHex(), "getpid:", getpidPtr.toHex(), "frida:", await xh.isFrida());

// Managed buffers, C struct packing, and safe memory I/O
const strPtr = await xh.convertPtr("Hello Hermes!");
console.log("UTF-8:", await strPtr.readUtf8());
await strPtr.free();

const structPtr = await xh.convertPtr(
  { flags: 1, scale: 2.5, target: base },
  { flags: "u8", scale: "f64", target: "ptr" }
);
const rawBytes = await structPtr.readBytes(24);
await xh.free(structPtr);
```

---

### 4.8. React Native NativeModule / TurboModule Helpers

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `getExport(nameOrId)` | `nameOrId: string` | `any \| null` | Looks up the library's `hermesExportHint` (or direct name) on `globalThis[name]` and `globalThis.__turboModuleProxy(name)`. |
| `callNative(moduleName, methodName, ...args)` | `moduleName: string`, `methodName: string`, `...args: any[]` | Method return value | Calls `methodName` on the object resolved by `getExport(moduleName)`; throws `Error` if not found. |

---

## 5. Debugging Tips

- **Check active FFI mode:** Evaluate `globalThis.__XHermes.ffiMode` and `globalThis.__XHermes.libs` in Live Hermes REPL or a Post-Script.
- **`Symbol not found`:**
  - Ensure C++ functions are wrapped in `extern "C"` (to prevent name mangling) and marked `__attribute__((visibility("default")))`.
  - Use the **`ƒ Symbols`** inspector in XHermes (Android / Web Studio / VS Code) to verify the exact exported `.dynsym` names.
- **Logcat tags:** Native loading and FFI/JSI diagnostics log under `XHermes` and `XHermes-FFI`.
