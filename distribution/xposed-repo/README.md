# XHermes

**XHermes** is a LibXposed API 101/102 module for **[Vector](https://github.com/JingMatrix/Vector)**, modern **LSPosed**, and **[NPatch](https://github.com/7723mod/NPatch)** (rootless) designed for Android React Native (**Hermes**, **Static Hermes**, and **JSC**) instrumentation and reverse engineering.

## Source & Support
- **Source Code:** https://github.com/GokturkA1/XHermes
- **Documentation & Wiki:** https://github.com/GokturkA1/XHermes/wiki
- **Issues / Support:** https://github.com/GokturkA1/XHermes/issues
- **Ecosystem:** [XHermes-Remote-Server](https://github.com/GokturkA1/XHermes-Remote-Server) (Web Studio / MCP) & [XHermes-VSCode](https://github.com/GokturkA1/XHermes-VSCode)

## Features
- **JavaScript Bundle Interception:** Inject custom pre/post scripts, block or replace the original React Native bundle, and combine multiple `.xhermes` module bundles cleanly.
- **Native `.so` Injection & Rust + `libffi` + JSI FFI:** Load native libraries via `System.load()` (`JNI_OnLoad` supported) and call `extern "C"` functions synchronously from Hermes JS via `globalThis.__XHermes` (`bindSync`, `callSymbolSync`, pointer toolkit) using vendored multi-ABI JSI adapters with automatic loopback HTTP fallback.
- **Frida Gadget Manager:** Built-in official Frida Gadget downloader, custom `.so` mode, and `libfrida-gadget.config.so` generator.
- **Live Hermes REPL & Logs:** Interactive JS evaluation inside target apps and live log streaming across Android UI, Web Studio, VS Code, and MCP (with Shizuku / Sui / Nightzuku AIDL daemon and Android 11+ AppsFilter fallback via LibXposed `RemotePreferences` / `RemoteFile` + authenticated `127.0.0.1` loopback broker).
- **WebView Isolation & Hollow Process:** Replace target UI with an isolated full-screen WebView and manage lifecycle/back navigation safely.
- **Multi-language UI:** English and Turkish localization (Weblate-compatible).

## Requirements
- Android with **Vector / modern LSPosed** (rooted) or **NPatch** (rootless) supporting **LibXposed API 101/102**
- Optional: **Shizuku / Sui / Nightzuku** for privileged background daemon, app restart/force-stop, and live logcat streaming

## License
- XHermes: **GPL-3.0**
- `xhermes_ffi_core` (Rust): **Apache-2.0**
- Vendored React Native JSI headers: **MIT** (Meta Platforms, Inc.)
