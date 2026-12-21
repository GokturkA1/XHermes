package net.gokturka.xhermes.bridge

import android.content.Context
import net.gokturka.xhermes.BundlePackageManager
import net.gokturka.xhermes.ElfSymbolParser
import net.gokturka.xhermes.SettingsProvider
import net.gokturka.xhermes.util.AtomicFileUtil
import net.gokturka.xhermes.util.LibraryStorageUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Headless XHMP v1 RPC handlers for dynamic libraries (`libs.*`), `.xhermes` bundles (`bundles.*`),
 * and Frida Gadget configuration (`frida.*`).
 */
internal object HeadlessLibraryRpc {
    private val stateLock get() = SettingsProvider.CONFIGS_LOCK

    fun handleFridaStatus(context: Context): JSONObject = synchronized(stateLock) {
        val st = HeadlessStateStore.loadState(context)
        val primaryAbi = HeadlessStateStore.getPrimaryAbi()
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

    fun handleFridaConfigure(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val pkg = params.optString("packageName", "").trim()
        val fgCfg = params.optJSONObject("config")
            ?: throw IllegalArgumentException("Missing config object for frida.configure")
        if (pkg.isEmpty() || pkg == "__xhermes_metadata__") {
            throw IllegalArgumentException("Invalid packageName for frida.configure")
        }
        val st = HeadlessStateStore.loadState(context)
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
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("config", target)
    }

    fun handleLibsSymbols(context: Context, params: JSONObject): JSONObject {
        val targetFile = params.optString("fileName", "").trim()
        val resolvedFile = if (targetFile.isNotEmpty()) {
            targetFile
        } else {
            val id = params.optString("id", "").trim()
            synchronized(stateLock) {
                HeadlessStateStore.findById(HeadlessStateStore.loadState(context).libraries, id)
                    ?.optString("fileName", "") ?: ""
            }
        }
        if (resolvedFile.isEmpty()) {
            throw IllegalArgumentException("Missing fileName or id for libs.symbols")
        }
        val file = LibraryStorageUtil.resolveSafeLibFile(context, resolvedFile)
        val parsed = ElfSymbolParser.parseExportedSymbols(file)
        val symbolsObj = JSONObject().apply {
            put("functions", JSONArray(parsed.functions))
            put("objects", JSONArray(parsed.objects))
            put("other", JSONArray(parsed.other))
            put("total", parsed.functions.size + parsed.objects.size + parsed.other.size)
        }
        return JSONObject().put("fileName", resolvedFile).put("symbols", symbolsObj)
    }

    fun handleLibsUpload(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val lib = params.optJSONObject("lib") ?: throw IllegalArgumentException("Missing lib metadata")
        val base64Data = params.optString("base64Data", "")
        if (base64Data.isEmpty()) throw IllegalArgumentException("Missing base64Data")
        val libId = lib.optString("id", "").trim().ifEmpty { "lib_${System.currentTimeMillis()}" }
        val rawName = lib.optString("fileName", "").trim().ifEmpty { "$libId.so" }
        val safeName = LibraryStorageUtil.sanitizeSingleFileName(rawName)

        val bytes = LibraryStorageUtil.decodeBase64Bounded(base64Data, LibraryStorageUtil.MAX_LIB_BYTES, "Library binary")
        if (!LibraryStorageUtil.isElfHeader(bytes)) {
            throw IllegalArgumentException("Uploaded file is not a valid ELF (.so) binary")
        }

        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) libsDir.mkdirs()

        val outFile = File(libsDir, safeName)
        AtomicFileUtil.writeBytes(outFile, bytes, prefix = "upload_lib_")
        val sha256 = LibraryStorageUtil.sha256Hex(bytes)

        val st = HeadlessStateStore.loadState(context)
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
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("lib", mergedResult)
    }

    fun handleLibsDelete(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        val st = HeadlessStateStore.loadState(context)
        val target = HeadlessStateStore.findById(st.libraries, id)
        val fileName = target?.optString("fileName", "")?.trim() ?: ""
        val fileNameLower = fileName.lowercase(Locale.ROOT)
        st.libraries = HeadlessStateStore.removeById(st.libraries, id)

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
                val f = LibraryStorageUtil.resolveSafeLibFile(context, fileName)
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
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true)
    }

    fun handleBundlesInstall(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val base64Data = params.optString("base64Data", "").trim()
        if (base64Data.isEmpty()) {
            throw IllegalArgumentException("Missing base64Data for bundle installation")
        }
        val bytes = LibraryStorageUtil.decodeBase64Bounded(base64Data, LibraryStorageUtil.MAX_BUNDLE_ZIP_BYTES, "Bundle archive")
        val installedRaw = BundlePackageManager.installFromBytes(context, bytes)
        val st = HeadlessStateStore.loadState(context)
        val id = installedRaw.optString("id", "")
        val prevBundle = HeadlessStateStore.findById(st.bundles, id)

        val mergedOptionValues = JSONObject((installedRaw.optJSONObject("optionValues") ?: JSONObject()).toString())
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

        val (nextArr, merged) = HeadlessStateStore.upsertById(st.bundles, installedRaw)
        st.bundles = nextArr
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("bundle", merged)
    }

    fun handleBundlesToggle(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        val enabled = params.optBoolean("enabled", false)
        val st = HeadlessStateStore.loadState(context)
        val matched = HeadlessStateStore.findById(st.bundles, id)
            ?: return JSONObject().put("ok", false).put("bundle", JSONObject.NULL)
        matched.put("enabled", enabled)
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("bundle", matched)
    }

    fun handleBundlesSetOptions(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        val incoming = params.optJSONObject("optionValues") ?: JSONObject()
        val st = HeadlessStateStore.loadState(context)
        val matched = HeadlessStateStore.findById(st.bundles, id)
            ?: return JSONObject().put("ok", false).put("bundle", JSONObject.NULL)
        val currentVals = matched.optJSONObject("optionValues") ?: JSONObject()
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            currentVals.put(k, incoming.get(k))
        }
        matched.put("optionValues", currentVals)
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("bundle", matched)
    }

    fun handleBundlesDelete(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        if (id.isNotEmpty()) {
            try { BundlePackageManager.deleteBundleFiles(context, id) } catch (_: Throwable) {}
        }
        val st = HeadlessStateStore.loadState(context)
        st.bundles = HeadlessStateStore.removeById(st.bundles, id)
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true)
    }
}
