<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="README.tr.md">Türkçe</a>
</p>

# XHermes

**XHermes** is an **Xposed / LSPosed / [Vector](https://github.com/JingMatrix/Vector) / [NPatch](https://github.com/7723mod/NPatch)** module for Android that intercepts React Native (**Hermes**, **Static Hermes**, and **JSC**) bundle loading to inject custom JS scripts and native `.so` libraries, invoke C/Rust functions from Hermes via **Rust + `libffi` + JSI**, block original bundles, inject an isolated WebView, manage **Frida Gadget**, and control everything remotely via **Web Studio**, **VS Code**, or **MCP**.

---

## 📌 Features

- **JavaScript Injection (`Pre` / `Post` Scripts)**: Runs custom JS before or right after the target app's bundle loads on both Legacy (`CatalystInstanceImpl`) and Bridgeless (`ReactInstance`) React Native architectures.
- **In-App Code Editor**: JS syntax highlighting, line numbers, quick-insert toolbar, Undo/Redo, fullscreen mode, and automatic plain-text Fast Mode for large scripts (`>18 KB`).
- **Native `.so` Injection & Rust + `libffi` FFI Bridge (`__XHermes`)**:
  - Load `.so` libraries at `early`, `before_bundle`, or `after_bundle` stages via SAF, Remote Server, or VS Code; `JNI_OnLoad` executes directly inside the target process with zero HTTP overhead.
  - Call plain `extern "C"` functions from Hermes JS via a Rust + `libffi` core and multi-ABI vendored JSI `HostFunction` bridge (`ffiMode: "jsi"`), with automatic loopback fallback for older or unknown React Native ABIs:
    ```js
    // Synchronous JSI call (in-process, zero HTTP overhead)
    if (globalThis.__XHermes.jsiReady) {
      const sumSync = globalThis.__XHermes.bindSync("libsum.so", "sum", "i32", ["i32", "i32"]);
      const result = sumSync(3, 5); // 8
    }
    // Universal async API (uses JSI when available, loopback fallback otherwise)
    const sum = globalThis.__XHermes.bind("libsum.so", "sum", "i32", ["i32", "i32"]);
    const asyncResult = await sum(3, 5); // 8
    ```
  - Includes pointer & memory helpers (`alloc`, `free`, `convertPtr`), runtime introspection (`getSymbols`, `getPtr`, `getBaseAddress`, `isLoaded`, `isJNI`, `isFrida`), native → JS events (`xhermes_emit_event` / `onEvent`), an on-device ELF symbol inspector, and a **Live Hermes REPL (`repl.eval`)**.
  - Full API reference: **[Wiki — FFI & Native](https://github.com/GokturkA1/XHermes/wiki/FFI-and-Native)** ([docs/FFI_AND_NATIVE.md](docs/FFI_AND_NATIVE.md)).
- **Frida Gadget Injection**: One-tap activation per target app with official GitHub auto-download (ABI-matched) or Custom `.so` mode, supporting **Listen (Resume)**, **Wait-on-Load**, and **Script** configurations.
- **Remote Sync & QR Pairing (XHMP v1)**: Bidirectional WebSocket sync for scripts, configs, `.so` libraries, and bundles with [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server) and [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode), plus one-tap `xhermes://pair` QR pairing.
- **Bundle Modules (`.xhermes` / `.zip`)**: Package `manifest.json`, Pre/Post scripts, configurable `options`, and isolated `.so` libraries into a single archive. Spec: **[Wiki — Bundle Manifest](https://github.com/GokturkA1/XHermes/wiki/Bundle-Manifest)** ([docs/BUNDLE_MANIFEST.md](docs/BUNDLE_MANIFEST.md)).
- **LibXposed API 102 & Shizuku / Sui**: Self-scope activation detection and `detach()` for non-target processes; optional **Shizuku / Sui** UserService enables one-tap target restart (`apps.restart`), live logcat streaming (`logs.entry`), and a background Foreground Daemon (`XHermesDaemonService`).
- **Onboarding, MD3 UI & Hybrid Backup**: First-launch permission onboarding, Dark/Light themes, Floating Navbar / Sidebar layouts, hybrid `.zip` / `.json` backup & restore (includes custom `.so` and `.xhermes` bundles), and optional GitHub Releases update checks.
- **Bundle Blocking, Isolated WebView & Hollow Process**: Cancel original JS bundles, mount an isolated full-screen `WebView`, or bypass `Application.onCreate` / `ContentProvider` initialization. Also badges React Native apps automatically and logs under `TAG = "XHermes"`.

---

## ⚠️ Known Caveats

1. **Hollow Process Side Effects**: Bypassing `Application.onCreate` / `ContentProvider` leaves native/Java SDKs uninitialized, which may cause injected JS calling those NativeModules to see `undefined` or crash the target process.
2. **React Native Forks & JSI Coverage**: Heavily obfuscated or customized RN forks may rename internal hook targets. Synchronous JSI (`bindSync`) supports RN `0.75–0.77` and `0.79–0.89` via vendored ABI adapters; older/unmatched versions automatically fall back to the local loopback bridge (`bind()`, `callSymbol()`, and `onEvent()` continue working normally).

---

## 📱 Supported Apps & Requirements

- **Targets & ABIs**: Any React Native (**Hermes**, **Static Hermes**, **JSC**) app across `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86`.
- **Android**: Android 7.0 (API 24) or higher.
- **Xposed Framework**: **[Vector](https://github.com/JingMatrix/Vector) / LSPosed** (rooted, LibXposed API 101/102) or **[NPatch](https://github.com/7723mod/NPatch)** (rootless APK patching).
- **Shizuku / Sui (Optional)**: Only needed for target app restart and live logcat streaming.
- **Important**: **Never** add the `android` system package to module scope.

---

## 🛠️ Installation & Usage

1. Download and install the latest `XHermes-v*-release.apk` from [Releases](https://github.com/GokturkA1/XHermes/releases) (or via [Xposed Modules Repo](https://github.com/Xposed-Modules-Repo/net.gokturka.xhermes)).
2. Enable XHermes in **[Vector](https://github.com/JingMatrix/Vector)** / LSPosed and scope your target app (or patch the target APK with **[NPatch](https://github.com/7723mod/NPatch)** for rootless use).
3. Configure scripts, `.so` libraries, Frida Gadget, `.xhermes` bundles, or Remote Server pairing inside XHermes.
4. Force-stop and relaunch the target app.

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

GitHub Actions ([android-build.yml](.github/workflows/android-build.yml)) runs unit tests, builds universal + per-ABI Release APKs, verifies native exports, runs APK smoke checks, and produces a **Reproducible F-Droid APK** (`XHermes-v*-fdroid-release.apk`) on `v*` tags (matching [distribution/fdroid/net.gokturka.xhermes.yml](distribution/fdroid/net.gokturka.xhermes.yml)).

### Local Build Requirements
- Node.js `v22+`, JDK `17+` (JDK `21` for F-Droid reproducible builds)
- Rust (`aarch64-linux-android`, `armv7-linux-androideabi`, `i686-linux-android`, `x86_64-linux-android`) + `autoconf` / `automake` / `libtool`
- Android SDK `36`, Build Tools `36.0.0`, CMake `3.22.1`, NDK `27.1.12297006`

### Commands
```bash
npm install
./android/xhermes-ffi/build-rust.sh

cd android
./gradlew assembleDebug assembleRelease

# F-Droid compliant build (omits GitHub Frida auto-download & update checker)
./gradlew assembleRelease -PIS_FDROID=true
```
*For fixed keystore signing in CI, set `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as GitHub Secrets.*

---

## 📄 License

- **Main App & Xposed Module:** [GPL-3.0-only](LICENSE)
- **Native Rust FFI Core (`android/xhermes-ffi/rust/`):** [Apache-2.0](android/xhermes-ffi/rust/LICENSE)
- **Vendored React Native JSI Headers (`android/xhermes-ffi/third_party/jsi/`):** [MIT](android/xhermes-ffi/third_party/jsi/LICENSE) (Meta Platforms, Inc.)
