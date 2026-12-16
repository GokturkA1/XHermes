package com.xhermes.bridge

import android.content.Context
import android.os.Build
import android.util.Base64
import com.xhermes.BundlePackageManager
import com.xhermes.ElfSymbolParser
import com.xhermes.ModuleStatus
import com.xhermes.SettingsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Native Kotlin implementation of all XHMP v1 RPCs executed headlessly inside
 * [SettingsProvider.call] when the XHermes UI app is closed (AIDL Daemon mode).
 *
 * Reads and writes the exact same `SharedPreferences("com.xhermes_preferences")["configs_json"]`
 * payload format produced by `buildNativeConfigsPayload()` in `src/utils/settingsSerializer.ts`,
 * ensuring 100% zero-conflict compatibility with both Xposed hooks (`ConfigManager`) and the
 * React Native UI when reopened.
 */
object HeadlessRpcHandler {
    private val stateLock get() = SettingsProvider.CONFIGS_LOCK
    private const val MAX_LIB_UPLOAD_BYTES = 128 * 1024 * 1024

    private val ALLOWED_TOGGLE_FIELDS = setOf(
        "enabled",
        "preScriptEnabled",
        "postScriptEnabled",
        "blockOriginalBundle",
        "injectWebView",
        "enableWebViewDebugging",
        "hollowProcess",
        "dynamicLibrariesEnabled",
    )

    private data class PersistedState(
        var scripts: JSONArray,
        var configs: JSONArray,
        var remote: JSONObject,
        var libraries: JSONArray,
        var bundles: JSONArray,
        var uiPrefs: JSONObject,
    )

    fun handle(context: Context, method: String, params: JSONObject): JSONObject {
        return when (method) {
            // --- Scripts ---
            "scripts.list" -> synchronized(stateLock) {
                val st = loadState(context)
                JSONObject().put("scripts", st.scripts)
            }
            "scripts.get" -> synchronized(stateLock) {
                val id = params.optString("id", "")
                val st = loadState(context)
                val found = findById(st.scripts, id)
                    ?: throw IllegalArgumentException("Script not found: $id")
                JSONObject().put("script", found)
            }
            "scripts.upsert" -> synchronized(stateLock) {
                val script = params.optJSONObject("script")
                    ?: throw IllegalArgumentException("Missing script object")
                val id = script.optString("id", "").trim()
                if (id.isEmpty()) throw IllegalArgumentException("Missing script.id")
                val st = loadState(context)
                val (nextArr, merged) = upsertById(st.scripts, script)
                st.scripts = nextArr
                persistState(context, st)
                JSONObject().put("ok", true).put("script", merged)
            }
            "scripts.delete" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                if (id.isEmpty() || id.startsWith("default-")) {
                    return JSONObject().put("ok", false)
                }
                val st = loadState(context)
                st.scripts = removeById(st.scripts, id)
                for (i in 0 until st.configs.length()) {
                    val cfg = st.configs.optJSONObject(i) ?: continue
                    if (cfg.optString("preScriptId", "") == id) cfg.put("preScriptId", JSONObject.NULL)
                    if (cfg.optString("postScriptId", "") == id) cfg.put("postScriptId", JSONObject.NULL)
                }
                persistState(context, st)
                JSONObject().put("ok", true)
            }

            // --- Frida Gadget ---
            "frida.status" -> synchronized(stateLock) {
                val st = loadState(context)
                val primaryAbi = getPrimaryAbi()
                var gadgetLib: JSONObject? = null
                for (i in 0 until st.libraries.length()) {
                    val lib = st.libraries.optJSONObject(i) ?: continue
                    if (!lib.optBoolean("enabled", true)) continue
                    val fn = lib.optString("fileName", "").lowercase(Locale.ROOT)
                    val nm = lib.optString("name", "").lowercase(Locale.ROOT)
                    if (fn.contains("frida") || nm.contains("frida") || nm.contains("gadget")) {
                        gadgetLib = lib
                        break
                    }
                }
                val configured = JSONArray()
                for (i in 0 until st.configs.length()) {
                    val cfg = st.configs.optJSONObject(i) ?: continue
                    val fg = cfg.optJSONObject("fridaGadget") ?: continue
                    val pkg = cfg.optString("targetPackage", cfg.optString("packageName", ""))
                    if (pkg.isNotEmpty()) {
                        val addr = fg.optString("address", "").trim()
                            .ifEmpty { fg.optString("host", "").trim() }
                            .ifEmpty { "127.0.0.1" }
                        configured.put(JSONObject().apply {
                            put("packageName", pkg)
                            put("enabled", fg.optBoolean("enabled", false))
                            put("mode", fg.optString("mode", "listen"))
                            put("host", addr)
                            put("address", addr)
                            put("port", fg.optInt("port", 27042))
                        })
                    }
                }
                JSONObject().apply {
                    put("installed", gadgetLib != null)
                    put("abi", primaryAbi)
                    put("libraryId", gadgetLib?.optString("id") ?: JSONObject.NULL)
                    put("fileName", gadgetLib?.optString("fileName") ?: JSONObject.NULL)
                    put("sizeBytes", gadgetLib?.optLong("sizeBytes", 0L) ?: 0L)
                    put("configuredPackages", configured)
                }
            }
            "frida.configure" -> synchronized(stateLock) {
                val pkg = params.optString("packageName", "").trim()
                val fgCfg = params.optJSONObject("config")
                    ?: throw IllegalArgumentException("Missing config object for frida.configure")
                if (pkg.isEmpty() || pkg == "__xhermes_metadata__") {
                    throw IllegalArgumentException("Invalid packageName for frida.configure")
                }
                val st = loadState(context)
                val pkgLower = pkg.lowercase(Locale.ROOT)
                var target: JSONObject? = null
                for (i in 0 until st.configs.length()) {
                    val c = st.configs.optJSONObject(i) ?: continue
                    val p = c.optString("targetPackage", c.optString("packageName", "")).trim().lowercase(Locale.ROOT)
                    if (p == pkgLower) {
                        target = c
                        break
                    }
                }
                if (target == null) {
                    target = JSONObject().apply {
                        put("id", "cfg-${System.currentTimeMillis()}")
                        put("targetPackage", pkg)
                        put("enabled", true)
                        put("preScriptId", JSONObject.NULL)
                        put("postScriptId", JSONObject.NULL)
                        put("preScriptEnabled", false)
                        put("postScriptEnabled", false)
                        put("blockOriginalBundle", false)
                        put("injectWebView", false)
                        put("enableWebViewDebugging", false)
                        put("webViewUrl", "")
                        put("hollowProcess", false)
                        put("dynamicLibrariesEnabled", false)
                        put("dynamicLibraryIds", JSONArray())
                    }
                    st.configs.put(target)
                }
                // Merge incoming fridaGadget fields into existing config so partial updates never wipe existing settings
                val mergedFg = JSONObject((target.optJSONObject("fridaGadget") ?: JSONObject()).toString())
                val fgKeys = fgCfg.keys()
                while (fgKeys.hasNext()) {
                    val k = fgKeys.next()
                    mergedFg.put(k, fgCfg.get(k))
                }
                val resolvedAddr = fgCfg.optString("address", "").trim()
                    .ifEmpty { fgCfg.optString("host", "").trim() }
                    .ifEmpty { mergedFg.optString("address", "").trim() }
                    .ifEmpty { mergedFg.optString("host", "").trim() }
                    .ifEmpty { "127.0.0.1" }
                mergedFg.put("address", resolvedAddr)
                mergedFg.put("host", resolvedAddr)
                target.put("fridaGadget", mergedFg)
                persistState(context, st)
                JSONObject().put("ok", true).put("config", target)
            }

            // --- Configs ---
            "configs.list" -> synchronized(stateLock) {
                val st = loadState(context)
                JSONObject().put("configs", st.configs)
            }
            "configs.get" -> synchronized(stateLock) {
                val id = params.optString("id", "")
                val st = loadState(context)
                val found = findById(st.configs, id)
                    ?: throw IllegalArgumentException("Config not found: $id")
                JSONObject().put("config", found)
            }
            "configs.upsert" -> synchronized(stateLock) {
                val config = params.optJSONObject("config")
                    ?: throw IllegalArgumentException("Missing config object")
                val id = config.optString("id", "").trim()
                val targetPkg = config.optString("targetPackage", "").trim()
                if (id.isEmpty()) throw IllegalArgumentException("Missing config.id")
                if (id == "__metadata__" || targetPkg == "__xhermes_metadata__") {
                    throw IllegalArgumentException("Reserved config identifier")
                }
                val st = loadState(context)
                val (nextArr, merged) = upsertById(st.configs, config)
                st.configs = nextArr
                persistState(context, st)
                JSONObject().put("ok", true).put("config", merged)
            }
            "configs.delete" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val st = loadState(context)
                st.configs = removeById(st.configs, id)
                persistState(context, st)
                JSONObject().put("ok", true)
            }
            "configs.toggle" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val field = params.optString("field", "").trim()
                val value = params.optBoolean("value", false)
                if (id.isEmpty() || field.isEmpty()) {
                    throw IllegalArgumentException("Missing id or field for configs.toggle")
                }
                if (!ALLOWED_TOGGLE_FIELDS.contains(field)) {
                    throw IllegalArgumentException("Unsupported toggle field: $field")
                }
                val st = loadState(context)
                val matched = findById(st.configs, id)
                if (matched == null) {
                    JSONObject().put("ok", false).put("config", JSONObject.NULL)
                } else {
                    matched.put(field, value)
                    // Keep injectWebView <-> blockOriginalBundle invariants aligned with App.tsx
                    if (field == "injectWebView" && value) {
                        matched.put("blockOriginalBundle", true)
                    } else if (field == "blockOriginalBundle" && !value) {
                        matched.put("injectWebView", false)
                    }
                    persistState(context, st)
                    JSONObject().put("ok", true).put("config", matched)
                }
            }

            // --- Dynamic Libraries (.so) ---
            "libs.list" -> synchronized(stateLock) {
                val st = loadState(context)
                JSONObject()
                    .put("libs", st.libraries)
                    .put("deviceAbi", getPrimaryAbi())
            }
            "libs.symbols" -> {
                val targetFile = params.optString("fileName", "").trim()
                val resolvedFile = if (targetFile.isNotEmpty()) {
                    targetFile
                } else {
                    val id = params.optString("id", "").trim()
                    synchronized(stateLock) {
                        findById(loadState(context).libraries, id)?.optString("fileName", "") ?: ""
                    }
                }
                if (resolvedFile.isEmpty()) {
                    throw IllegalArgumentException("Missing fileName or id for libs.symbols")
                }
                val file = resolveSafeLibFile(context, resolvedFile)
                val parsed = ElfSymbolParser.parseExportedSymbols(file)
                val symbolsObj = JSONObject().apply {
                    put("functions", JSONArray(parsed.functions))
                    put("objects", JSONArray(parsed.objects))
                    put("other", JSONArray(parsed.other))
                    put("total", parsed.functions.size + parsed.objects.size + parsed.other.size)
                }
                JSONObject().put("fileName", resolvedFile).put("symbols", symbolsObj)
            }
            "libs.upload" -> synchronized(stateLock) {
                val lib = params.optJSONObject("lib")
                    ?: throw IllegalArgumentException("Missing lib metadata")
                val base64Data = params.optString("base64Data", "")
                if (base64Data.isEmpty()) throw IllegalArgumentException("Missing base64Data")
                val libId = lib.optString("id", "").trim().ifEmpty { "lib_${System.currentTimeMillis()}" }
                val rawName = lib.optString("fileName", "").trim().ifEmpty { "$libId.so" }
                val safeName = File(rawName).name
                if (safeName.isEmpty() || safeName == "." || safeName == ".." || safeName.contains("..")) {
                    throw IllegalArgumentException("Invalid library filename: $rawName")
                }

                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                if (bytes.size > MAX_LIB_UPLOAD_BYTES) {
                    throw IllegalArgumentException("Library binary exceeds maximum allowed size (128 MB)")
                }
                if (bytes.size < 4 ||
                    bytes[0] != 0x7F.toByte() ||
                    bytes[1] != 'E'.code.toByte() ||
                    bytes[2] != 'L'.code.toByte() ||
                    bytes[3] != 'F'.code.toByte()
                ) {
                    throw IllegalArgumentException("Uploaded file is not a valid ELF (.so) binary")
                }

                val libsDir = File(context.filesDir, "xhermes_libs")
                if (!libsDir.exists()) libsDir.mkdirs()

                val outFile = File(libsDir, safeName)
                val tmpFile = File.createTempFile("upload_lib_", ".tmp", libsDir)
                try {
                    tmpFile.writeBytes(bytes)
                    if (!tmpFile.renameTo(outFile)) {
                        tmpFile.copyTo(outFile, overwrite = true)
                        tmpFile.delete()
                    }
                } catch (t: Throwable) {
                    tmpFile.delete()
                    throw t
                }

                val sha256 = MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }

                val st = loadState(context)
                val safeNameLower = safeName.lowercase(Locale.ROOT)
                var canonicalId = libId
                for (i in 0 until st.libraries.length()) {
                    val existing = st.libraries.optJSONObject(i) ?: continue
                    val exId = existing.optString("id", "").trim()
                    val exFile = existing.optString("fileName", "").trim().lowercase(Locale.ROOT)
                    if (exId == libId || exFile == safeNameLower) {
                        if (exId.isNotEmpty()) canonicalId = exId
                        break
                    }
                }

                val storedLib = JSONObject(lib.toString()).apply {
                    put("id", canonicalId)
                    put("fileName", safeName)
                    put("sourcePath", outFile.absolutePath)
                    put("sizeBytes", bytes.size)
                    put("sha256", sha256)
                }

                // Deduplicate by both id and fileName so double/repeated uploads update in-place
                val nextLibs = JSONArray()
                var inserted = false
                var mergedResult = storedLib
                for (i in 0 until st.libraries.length()) {
                    val existing = st.libraries.optJSONObject(i) ?: continue
                    val exId = existing.optString("id", "").trim()
                    val exFile = existing.optString("fileName", "").trim().lowercase(Locale.ROOT)
                    val isSame = exId == canonicalId || exId == libId || exFile == safeNameLower
                    if (isSame) {
                        if (!inserted) {
                            val merged = JSONObject(existing.toString())
                            val keys = storedLib.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                merged.put(k, storedLib.get(k))
                            }
                            nextLibs.put(merged)
                            mergedResult = merged
                            inserted = true
                        }
                    } else {
                        nextLibs.put(existing)
                    }
                }
                if (!inserted) nextLibs.put(storedLib)

                st.libraries = nextLibs
                persistState(context, st)
                JSONObject().put("ok", true).put("lib", mergedResult)
            }
            "libs.upsert" -> synchronized(stateLock) {
                val lib = params.optJSONObject("lib")
                    ?: throw IllegalArgumentException("Missing lib object")
                val id = lib.optString("id", "").trim()
                if (id.isEmpty()) throw IllegalArgumentException("Missing lib.id")
                val st = loadState(context)
                val (nextArr, merged) = upsertById(st.libraries, lib)
                st.libraries = nextArr
                persistState(context, st)
                JSONObject().put("ok", true).put("lib", merged)
            }
            "libs.delete" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val st = loadState(context)
                val target = findById(st.libraries, id)
                val fileName = target?.optString("fileName", "")?.trim() ?: ""
                val fileNameLower = fileName.lowercase(Locale.ROOT)
                st.libraries = removeById(st.libraries, id)
                // Only remove physical file if no remaining library entry still references it
                var stillReferenced = false
                if (fileNameLower.isNotEmpty()) {
                    for (i in 0 until st.libraries.length()) {
                        val other = st.libraries.optJSONObject(i) ?: continue
                        if (other.optString("fileName", "").trim().lowercase(Locale.ROOT) == fileNameLower) {
                            stillReferenced = true
                            break
                        }
                    }
                }
                if (fileName.isNotEmpty() && !stillReferenced) {
                    try {
                        val f = resolveSafeLibFile(context, fileName)
                        if (f.exists() && f.isFile) f.delete()
                    } catch (_: Throwable) {}
                }
                for (i in 0 until st.configs.length()) {
                    val cfg = st.configs.optJSONObject(i) ?: continue
                    val libIds = cfg.optJSONArray("dynamicLibraryIds")
                    if (libIds != null) {
                        val nextIds = JSONArray()
                        for (j in 0 until libIds.length()) {
                            val lid = libIds.optString(j, "")
                            if (lid != id) nextIds.put(lid)
                        }
                        cfg.put("dynamicLibraryIds", nextIds)
                    }
                    val fg = cfg.optJSONObject("fridaGadget")
                    if (fg != null && fg.optString("libraryId", "") == id) {
                        fg.put("libraryId", JSONObject.NULL)
                    }
                }
                persistState(context, st)
                JSONObject().put("ok", true)
            }

            // --- Bundles (.xhermes / .zip) ---
            "bundles.list" -> synchronized(stateLock) {
                val st = loadState(context)
                JSONObject().put("bundles", st.bundles)
            }
            "bundles.install" -> synchronized(stateLock) {
                val base64Data = params.optString("base64Data", "").trim()
                if (base64Data.isEmpty()) {
                    throw IllegalArgumentException("Missing base64Data for bundle installation")
                }
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val installedRaw = BundlePackageManager.installFromBytes(context, bytes)
                val st = loadState(context)
                val id = installedRaw.optString("id", "")
                val prevBundle = findById(st.bundles, id)

                // Preserve user's previously configured optionValues on upgrade
                val mergedOptionValues = JSONObject(
                    (installedRaw.optJSONObject("optionValues") ?: JSONObject()).toString()
                )
                val prevOpts = prevBundle?.optJSONObject("optionValues")
                val schema = installedRaw.optJSONArray("optionsSchema")
                if (prevOpts != null && schema != null) {
                    for (i in 0 until schema.length()) {
                        val key = schema.optJSONObject(i)?.optString("key", "") ?: ""
                        if (key.isNotEmpty() && prevOpts.has(key)) {
                            mergedOptionValues.put(key, prevOpts.get(key))
                        }
                    }
                }
                installedRaw.put("optionValues", mergedOptionValues)

                val (nextArr, merged) = upsertById(st.bundles, installedRaw)
                st.bundles = nextArr
                persistState(context, st)
                JSONObject().put("ok", true).put("bundle", merged)
            }
            "bundles.toggle" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val enabled = params.optBoolean("enabled", false)
                val st = loadState(context)
                val matched = findById(st.bundles, id)
                if (matched == null) {
                    JSONObject().put("ok", false).put("bundle", JSONObject.NULL)
                } else {
                    matched.put("enabled", enabled)
                    persistState(context, st)
                    JSONObject().put("ok", true).put("bundle", matched)
                }
            }
            "bundles.setOptions" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val incoming = params.optJSONObject("optionValues") ?: JSONObject()
                val st = loadState(context)
                val matched = findById(st.bundles, id)
                if (matched == null) {
                    JSONObject().put("ok", false).put("bundle", JSONObject.NULL)
                } else {
                    val currentVals = matched.optJSONObject("optionValues") ?: JSONObject()
                    val keys = incoming.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        currentVals.put(k, incoming.get(k))
                    }
                    matched.put("optionValues", currentVals)
                    persistState(context, st)
                    JSONObject().put("ok", true).put("bundle", matched)
                }
            }
            "bundles.delete" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                if (id.isNotEmpty()) {
                    try {
                        BundlePackageManager.deleteBundleFiles(context, id)
                    } catch (_: Throwable) {}
                }
                val st = loadState(context)
                st.bundles = removeById(st.bundles, id)
                persistState(context, st)
                JSONObject().put("ok", true)
            }

            // --- Apps ---
            "apps.list" -> {
                val arr = JSONArray(InstalledAppsHelper.listInstalledAppsJson(context))
                JSONObject().put("apps", arr)
            }
            "apps.hooked" -> {
                val pkgs = getHookedPackagesArray(context)
                JSONObject()
                    .put("packages", pkgs)
                    .put("hooked", pkgs)
            }

            // --- Live Hermes REPL ---
            "repl.eval" -> {
                val pkg = params.optString("packageName", "").trim()
                val code = params.optString("code", "")
                val timeoutMs = params.optLong("timeoutMs", 10000L).coerceIn(1000L, 60000L)
                if (pkg.isEmpty()) throw IllegalArgumentException("Missing packageName for repl.eval")
                if (code.trim().isEmpty()) throw IllegalArgumentException("Missing code for repl.eval")
                val startMs = System.currentTimeMillis()
                val res = SettingsProvider.ReplBroker.enqueueAndWait(pkg, code, timeoutMs)
                val durationMs = System.currentTimeMillis() - startMs
                JSONObject().apply {
                    put("ok", res.ok)
                    put("packageName", pkg)
                    put("value", res.value)
                    put("error", res.error ?: JSONObject.NULL)
                    put("durationMs", durationMs)
                }
            }

            // --- Backup ---
            "backup.export" -> synchronized(stateLock) {
                val st = loadState(context)
                val customScripts = JSONArray()
                for (i in 0 until st.scripts.length()) {
                    val sc = st.scripts.optJSONObject(i) ?: continue
                    if (!sc.optString("id", "").startsWith("default-")) {
                        customScripts.put(sc)
                    }
                }
                val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.format(Date())
                val backup = JSONObject().apply {
                    put("schemaVersion", 1)
                    put("appVersion", getAppVersionName(context))
                    put("exportedAt", iso)
                    put("configs", st.configs)
                    put("scripts", customScripts)
                    put("librariesMeta", st.libraries)
                }
                JSONObject().put("ok", true).put("backup", backup)
            }
            "backup.import" -> synchronized(stateLock) {
                val payload = params.optJSONObject("backup") ?: params
                val incomingConfigs = payload.optJSONArray("configs") ?: JSONArray()
                val incomingScripts = payload.optJSONArray("scripts") ?: JSONArray()
                val st = loadState(context)

                var importedScripts = 0
                for (i in 0 until incomingScripts.length()) {
                    val sc = incomingScripts.optJSONObject(i) ?: continue
                    val id = sc.optString("id", "").trim()
                    if (id.isEmpty() || id.startsWith("default-")) continue
                    val (nextScripts, _) = upsertById(st.scripts, sc)
                    st.scripts = nextScripts
                    importedScripts++
                }
                var importedConfigs = 0
                for (i in 0 until incomingConfigs.length()) {
                    val rawCfg = incomingConfigs.optJSONObject(i) ?: continue
                    val targetPkg = rawCfg.optString("targetPackage", "").trim()
                    if (targetPkg.isEmpty() || targetPkg == "__xhermes_metadata__") continue
                    val cfg = JSONObject(rawCfg.toString())
                    val rawId = cfg.optString("id", "").trim()
                    val safeId = if (rawId.isEmpty() || rawId == "__metadata__") {
                        "cfg-imp-${System.currentTimeMillis()}-$i"
                    } else {
                        rawId
                    }
                    cfg.put("id", safeId)

                    val pkgLower = targetPkg.lowercase(Locale.ROOT)
                    var replaced = false
                    for (j in 0 until st.configs.length()) {
                        val existing = st.configs.optJSONObject(j) ?: continue
                        if (existing.optString("targetPackage", "").trim().lowercase(Locale.ROOT) == pkgLower) {
                            st.configs.put(j, cfg)
                            replaced = true
                            break
                        }
                    }
                    if (!replaced) {
                        // Ensure no ID collision with a different package's config
                        if (findById(st.configs, safeId) != null) {
                            cfg.put("id", "cfg-imp-${System.currentTimeMillis()}-$i")
                        }
                        st.configs.put(cfg)
                    }
                    importedConfigs++
                }
                persistState(context, st)
                JSONObject().apply {
                    put("ok", true)
                    put("configsCount", importedConfigs)
                    put("scriptsCount", importedScripts)
                }
            }

            // --- Status ---
            "status.read" -> {
                val active = isModuleActive(context)
                JSONObject().apply {
                    put("moduleActive", active)
                    put("appVersion", getAppVersionName(context))
                    put("activationMethod", if (ModuleStatus.isSelfHooked()) "self-scope" else if (active) "fallback-ipc" else "inactive")
                    put("frameworkInfo", ModuleStatus.getFrameworkInfo().ifBlank { "AIDL Daemon (headless)" })
                    put("daemonStandby", true)
                }
            }

            // --- Internal daemon snapshot refresh ---
            "__snapshot__" -> synchronized(stateLock) {
                val st = loadState(context)
                JSONObject().apply {
                    put("enabled", st.remote.optBoolean("enabled", false))
                    put("serverUrl", st.remote.optString("serverUrl", ""))
                    put("token", st.remote.optString("token", ""))
                    put("deviceId", st.remote.optString("deviceId", "android-daemon"))
                    put("deviceName", st.remote.optString("deviceName", "Android Device"))
                    put("appVersion", getAppVersionName(context))
                    put("deviceAbi", getPrimaryAbi())
                    put("moduleActive", isModuleActive(context))
                    put("scripts", st.scripts)
                    put("configs", st.configs)
                    put("libs", st.libraries)
                    put("bundles", st.bundles)
                    put("hookedPackages", getHookedPackagesArray(context))
                }
            }

            else -> throw UnsupportedOperationException("Method not found: $method")
        }
    }

    private fun loadState(context: Context): PersistedState {
        val prefs = context.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
        val raw = prefs.getString("configs_json", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }

        var metaObj: JSONObject? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("targetPackage", "") == "__xhermes_metadata__") {
                metaObj = item
                break
            }
        }

        val scripts = try {
            val s = metaObj?.optString("preScript", "[]") ?: "[]"
            if (s.isBlank()) JSONArray() else JSONArray(s)
        } catch (_: Throwable) { JSONArray() }

        val configs = if (metaObj != null) {
            try {
                val c = metaObj.optString("postScript", "[]")
                if (c.isBlank()) JSONArray() else JSONArray(c)
            } catch (_: Throwable) { JSONArray() }
        } else {
            // Preserve legacy non-metadata configs instead of silently wiping them on first headless write
            val legacy = JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val pkg = item.optString("targetPackage", "").trim()
                if (pkg.isNotEmpty() && pkg != "__xhermes_metadata__") {
                    legacy.put(item)
                }
            }
            legacy
        }

        val extra = try {
            val w = metaObj?.optString("webViewUrl", "{}") ?: "{}"
            if (w.isBlank()) JSONObject() else JSONObject(w)
        } catch (_: Throwable) { JSONObject() }

        val remote = extra.optJSONObject("remote") ?: JSONObject()
        val libraries = extra.optJSONArray("libraries") ?: JSONArray()
        val bundles = extra.optJSONArray("bundles") ?: JSONArray()
        val uiPrefs = extra.optJSONObject("uiPrefs") ?: JSONObject()

        return PersistedState(
            scripts = scripts,
            configs = configs,
            remote = remote,
            libraries = libraries,
            bundles = bundles,
            uiPrefs = uiPrefs,
        )
    }

    private fun sanitizeCommentHeader(raw: String): String =
        raw.replace("*/", "* /").replace("\r", "").replace("\n", " ")

    /**
     * Exact Kotlin counterpart of `buildNativeConfigsPayload()` in `src/utils/settingsSerializer.ts`.
     */
    private fun persistState(context: Context, st: PersistedState) {
        val targetPackages = linkedSetOf<String>()
        for (i in 0 until st.configs.length()) {
            val c = st.configs.optJSONObject(i) ?: continue
            val pkg = c.optString("targetPackage", "").trim().lowercase(Locale.ROOT)
            if (pkg.isNotEmpty() && pkg != "__xhermes_metadata__") targetPackages.add(pkg)
        }
        for (i in 0 until st.bundles.length()) {
            val b = st.bundles.optJSONObject(i) ?: continue
            if (b.optBoolean("enabled", false)) {
                val pkg = b.optString("targetPackage", "").trim().lowercase(Locale.ROOT)
                if (pkg.isNotEmpty() && pkg != "__xhermes_metadata__") targetPackages.add(pkg)
            }
        }

        val resolved = JSONArray()
        for (pkgLower in targetPackages) {
            var manual: JSONObject? = null
            for (i in 0 until st.configs.length()) {
                val c = st.configs.optJSONObject(i) ?: continue
                if (c.optString("targetPackage", "").trim().lowercase(Locale.ROOT) == pkgLower) {
                    manual = c
                    break
                }
            }
            val matchingBundles = mutableListOf<JSONObject>()
            for (i in 0 until st.bundles.length()) {
                val b = st.bundles.optJSONObject(i) ?: continue
                if (b.optBoolean("enabled", false) &&
                    b.optString("targetPackage", "").trim().lowercase(Locale.ROOT) == pkgLower
                ) {
                    matchingBundles.add(b)
                }
            }

            val canonicalPkg = manual?.optString("targetPackage", "")?.ifBlank { null }
                ?: matchingBundles.firstOrNull()?.optString("targetPackage", "")?.ifBlank { null }
                ?: pkgLower
            val manualEnabled = manual?.optBoolean("enabled", false) ?: false
            val enabled = manualEnabled || matchingBundles.isNotEmpty()

            // Merge Pre-Scripts (enabled bundles + manual)
            val preParts = mutableListOf<String>()
            for (b in matchingBundles) {
                val code = b.optString("preScript", "")
                if (code.trim().isNotEmpty()) {
                    val hdr = sanitizeCommentHeader("${b.optString("name", "")} v${b.optString("version", "")}")
                    preParts.add("/* [XHermes Bundle Pre: $hdr] */\n$code")
                }
            }
            if (manual != null && manualEnabled && manual.optBoolean("preScriptEnabled", false)) {
                val preId = manual.optString("preScriptId", "")
                val manualPre = findById(st.scripts, preId)?.optString("code", "") ?: ""
                if (manualPre.trim().isNotEmpty()) preParts.add(manualPre)
            }

            // Merge Post-Scripts (manual + enabled bundles)
            val postParts = mutableListOf<String>()
            if (manual != null && manualEnabled && manual.optBoolean("postScriptEnabled", false)) {
                val postId = manual.optString("postScriptId", "")
                val manualPost = findById(st.scripts, postId)?.optString("code", "") ?: ""
                if (manualPost.trim().isNotEmpty()) postParts.add(manualPost)
            }
            for (b in matchingBundles) {
                val code = b.optString("postScript", "")
                if (code.trim().isNotEmpty()) {
                    val hdr = sanitizeCommentHeader("${b.optString("name", "")} v${b.optString("version", "")}")
                    postParts.add("/* [XHermes Bundle Post: $hdr] */\n$code")
                }
            }

            // Merge Dynamic Libraries (enabled bundles + manual)
            val combinedLibs = JSONArray()
            for (b in matchingBundles) {
                val blibs = b.optJSONArray("libraries") ?: continue
                for (i in 0 until blibs.length()) {
                    val bl = blibs.optJSONObject(i) ?: continue
                    if (bl.optBoolean("enabled", true)) combinedLibs.put(bl)
                }
            }
            if (manual != null && manualEnabled && manual.optBoolean("dynamicLibrariesEnabled", false)) {
                val idSet = mutableSetOf<String>()
                val ids = manual.optJSONArray("dynamicLibraryIds")
                if (ids != null) {
                    for (i in 0 until ids.length()) idSet.add(ids.optString(i, ""))
                }
                for (i in 0 until st.libraries.length()) {
                    val l = st.libraries.optJSONObject(i) ?: continue
                    if (l.optBoolean("enabled", true) && idSet.contains(l.optString("id", ""))) {
                        combinedLibs.put(l)
                    }
                }
            }

            // Merge boolean settings (OR across manual + enabled bundles)
            val blockOriginalBundle = (manualEnabled && (manual?.optBoolean("blockOriginalBundle", false) ?: false)) ||
                matchingBundles.any { it.optJSONObject("settings")?.optBoolean("blockOriginalBundle", false) == true }
            val injectWebView = (manualEnabled && (manual?.optBoolean("injectWebView", false) ?: false)) ||
                matchingBundles.any { it.optJSONObject("settings")?.optBoolean("injectWebView", false) == true }
            val enableWebViewDebugging = (manualEnabled && (manual?.optBoolean("enableWebViewDebugging", false) ?: false)) ||
                matchingBundles.any { it.optJSONObject("settings")?.optBoolean("enableWebViewDebugging", false) == true }
            val hollowProcess = (manualEnabled && (manual?.optBoolean("hollowProcess", false) ?: false)) ||
                matchingBundles.any { it.optJSONObject("settings")?.optBoolean("hollowProcess", false) == true }

            var webViewUrl = if (manualEnabled && (manual?.optBoolean("injectWebView", false) == true)) {
                manual.optString("webViewUrl", "").trim()
            } else {
                ""
            }
            if (webViewUrl.isEmpty()) {
                for (b in matchingBundles) {
                    val url = b.optJSONObject("settings")?.optString("webViewUrl", "")?.trim() ?: ""
                    if (url.isNotEmpty()) {
                        webViewUrl = url
                        break
                    }
                }
            }

            val bundleOptions = JSONObject()
            for (b in matchingBundles) {
                val opts = b.optJSONObject("optionValues")
                if (opts != null && opts.length() > 0) {
                    bundleOptions.put(b.optString("id", ""), opts)
                }
            }

            // Resolve Frida Gadget Ready Mode config
            var resolvedFridaGadget: Any = JSONObject.NULL
            val fg = manual?.optJSONObject("fridaGadget")
            if (manualEnabled && fg != null && fg.optBoolean("enabled", false)) {
                val fgLibId = fg.optString("libraryId", "").trim()
                var fgLib = if (fgLibId.isNotEmpty()) findById(st.libraries, fgLibId)?.takeIf { it.optBoolean("enabled", true) } else null
                if (fgLib == null && fgLibId.isEmpty()) {
                    for (i in 0 until st.libraries.length()) {
                        val l = st.libraries.optJSONObject(i) ?: continue
                        if (!l.optBoolean("enabled", true)) continue
                        val n = l.optString("name", "").lowercase(Locale.ROOT)
                        val fn = l.optString("fileName", "").lowercase(Locale.ROOT)
                        if (n.contains("frida") || fn.contains("frida") || n.contains("gadget")) {
                            fgLib = l
                            break
                        }
                    }
                }
                if (fgLib != null) {
                    val port = fg.optInt("port", 27042).let { if (it in 1..65535) it else 27042 }
                    val addr = fg.optString("address", "").trim()
                        .ifEmpty { fg.optString("host", "").trim() }
                        .ifEmpty { "127.0.0.1" }
                    resolvedFridaGadget = JSONObject().apply {
                        put("enabled", true)
                        put("libraryId", fgLib.optString("id", ""))
                        put("name", fgLib.optString("name", ""))
                        put("fileName", fgLib.optString("fileName", ""))
                        put("abi", fgLib.optString("abi", "any").ifBlank { "any" })
                        put("sourcePath", fgLib.optString("sourcePath", ""))
                        put("mode", fg.optString("mode", "listen").ifBlank { "listen" })
                        put("address", addr)
                        put("port", port)
                        put("scriptCode", fg.optString("scriptCode", ""))
                        put("loadStage", fg.optString("loadStage", "early").ifBlank { "early" })
                    }
                }
            }

            val fridaEnabled = resolvedFridaGadget is JSONObject
            resolved.put(JSONObject().apply {
                put("id", manual?.optString("id", "")?.ifBlank { null } ?: "bundle-pkg-$canonicalPkg")
                put("targetPackage", canonicalPkg)
                put("enabled", enabled)
                put("preScript", preParts.joinToString("\n\n"))
                put("postScript", postParts.joinToString("\n\n"))
                put("preScriptEnabled", preParts.isNotEmpty())
                put("postScriptEnabled", postParts.isNotEmpty())
                put("blockOriginalBundle", blockOriginalBundle)
                put("injectWebView", injectWebView)
                put("enableWebViewDebugging", enableWebViewDebugging)
                put("webViewUrl", webViewUrl)
                put("hollowProcess", hollowProcess)
                put("dynamicLibrariesEnabled", combinedLibs.length() > 0 || fridaEnabled)
                put("dynamicLibraries", combinedLibs)
                put("bundleOptions", bundleOptions)
                put("fridaGadget", resolvedFridaGadget)
            })
        }

        val metadataEntry = JSONObject().apply {
            put("id", "__metadata__")
            put("targetPackage", "__xhermes_metadata__")
            put("enabled", false)
            put("preScript", st.scripts.toString())
            put("postScript", st.configs.toString())
            put("preScriptEnabled", false)
            put("postScriptEnabled", false)
            put("blockOriginalBundle", false)
            put("injectWebView", false)
            put("enableWebViewDebugging", false)
            put("webViewUrl", JSONObject().apply {
                put("remote", st.remote)
                put("libraries", st.libraries)
                put("bundles", st.bundles)
                put("uiPrefs", st.uiPrefs)
            }.toString())
        }
        resolved.put(metadataEntry)

        val prefs = context.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
        prefs.edit().putString("configs_json", resolved.toString()).commit()
    }

    private fun resolveSafeLibFile(context: Context, rawRelPath: String): File {
        val relPath = rawRelPath.replace('\\', '/').trimStart('/')
        val segments = relPath.split("/")
        if (relPath.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IllegalArgumentException("Invalid library path: $rawRelPath")
        }
        val libsRoot = File(context.filesDir, "xhermes_libs").canonicalFile
        val target = File(libsRoot, relPath).canonicalFile
        if (!target.path.startsWith(libsRoot.path + File.separator)) {
            throw SecurityException("Library path escapes sandbox: $rawRelPath")
        }
        return target
    }

    private fun findById(arr: JSONArray, id: String): JSONObject? {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id", "") == id) return obj
        }
        return null
    }

    private fun upsertById(arr: JSONArray, item: JSONObject): Pair<JSONArray, JSONObject> {
        val id = item.optString("id", "")
        val out = JSONArray()
        var mergedResult: JSONObject = item
        var replaced = false
        for (i in 0 until arr.length()) {
            val existing = arr.optJSONObject(i)
            if (existing != null && existing.optString("id", "") == id) {
                if (!replaced) {
                    val merged = JSONObject(existing.toString())
                    val keys = item.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        merged.put(k, item.get(k))
                    }
                    out.put(merged)
                    mergedResult = merged
                    replaced = true
                }
            } else if (existing != null) {
                out.put(existing)
            }
        }
        if (!replaced) out.put(item)
        return Pair(out, mergedResult)
    }

    private fun removeById(arr: JSONArray, id: String): JSONArray {
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id", "") != id) out.put(obj)
        }
        return out
    }

    private fun getPrimaryAbi(): String =
        Build.SUPPORTED_ABIS?.firstOrNull() ?: "arm64-v8a"

    private fun getAppVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                ?: com.xhermes.BuildConfig.VERSION_NAME
        } catch (_: Throwable) {
            com.xhermes.BuildConfig.VERSION_NAME
        }
    }

    private fun getHookedPackagesArray(context: Context): JSONArray {
        val active = synchronized(SettingsProvider.HOOKED_LOCK) {
            val prefs = context.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val set = prefs.getStringSet("hooked_packages", emptySet())?.toSet() ?: emptySet()
            val now = System.currentTimeMillis()
            val ttlMs = 24L * 60L * 60L * 1000L
            set.filter { pkg ->
                val ts = prefs.getLong("ts_$pkg", 0L)
                ts > 0L && (now - ts) < ttlMs
            }.sorted()
        }
        return JSONArray(active)
    }

    private fun isXposedMapsDetected(): Boolean {
        return try {
            val maps = File("/proc/self/maps")
            if (!maps.exists() || !maps.canRead()) return false
            maps.useLines { seq ->
                seq.any { line ->
                    val l = line.lowercase(Locale.ROOT)
                    l.contains("liblspd") || l.contains("lsposed") || l.contains("libxposed") ||
                        l.contains("lspatch") || l.contains("libpine.so") || l.contains("libwhale.so") ||
                        l.contains("libdobby.so")
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isModuleActive(context: Context): Boolean {
        if (ModuleStatus.isSelfHooked()) return true
        val hookedActive = synchronized(SettingsProvider.HOOKED_LOCK) {
            context.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
                .getBoolean("module_active", false)
        }
        if (hookedActive) return true
        val lspPrefs = context.getSharedPreferences("com.xhermes_module_status", Context.MODE_PRIVATE)
        if (lspPrefs.getBoolean("module_active", false)) return true
        return isXposedMapsDetected()
    }
}
