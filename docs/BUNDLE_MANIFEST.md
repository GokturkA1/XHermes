<p align="center">
  🌐 <b>Language / Dil:</b> <b>English</b> | <a href="BUNDLE_MANIFEST.tr.md">Türkçe</a>
</p>

# XHermes Bundle Package & Manifest Specification (v1)

**XHermes Bundle Packages** (`.xhermes` or `.zip`) package all settings, Pre/Post JavaScript scripts, user-configurable options, and optional native `.so` libraries required for a target Android React Native application into a single portable archive.

The package layout is inspired by browser extensions while operating **without conflicting** with XHermes's manual **Apps / Scripts / Dynamic Libraries** configurations.

---

## 1. Archive Structure

An XHermes bundle is a standard **ZIP** archive (`.zip` or `.xhermes`). `manifest.json` must reside at the root of the archive:

```text
my-awesome-module.xhermes
├── manifest.json
├── scripts/
│   ├── pre.js
│   └── post.js
└── libs/
    └── libsum.so
```

---

## 2. `manifest.json` Schema (`manifest_version: 1`)

### Full Example `manifest.json`

```json
{
  "manifest_version": 1,
  "id": "com.example.sum-module",
  "name": "Sum FFI & Logger Module",
  "version": "1.0.0",
  "author": "GokturkA",
  "description": "Injects libsum.so and a sample Hermes FFI script into the target app.",
  "targetPackage": "com.example.targetapp",
  "settings": {
    "blockOriginalBundle": false,
    "injectWebView": false,
    "enableWebViewDebugging": false,
    "webViewUrl": "",
    "hollowProcess": false
  },
  "scripts": {
    "pre": "scripts/pre.js",
    "post": "scripts/post.js"
  },
  "libraries": [
    {
      "name": "libsum.so",
      "file": "libs/libsum.so",
      "abi": "arm64-v8a",
      "loadStage": "before_bundle",
      "hermesExportHint": ""
    }
  ]
}
```

### Field Reference

| Field | Type | Required | Description |
| :--- | :--- | :---: | :--- |
| `manifest_version` | `number` | Yes | Schema version. Currently only `1` is supported. |
| `id` | `string` | Yes | Unique module ID (`^[a-z0-9][a-z0-9._-]{1,63}$`). Re-installing the same `id` updates the existing module. |
| `name` | `string` | Yes | Display name in Android UI, Web Studio, and VS Code. |
| `version` | `string` | Yes | Module version string (e.g. `"1.0.0"`). |
| `author` | `string` | No | Author name. |
| `description` | `string` | No | Short description of the module. |
| `targetPackage` | `string` | Yes | Target Android package name (e.g. `"com.example.app"`). The `android` system package is rejected for safety. |
| `settings` | `object` | No | Target app runtime flags to enable. |
| `settings.blockOriginalBundle` | `boolean` | No | Blocks loading of the original JS bundle. |
| `settings.injectWebView` | `boolean` | No | Injects a full-screen WebView into the Activity (typically paired with `blockOriginalBundle: true`). |
| `settings.enableWebViewDebugging` | `boolean` | No | Enables Chrome DevTools debugging for the injected WebView. |
| `settings.webViewUrl` | `string` | No | URL loaded by the injected WebView. |
| `settings.hollowProcess` | `boolean` | No | Enables aggressive Hollow Process mode. |
| `scripts` | `object` | No | Relative paths to JS files inside the archive (`pre`, `post`). |
| `scripts.pre` | `string` | No | JS script executed before the original bundle. |
| `scripts.post` | `string` | No | JS script executed after the original bundle. |
| `libraries` | `array` | No | List of native `.so` libraries to inject. |
| `libraries[].file` | `string` | Yes* | Relative path to the `.so` inside the archive (e.g. `"libs/libsum.so"`). |
| `libraries[].name` | `string` | No | Display name (defaults to filename if omitted). |
| `libraries[].abi` | `string` | No | `"any"` (default), `"arm64-v8a"`, `"armeabi-v7a"`, `"x86_64"`, or `"x86"`. |
| `libraries[].loadStage` | `string` | No | `"early"`, `"before_bundle"` (default), or `"after_bundle"`. |
| `libraries[].hermesExportHint` | `string` | No | Optional global/TurboModule export name registered by `JNI_OnLoad` / JSI. |

---

## 3. Validation & Security Rules

When installing a bundle, XHermes enforces the following checks and aborts with a descriptive error if any check fails:

1. **Valid ZIP Archive:** File must have a valid ZIP header (`PK\x03\x04`).
2. **Zip-Slip Protection:** Archive entries containing `..` or absolute paths (`/`) are rejected.
3. **Manifest Required:** A valid JSON `manifest.json` must exist at the archive root.
4. **Version & Identity:** `manifest_version` must be `1`, `id` must match the identifier regex, and `targetPackage` must be a valid Android package name (never `android`).
5. **File Integrity:** Every path declared in `scripts.pre`, `scripts.post`, and `libraries[].file` must exist in the archive.
6. **ELF Validation:** Every `.so` file in `libraries` must have a valid ELF magic header (`0x7F 'E' 'L' 'F'`).
7. **Stage & ABI Validation:** `loadStage` and `abi` must be supported constants.

---

## 4. Non-Conflicting Merge Behavior

Active bundles in the **Modules** tab are merged cleanly with manual configurations:

- Manually configured target app profiles, scripts, and `.so` libraries are **never overwritten**.
- When multiple active bundles and/or manual settings target the same `targetPackage`:
  - **Pre-Scripts:** Active bundle Pre-Scripts and manual Pre-Script execute sequentially.
  - **Post-Scripts:** Manual Post-Script and active bundle Post-Scripts execute sequentially.
  - **Dynamic Libraries:** Manual `.so` files and active bundle `.so` files are loaded together.
  - **Boolean Settings:** Any option enabled by an active bundle or manual config is active.
- Disabling or uninstalling a module cleanly removes only that module's scripts, libraries, and settings.

---

## 5. Building & Installing a Bundle

```bash
# 1. Recommended: Built-in XHermes-Remote-Server CLI packager (validates manifest + ELF headers)
xhermes-server pack ./my-module-folder -o ./my-module.xhermes

# 2. Alternative: Standard zip command
cd my-module-folder
zip -r ../my-module.xhermes manifest.json scripts/ libs/
```

Install the resulting `.xhermes` / `.zip` via:
1. **XHermes Android App:** `Modules` tab → **Install Bundle (.zip / .xhermes)**
2. **XHermes-Remote-Server Web Studio:** `Modules` tab → upload `.zip / .xhermes`
3. **XHermes-VSCode:** Sidebar `Modules (Bundles)` → **Pack & Install Bundle from Folder (`$(file-zip)`)** or **Install Bundle (.zip / .xhermes)**

---

## ⚙️ Module Options (`options` Schema — v1.6.0+)

Bundles can declare user-configurable settings. XHermes Android, Web Studio, and VS Code automatically render a settings UI from this schema and expose saved values in Hermes JS via `globalThis.__XHermes.getBundleOptions(bundleId)`:

```json
"options": [
  {
    "key": "debugMode",
    "label": "Debug Mode",
    "description": "Enable verbose logging",
    "type": "boolean",
    "default": false
  },
  {
    "key": "apiHost",
    "label": "API Host",
    "type": "string",
    "default": "https://api.example.com"
  },
  {
    "key": "retryCount",
    "label": "Retry Count",
    "type": "number",
    "default": 3
  },
  {
    "key": "region",
    "label": "Region",
    "type": "select",
    "choices": ["eu", "us", "asia"],
    "default": "eu"
  }
]
```

Reading options from JS:
```js
const opts = globalThis.__XHermes.getBundleOptions("com.example.my_module");
if (opts.debugMode) console.log("[MyModule] Region:", opts.region);
```

---

## 🧩 `.so` Directory Isolation (`SONAME` / `DT_NEEDED` Compatibility — v1.6.0+)

Native `.so` libraries inside bundles are extracted into an isolated directory `xhermes_libs/bundles/<bundleId>/<originalName>.so` and staged into the target process under the same isolated subdirectory. This preserves original filenames 100% for multi-`.so` dependency chains (`DT_NEEDED`, `SONAME`, `dlopen(..., RTLD_NOLOAD)`).
