<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="TODO.tr.md">Türkçe</a>
</p>

# XHermes — Roadmap & TODO

This document tracks completed milestones, upcoming features, and experimental research items across the XHermes ecosystem (`XHermes`, `XHermes-Remote-Server`, `XHermes-VSCode`).

---

## 🚀 Planned Enhancements & TODO

### ~~1. 🪵 Live Log Streaming (In-App + Web Studio + VS Code + MCP)~~ *(Completed — v1.4.0)*
- ~~Stream `console.log`/`warn`/`error` and `XHermes` (`XLog`) output from the target app via live logcat.~~
- ~~Emit `XHMP v1` `logs.entry` events simultaneously to the Android UI, Web Studio, VS Code `XHermes Device Logs` channel, and MCP clients (`xhermes_get_logs`).~~
- ~~Filterable log categories (XHermes, JS, FFI, Error/Warn) and log export.~~

### ~~2. 🔄 Remote Target App Restart (`apps.restart`)~~ *(Completed — v1.4.0)*
- ~~One-click force-stop and relaunch from VS Code, Web Studio (`Save & ↻`), MCP (`xhermes_restart_app`), and Android UI.~~
- ~~Powered by Shizuku / Sui UserService `am force-stop` + package launch.~~

### ~~3. 💬 Live Hermes REPL (Interactive JS Console)~~ *(Completed — v1.9.0)*
- ~~Live JS evaluation bridge inside the running target process.~~
- ~~Evaluate expressions and inspect objects directly inside the Hermes VM from Web Studio, VS Code, and MCP (`xhermes_eval`).~~

### ~~4. ⚡ Native FFI & Bundle (`.xhermes`) Enhancements~~ *(Completed — v2.0.0)*
- ~~**Synchronous FFI (JSI `HostFunction`)**: Direct in-process synchronous native calls (`bindSync`, `callSymbolSync`, `hasSymbolSync` + automatic loopback fallback) without HTTP overhead.~~ *(Completed — v2.0.0)*
- ~~**Native → JS Event / Callback Queue**: Standard `globalThis.__XHermes.onEvent(topic, fn)` + `xhermes_emit_event` ring buffer for async native SDK callbacks.~~ *(Completed — v1.9.0)*
- ~~**Bundle `.so` Directory Isolation (`SONAME` / `DT_NEEDED`)**: Extract bundle `.so` libraries into `xhermes_libs/bundles/<bundleId>/libxxx.so` preserving original filenames and `DT_NEEDED` dependencies.~~ *(Completed — v1.6.0)*
- ~~**Bundle Options UI (`manifest.json` `options` schema)**: Auto-generated settings UI across Android, Web Studio, and VS Code, accessible via `globalThis.__XHermes.getBundleOptions(id)`.~~ *(Completed — v1.6.0)*
- ~~**`.xhermes` Packager CLI & VS Code Command**: `xhermes-server pack <folder>` CLI subcommand and VS Code `XHermes: Pack & Install Bundle from Folder`.~~ *(Completed — v1.6.0 / v1.7.0 / v1.5.0)*

### ~~5. 🌐 Full WebView Architecture Optimization~~ *(Completed — v1.9.0)*
- ~~Smart `ReactActivityDelegate` / `ReactDelegate` isolation layer for RN and native apps.~~
- ~~Safe lifecycle forwarding (`onPause`, `onResume`, `onDestroy`, `onBackPressed`) to the WebView context without crashes.~~
- ~~Hardware back button (`onBackPressed`) integrated with WebView navigation history (`canGoBack()`).~~

### 6. 📦 Advanced Script Management & Bundling
- **Local JS Bundling/Minification & Optional Target-Matched Hermes Bytecode (`.hbc`)**:
  - Default to bundling/minifying plain `.js` / multi-file scripts into `pre.android.bundle` / `post.android.bundle` before injection (engine-version agnostic).
  - *Note on `hermesc` / `.hbc`*: Hermes bytecode (`.hbc`) format versions are tightly coupled to the target app's embedded Hermes engine version, so a single fixed `hermesc` binary cannot safely target arbitrary apps. Support `.hbc` precompilation only as an optional target-version-matched compiler workflow (probing or selecting the target app's Hermes bytecode version).
- **Live Metro / Expo Dev-Server Integration**:
  - Pull live JS bundles from a local dev server (`http://127.0.0.1:8081` / Expo dev-server) with HMR / Live Reload support.
- ~~**Settings, Scripts & Modules Backup / Restore**: Export and restore all target app configurations, scripts, and metadata as a single JSON file.~~ *(Completed — v1.4.0)*

### ~~7. 💉 Frida Gadget Ready Mode~~ *(Completed — v1.7.0 / v1.8.0)*
- ~~Automatic ABI detection (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) and staging/loading via `System.load`.~~
- ~~One-tap **Frida Gadget** toggle per target app, official `frida/frida` GitHub Releases `.so.xz` auto-downloader / version manager + **Custom Frida (`.so`)** mode.~~
- ~~`libfrida-gadget.config.so` generator and manager (Listen / Script / Wait-on-Load modes).~~

### ~~8. 🔗 Distribution, Security & Pairing Enhancements~~ *(Completed — v1.7.0 / v1.8.0)*
- ~~**One-Tap QR Code Pairing**: Offline QR code generation in Web Studio (`xhermes://pair`) and in-app ZXing QR scanner in Android.~~
- ~~**Fixed Release Keystore Signing**: Sign GitHub Actions Release APKs using a fixed keystore via GitHub Secrets for seamless in-place updates.~~
- ~~**In-App Update Checker**: Silent startup check via GitHub Releases API + dismissible banner and manual check.~~

### ~~9. 🧩 LibXposed API 102 Upgrade~~ *(Completed — v2.1.0)*
- ~~Upgraded `io.github.libxposed:api` (`102.0.0`), `META-INF/xposed/module.prop` (`minApiVersion=101`, `targetApiVersion=102`, `autoHotReload=false`), official R8/ProGuard rules, and `ModuleEntry.kt` (`detach()`).~~ *(Completed — v2.1.0)*

### ~~10. 🦀 Rewrite FFI Core (`libxhermes_ffi.so`) in Rust~~ *(Completed — v2.2.0 / v2.2.1)*
- ~~Rewrote `libxhermes_ffi.so` core in memory-safe **Rust** (`xhermes_ffi_core` + `libffi` + `serde_json` + `jni`) with thin C++20 JSI shim, linker `--version-script` symbol isolation, mixed-type 32-arg `libffi` calling convention, namespace-independent `PT_DYNAMIC` JSI ABI probing, and GitHub Actions Rust test + 4-ABI cross-compilation CI.~~ *(Completed — v2.2.0–v2.2.3)*

### ~~11. 🌍 Internationalization (i18n) & Weblate Integration~~ *(Completed — v2.3.0)*
- ~~Extracted UI strings into Weblate-compatible flat JSON locale files (`src/i18n/locales/en.json`, `tr.json`) + Android `values/strings.xml` & `values-tr/strings.xml`, added `I18nProvider` (`useI18n`) with persisted System / English / Türkçe selector in Settings, and modularized `App.tsx`.~~ *(Completed — v2.3.0)*

### ~~12. 🧹 Cross-Repo Refactoring & Architecture Cleanup (All 3 Repos)~~ *(Completed)*
- ~~**`XHermes` (Android / React Native / Kotlin / Rust):** Removed dead files/code, fixed Rust/JNI/C++ JSI UB & Kotlin security/concurrency issues (`SettingsProvider` secret isolation, `apps.forceStop`, `frida.*`), added `docs/XHMP_PROTOCOL.md`, Jest & Cargo tests.~~
- ~~**`XHermes-Remote-Server` (Node.js / TypeScript / Web Studio):** Refactored backend into Hexagonal (Ports & Adapters) architecture with canonical `xhermes-remote-server/protocol` exports, rebuilt Web Studio in React + TypeScript + Vite, added Zod MCP validation (27 tools), fixed security/leak bugs, and expanded test suites.~~
- ~~**`XHermes-VSCode` (VS Code Extension):** Modularized commands, `DeviceSessionStore` sequence guard, CSP/nonce-hardened WebViews, full XHMP v1 parity (`status.read`, `logs.recent`, `apps.forceStop`, `frida.*`, per-app `.so` & WebView config), and unit tests.~~

### ~~13. 🧰 `__XHermes` FFI Helper Utilities & Pointer Toolkit~~ *(Completed)*
- ~~**Library & Runtime Introspection Helpers:**~~
  - ~~`getSymbols(lib)` — return exported ELF symbols (functions/objects) of a loaded `.so` library directly from JS.~~
  - ~~`getPtr(lib, symbol)` / `getBaseAddress(lib)` — resolve the native memory address of a symbol (`dlsym`) or loaded library base address.~~
  - ~~`isLoaded(lib)` — check whether a specific native `.so` library is currently loaded in the target process.~~
  - ~~`isJNI(lib)` — detect whether a library exports `JNI_OnLoad` or `Java_*` JNI entry points.~~
  - ~~`isFrida()` — check whether Frida Gadget / Frida runtime is active in the current process.~~
- ~~**Pointer & Memory Marshalling Helpers:**~~
  - ~~`convertPtr(value, type?)` — convert JS values (strings, `TypedArray`/`ArrayBuffer`, arrays, or structured objects) into a managed native memory buffer and return its pointer.~~
  - ~~`wrapPtr(addr)` / `unwrapPtr(ptr)` — wrap raw addresses into a safe pointer handle (`isNull()`, `add(offset)`, `toHex()`, `readUtf8()`, `readBytes(len)`, `writeBytes(buf)`) and unwrap back to a raw address.~~
  - ~~`alloc(size)` / `free(ptr)` / `isNullPtr(ptr)` — allocate and release native scratch buffers safely across JSI & loopback FFI calls.~~

### 14. 📱 F-Droid / IzzyOnDroid & LSPosed / Vector Repository Distribution
- Prepare `fastlane/metadata/android/` (descriptions, screenshots, changelogs).
- Ensure Reproducible Builds compliance and submit metadata (`net.gokturka.xhermes.yml`) for **IzzyOnDroid** and official **F-Droid**.
- Submit and maintain XHermes in the **LSPosed / Vector Xposed Module Repository** (`Xposed-Modules-Repo`).

---

## ✅ Completed Core Milestones

### ~~📝 In-App Code Editor~~ *(Completed)*
- ~~Syntax-highlighted JS editor (`CodeEditor`), line numbers, quick-insert bar, Undo/Redo, fullscreen mode, >18 KB Fast Mode, and direct Pre/Post editing.~~

### ~~⚙️ UI & Settings Overhaul~~ *(Completed)*
- ~~MD3 (Material You Dark & Light) UI redesign, Top App Bar, geometric `NavIcon`, floating capsule navbar & sidebar toggle.~~
- ~~Per-app configuration profiles, Vector Self-Scope primary activation detection + fallback, Shizuku / Sui indicator, and live WebSocket status badge.~~

---

## ⚡ EXPERIMENTAL / EXTREME RESEARCH

### 15. 🛠️ External `libhermestooling.so` Injection / Production Metro Debugger Unlock
- **Metro Debugger Unlocking**:
  - Experiment with unlocking disabled C++ Hermes Debugger / Inspector capabilities in release-built (production) React Native apps by injecting `libhermestooling.so` or a custom-built Hermes runtime for Chrome DevTools / Flipper / Metro attachment.
