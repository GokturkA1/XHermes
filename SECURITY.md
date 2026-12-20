<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="SECURITY.tr.md">Türkçe</a>
</p>

# Security Policy

## Supported Versions

Only the latest minor release series receives active security patches and bug fixes:

| Version | Supported |
| :--- | :---: |
| Latest release ([Releases](https://github.com/GokturkA1/XHermes/releases/latest)) | ✅ |
| Older releases | ❌ |

---

## Reporting a Vulnerability

If you discover a security vulnerability in **XHermes**, **XHermes-Remote-Server**, or **XHermes-VSCode**, please **do not open a public GitHub Issue**.

Instead, report it privately via **GitHub Security Advisories**:
- https://github.com/GokturkA1/XHermes/security/advisories/new

Please include:
1. Affected component and installed version (e.g., `XHermes`, `libxhermes_ffi.so`, `XHermes-Remote-Server`).
2. Clear reproduction steps or proof-of-concept.
3. Potential impact (e.g., unauthorized IPC access, remote code execution via XHMP v1, Zip-Slip bypass).

We aim to acknowledge reports within **72 hours** and coordinate disclosure once a fix is released.

---

## Security Architecture & Trust Boundaries

XHermes is an instrumentation and reverse-engineering tool for React Native apps on rooted / Xposed / NPatch devices. Please keep the following security boundaries in mind:

1. **Xposed Scope Isolation:**
   - Only apps explicitly added to XHermes's scope in [Vector](https://github.com/JingMatrix/Vector) / LSPosed / [NPatch](https://github.com/7723mod/NPatch) are hooked.
   - The `android` system process is explicitly rejected in both manifest validation and runtime hooks (`detach()` on LibXposed API 102).
2. **Bundle (`.xhermes`) Validation:**
   - Every uploaded `.xhermes`/`.zip` package is checked for valid ZIP headers, **Zip-Slip** path traversal (`..` or leading `/`), valid `manifest_version: 1`, valid `targetPackage`, and valid ELF magic headers (`0x7F 'E' 'L' 'F'`) for `.so` files.
   - Only install `.xhermes` bundles and `.so` libraries from sources you trust; injected scripts and native code execute with the full privileges of the target app.
3. **Native FFI & Memory Safety (`libxhermes_ffi.so`):**
   - Core FFI marshalling, `dlopen` handle caching, JSON parsing, and event ring buffer are written in **Rust** with `catch_unwind` panic boundaries.
   - Uses `libffi` `ffi_call` exclusively (no executable JIT/closure trampolines) and hides all internal symbols via `--version-script`.
   - Loopback fallback (for older RN `< 0.84` ABIs) binds strictly to `127.0.0.1` on an ephemeral port and requires a per-process 128-bit random `X-XHermes-Key` header.
4. **Remote Server (`XHMP v1`) Hardening:**
   - Always configure a strong fixed **Auth Token** (`--token`) and enable **HTTPS / WSS** whenever exposing `XHermes-Remote-Server` beyond `localhost` or over tunnels (e.g., ngrok).
5. **Shizuku / Sui Privileges:**
   - Elevated operations (`apps.restart`, live `logcat`) run strictly through the user-approved Shizuku / Sui AIDL UserService rather than raw `su` calls.

---

## Intended Use

XHermes is developed for **security research, debugging, instrumentation, and educational purposes** on devices and applications you own or have explicit authorization to test.
