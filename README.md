<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="README.tr.md">Türkçe</a>
</p>

# XHermes

**XHermes** is an **Xposed / LSPosed / [Vector](https://github.com/JingMatrix/Vector) / [NPatch](https://github.com/7723mod/NPatch)** module for Android designed to intercept React Native (**Hermes**, **Static Hermes**, and **JSC**) JavaScript bundle loading, inject custom pre/post scripts, load native `.so` libraries and invoke them synchronously from Hermes via **Rust + `libffi` + JSI**, block original JS bundles, inject an isolated full-screen WebView, manage **Frida Gadget**, and control everything remotely via Web Studio, VS Code, or MCP.

---

## 📌 Module Features

- **JavaScript Script Injection**:
  - **Pre-Script**: Runs custom JavaScript before the target app's original JS bundle loads.
  - **Post-Script**: Runs custom JavaScript right after the original JS bundle finishes loading.
  - Supports both Legacy (`CatalystInstanceImpl`) and Bridgeless (`ReactInstance`) React Native architectures.
- **In-App Syntax-Highlighted Code Editor**:
  - High-contrast JavaScript syntax highlighting, synchronized line numbers, quick-insert toolbar (`Tab`, `{}`, `()`, `[]`, `=>`, `""`, `;`, `console.log()`), Undo/Redo, and fullscreen editing mode.
  - **Large File Fast Mode (`>18 KB`)**: Automatically switches to a lightweight plain editor for large scripts to avoid UI lag; smaller files can toggle **Highlight / Plain** with one tap.
- **Dynamic Library Injection (`.so`), Direct `JNI_OnLoad`, and Rust + `libffi` Hermes FFI Bridge**:
  - Add `.so` libraries via Android's **Document Picker (SAF)**, Remote Server, or VS Code; files are transferred over Binder IPC (`SettingsProvider`) into the target app's private storage and loaded via `System.load()` according to ABI compatibility.
  - **Load Stages**: `early` (right after `Application.attach`), `before_bundle` (before bundle & Pre-Script), and `after_bundle` (after bundle).
  - **Direct `JNI_OnLoad` (Zero-Overhead, HTTP-Free Native Bridge)**: Because every injected `.so` is loaded via `System.load()` directly inside the target process, its `JNI_OnLoad(JavaVM *vm, void *reserved)` executes immediately with **no HTTP/loopback layer** — ideal for native C/C++ hooks (Dobby, ShadowHook, PLT/GOT), JNI registrations, or custom JSI bindings.
  - **Rust + `libffi` `dlopen`/`dlsym` FFI Bridge (`libxhermes_ffi.so` — Multi-ABI JSI `HostFunction` + Automatic Fallback)**: Call plain `extern "C"` functions directly from Hermes JS without writing `JNI_OnLoad`. Powered by a memory-safe **Rust (`xhermes_ffi_core`)** + **`libffi`** core, vendored JSI sources (`android/xhermes-ffi/third_party/jsi/` with Meta MIT `LICENSE`, zero `node_modules` dependency) compiled into **5 namespace-isolated C++20 ABI adapters** (`pre79`: RN `0.75–0.77`, `79_80`: `0.79–0.80`, `81`: `0.81`, `82_85`: `0.82–0.85`, `86_89`: `0.86–0.89`), and linker symbol isolation (`--version-script`). Panic-safe (`catch_unwind`), `dlopen` handle cached, RFC 8259 JSON compliant, and supports **up to 32 mixed `int`/`ptr`/`str`/`bool`/`f32`/`f64` arguments** across all 4 Android ABIs. At runtime, `dl_iterate_phdr` symbol probing selects the matching adapter so calls execute synchronously in memory via **JSI `HostFunction` (`ffiMode: "jsi"`) with zero HTTP overhead**; unmatched/older (`<=0.74`, `0.78`, etc.) or unknown future RN versions safely fall back to the local loopback HTTP bridge:
    ```js
    // Synchronous JSI call (no HTTP, zero network overhead)
    if (globalThis.__XHermes.jsiReady) {
      const sumSync = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
      const result = sumSync(3, 5); // 8
    }
    // Universal async API (uses JSI in-process when available, loopback fallback otherwise)
    const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
    const asyncResult = await sum(3, 5); // 8
    ```
  - **Library Introspection & Pointer Toolkit (`__XHermes`):** Inspect loaded libraries and runtime state directly from JS with `getSymbols`, `getPtr`, `getBaseAddress`, `isLoaded`, `isJNI`, and `isFrida`, alongside ARM64 TBI-safe `wrapPtr` / `unwrapPtr` / `isNullPtr` / `alloc` / `free` / `convertPtr` (strings, `TypedArray`/`ArrayBuffer`, typed arrays, ABI-aligned C `struct`s) with both universal async and synchronous `*Sync` JSI variants.
  - **Native → JS Event / Callback Queue (`xhermes_emit_event` / `onEvent`)**: Injected native `.so` libraries can push asynchronous events from any native thread via `xhermes_emit_event(topic, jsonPayload)`, and Hermes JS listens via `globalThis.__XHermes.onEvent(topic, fn)`.
  - **Live Hermes REPL (`repl.eval`)**: Evaluate live JavaScript expressions inside the running target app's Hermes VM from Web Studio, VS Code (`XHermes: Evaluate JS in Target App`), or MCP (`xhermes_eval`).
  - **ELF Exported Symbol Inspector**: Parses `.dynsym` tables directly on-device, in Web Studio, and in VS Code to search and inspect exported functions/objects of any `.so` (including `.so` files embedded inside `.xhermes` bundles).
  - For the complete `JNI_OnLoad`, `extern "C"` FFI, JSI, and `globalThis.__XHermes` API reference, see: **[Wiki — FFI & Native](https://github.com/GokturkA1/XHermes/wiki/FFI-and-Native)** ([docs/FFI_AND_NATIVE.md](docs/FFI_AND_NATIVE.md)).
- **Frida Gadget Injection (Official GitHub Auto-Download & Custom Mode)**:
  - One-tap **Frida Gadget** activation per target app (`libfrida-gadget.so` + auto-generated `libfrida-gadget.config.so`).
  - **GitHub (Official Auto)**: Lists `frida/frida` releases, downloads the ABI-matched `.so.xz` asset, decompresses it locally, validates ELF + SHA-256, and manages version switching.
  - **Custom Frida (`.so`)**: Also supports user-supplied custom `libfrida-gadget.so` binaries.
  - Easily switch between **Listen (Resume)**, **Wait-on-Load**, and **Script** modes with address/port/stage configuration and live config preview (synced across Android and Web Studio).
- **Remote Connection, QR Pairing & Sync (XHMP v1)**:
  - JSON-RPC 2.0 over WebSocket (**XHMP v1**) syncs scripts, target app profiles, `.so` libraries, and `.xhermes`/`.zip` bundles bidirectionally with [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server) and [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode).
  - **One-Tap QR Pairing (`xhermes://pair`)**: Scan the QR code generated in Web Studio using the in-app **Scan QR** button or system camera to auto-fill the server URL (LAN IP or ngrok) and Auth Token.
- **Bundle Package (Module) Support (`.xhermes` / `.zip`)**:
  - Package `manifest.json`, Pre/Post scripts, user-configurable `options`, and isolated `.so` libraries (`SONAME` / `DT_NEEDED` preserved) into a single ZIP archive and manage them in the **Modules** tab without conflicting with manual settings.
  - For the full manifest & packaging specification, see: **[Wiki — Bundle Manifest](https://github.com/GokturkA1/XHermes/wiki/Bundle-Manifest)** ([docs/BUNDLE_MANIFEST.md](docs/BUNDLE_MANIFEST.md)).
- **Vector Self-Scope Activation Detection & LibXposed API 102**:
  - When scoped to itself (`net.gokturka.xhermes`), verifies module activation and framework version directly via **LibXposed API 102** (`minApiVersion=101`, `targetApiVersion=102`, Vector / modern LSPosed / NPatch); calls API 102 `detach()` in non-target or disabled processes to eliminate unnecessary hook overhead.
- **Shizuku / Sui Integration (UserService API)**:
  - Uses the modern **Shizuku / Sui (`v13.1.5`) AIDL UserService** architecture instead of raw `su` shell calls.
  - Includes a live **Shizuku / Sui Indicator** on the Home screen (Sui/Shizuku mode, UID, API version, one-tap permission request); features requiring elevated privileges automatically appear disabled when permission is not granted.
- **Remote Target App Restart (`apps.restart`)**:
  - One-click force-stop and relaunch of target apps from Android UI, Web Studio, VS Code, or MCP via Shizuku / Sui.
- **Live Log Streaming (`logs.entry`) & Background Daemon Service**:
  - Streams `XHermes`, `XHermes-FFI`, `ReactNativeJS`, `Vector`, and `LSPosed-Bridge` logcat output to the dedicated **Logs** tab (with category filters & export) and simultaneously to Web Studio, VS Code, and MCP clients.
  - **Background Daemon (`XHermesDaemonService`)**: Android Foreground Service keeps remote connections and live log collection active even when switching apps or locking the screen.
- **First-Launch Onboarding & Customizable MD3 UI**:
  - **Onboarding Screen (`OnboardingScreen`)**: Clean first-launch welcome flow with optional, user-controlled Notification (Android 13+) and Shizuku / Sui / Nightzuku permission steps.
  - **Appearance & Navigation**: Switch between **Dark / Light Theme** and **Floating Bottom Navbar (sliding pill) / Sidebar** in Settings.
  - **Module Details**: Inspect installed `.xhermes` metadata, target settings, embedded `.so` libraries + exported symbols, and Pre/Post script previews, and restart the target app directly.
- **Hybrid `.zip` / `.json` Backup & Restore & Auto-Update Check**:
  - Automatically exports a streaming `.zip` archive (including custom `.so` libraries and installed `.xhermes` bundles while excluding large official `frida-gadget-*.so` binaries) when native libraries or modules are present, or a lightweight `.json` file otherwise — with SAF `fsync()` + read-back integrity verification and auto-detected `.zip`/`.json` import.
  - Silent startup update check via GitHub Releases API with a dismissible top banner (**Download ↗**) plus manual check in Settings.
- **Block Original Bundle**: Cancels loading of the target app's original JavaScript bundle at hook level.
- **Optimized WebView Injection & `ReactActivityDelegate` Isolation**: Isolates `ReactActivityDelegate` / `ReactDelegate` lifecycle methods and third-party telemetry exceptions to render a full-lifecycle `android.webkit.WebView` (`onResume`, `onPause`, `onDestroy`, `onBackPressed`, third-party cookies, `WebChromeClient`, and Chrome DevTools debugging).
- **Hollow Process Mode**:
  - Bypasses `Application.onCreate` and declared `ContentProvider` initialization.
  - Suppresses unhandled exceptions in Activity lifecycle callbacks (`onCreate`, `onResume`, `onWindowFocusChanged`, etc.).
- **React Native App Detection**: Scans installed packages using LibChecker-style native library rules to badge React Native apps in the list.
- **XLog**: Centralizes module logging under `TAG = "XHermes"`.

---

## ⚠️ Current Limitations & Known Caveats

XHermes hooks into target app runtimes at a low level; depending on the target application's build configuration, the following caveats apply:

1. **Hollow Process Side Effects**:
   - Bypassing `Application.onCreate` and `ContentProvider` prevents the app's native/Java SDKs from initializing. Injected JS calling those NativeModules may receive `undefined` or cause the target process to terminate.
   - In standard WebView mode (when both `Hollow Process` and `Block Original Bundle` are off), some apps may continue loading their original JS bundle in the background.

2. **React Native Version & Obfuscation Differences**:
   - Heavily obfuscated (R8 / ProGuard / DexGuard) or heavily customized React Native forks may rename internal Java classes/methods so not every hook matches automatically.
   - **Synchronous JSI (`bindSync`) Multi-ABI Coverage**: XHermes bundles 5 namespace-isolated vendored JSI ABI adapters (`pre79`: RN `0.75–0.77`, `79_80`: `0.79–0.80`, `81`: `0.81`, `82_85`: `0.82–0.85`, `86_89`: `0.86–0.89`) selected dynamically at runtime (`ffiMode: "jsi"`). Unmatched/older (`<=0.74`, `0.78`, etc.) or unknown future RN ABIs automatically fall back to the local `127.0.0.1` loopback HTTP bridge (`ffiMode: "loopback"`) to avoid vtable mismatches (`bind()`, `callSymbol()`, and `onEvent()` continue working normally; only `*Sync` JSI methods are disabled).

---

## 📱 Supported Applications & ABIs

- **Target Apps**: Any React Native app using **Hermes**, **Static Hermes**, or **JSC**.
- **Android ABIs**: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` (all 4 included in the universal APK).

---

## 📋 Requirements

- **Android Version**: Android 7.0 (API 24) or higher.
- **Xposed Framework**:
  - **[Vector](https://github.com/JingMatrix/Vector) / LSPosed** (rooted devices — LibXposed API 101/102; optionally scope `net.gokturka.xhermes` for self-scope status detection)
  - **[NPatch](https://github.com/7723mod/NPatch)** (rootless APK patching with LibXposed API 101/102 support)
- **Scope**: Add the target React Native app to XHermes's scope in your Xposed manager.
- **Shizuku / Sui (Optional)**: Required only for one-tap target app restart and live logcat streaming (core injection works without it).
- **Important**: **Never** add the `android` system package to the module scope.

---

## 🛠️ Installation & Usage

1. **Install APK**: Download and install the latest `XHermes-v*-release.apk` (or `debug.apk`) from [Releases](https://github.com/GokturkA1/XHermes/releases).
2. **Enable Module**: Enable XHermes in **[Vector](https://github.com/JingMatrix/Vector)** / LSPosed (rooted) or patch the target APK with **[NPatch](https://github.com/7723mod/NPatch)** (rootless), and add your target app to scope.
3. **Configure**: Open XHermes:
   - **Apps**: Add target apps and configure Pre/Post scripts, Dynamic Libraries (`.so`), Frida Gadget, WebView, or Hollow Process.
   - **Scripts**: Write JS with the syntax-highlighted editor and attach `.so` files via **Pick File** to inspect exported symbols.
   - **Modules**: Install `.xhermes` / `.zip` bundles and configure their `options`.
   - **Settings**: Optionally connect to **Remote Server (XHMP v1)** via manual entry or **Scan QR**.
4. **Restart Target App** (Force Stop + relaunch).

---

## 🔗 Ecosystem & Documentation

- **📦 Xposed Modules Repo:** [Xposed-Modules-Repo/net.gokturka.xhermes](https://github.com/Xposed-Modules-Repo/net.gokturka.xhermes)
- **📚 Documentation (GitHub Wiki):** [XHermes Wiki](https://github.com/GokturkA1/XHermes/wiki) | [Türkçe Wiki](https://github.com/GokturkA1/XHermes/wiki/Home-TR)
- **🔒 Security Policy:** [SECURITY.md](SECURITY.md) | [SECURITY.tr.md](SECURITY.tr.md)
- **🗺️ Roadmap / TODO:** [TODO.md](TODO.md) | [TODO.tr.md](TODO.tr.md)
- **Remote Server & Web Studio:** [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server)
- **VS Code Extension (`.vsix`):** [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode)

---

## 💻 Building from Source & CI/CD

GitHub Actions ([android-build.yml](.github/workflows/android-build.yml)) runs Rust + `libffi` unit tests, cross-compiles all 4 Android ABIs, builds Debug & Release APKs, verifies exported symbols, and publishes releases on `v*` tags.

### Fixed Release Keystore Signing (GitHub Secrets)
To sign Release APKs with a fixed keystore (allowing in-place upgrades without uninstalling), configure these 4 Repository Secrets (otherwise CI falls back to `debug.keystore`):
- `RELEASE_KEYSTORE_BASE64`: `base64 -w 0 release.keystore`
- `RELEASE_KEYSTORE_PASSWORD`: Keystore password
- `RELEASE_KEY_ALIAS`: Key alias
- `RELEASE_KEY_PASSWORD`: Key password

### Local Build Requirements
- Node.js `v22+`
- JDK `17+`
- Rust (`stable` + `aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android`, `x86_64-linux-android` targets) and `autoconf` / `automake` / `libtool` (for `libffi`)
- Android SDK (API `36`), Build Tools `36.0.0`, CMake `3.22.1`, & NDK `27.1.12297006`

### Commands
```bash
npm install

# Cross-compile the Rust + libffi FFI core for all 4 Android ABIs
./android/xhermes-ffi/build-rust.sh

cd android
./gradlew assembleDebug assembleRelease

# F-Droid compliant build (omits GitHub Frida auto-download & update checker)
./gradlew assembleRelease -PIS_FDROID=true
```
*Output APKs: `android/app/build/outputs/apk/debug/app-debug.apk` and `android/app/build/outputs/apk/release/app-release.apk`*

---

## 📄 License

- **Main App & Xposed Module:** [GPL-3.0-only](LICENSE)
- **Native Rust FFI Core (`android/xhermes-ffi/rust/`):** Apache-2.0
- **Vendored React Native JSI Headers (`android/xhermes-ffi/third_party/jsi/`):** MIT (Meta Platforms, Inc.)
