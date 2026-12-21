package net.gokturka.xhermes.bridge

import android.content.Context
import android.os.Build
import net.gokturka.xhermes.util.XposedRemoteStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Shared persisted-state loader, serializer (`configs_json`), and JSON array CRUD helpers
 * for headless XHMP v1 RPC handlers.
 *
 * Keeps 100% schema parity with `buildNativeConfigsPayload()` in `src/utils/settingsSerializer.ts`.
 */
object HeadlessStateStore {
    data class PersistedState(
        var scripts: JSONArray,
        var configs: JSONArray,
        var remote: JSONObject,
        var libraries: JSONArray,
        var bundles: JSONArray,
        var uiPrefs: JSONObject,
    )

    fun loadState(context: Context): PersistedState {
        val prefs = context.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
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

        return PersistedState(
            scripts = scripts,
            configs = configs,
            remote = extra.optJSONObject("remote") ?: JSONObject(),
            libraries = extra.optJSONArray("libraries") ?: JSONArray(),
            bundles = extra.optJSONArray("bundles") ?: JSONArray(),
            uiPrefs = extra.optJSONObject("uiPrefs") ?: JSONObject(),
        )
    }

    fun persistState(context: Context, st: PersistedState) {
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
            resolved.put(resolvePackageEntry(st, pkgLower))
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

        val prefs = context.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
        val serialized = resolved.toString()
        prefs.edit().putString("configs_json", serialized).commit()
        XposedRemoteStore.syncConfigsAsync(context, serialized)
    }

    private fun resolvePackageEntry(st: PersistedState, pkgLower: String): JSONObject {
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

        val resolvedFridaGadget = resolveFridaGadgetConfig(st, manual, manualEnabled)
        val fridaEnabled = resolvedFridaGadget is JSONObject

        return JSONObject().apply {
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
        }
    }

    private fun resolveFridaGadgetConfig(st: PersistedState, manual: JSONObject?, manualEnabled: Boolean): Any {
        val fg = manual?.optJSONObject("fridaGadget") ?: return JSONObject.NULL
        if (!manualEnabled || !fg.optBoolean("enabled", false)) return JSONObject.NULL

        val fgLibId = fg.optString("libraryId", "").trim()
        var fgLib = if (fgLibId.isNotEmpty()) {
            findById(st.libraries, fgLibId)?.takeIf { it.optBoolean("enabled", true) }
        } else {
            null
        }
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
        if (fgLib == null) return JSONObject.NULL

        val port = fg.optInt("port", 27042).let { if (it in 1..65535) it else 27042 }
        val addr = fg.optString("address", "").trim()
            .ifEmpty { fg.optString("host", "").trim() }
            .ifEmpty { "127.0.0.1" }
        return JSONObject().apply {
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

    private fun sanitizeCommentHeader(raw: String): String =
        raw.replace("*/", "* /").replace("\r", "").replace("\n", " ")

    fun findById(arr: JSONArray, id: String): JSONObject? {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id", "") == id) return obj
        }
        return null
    }

    fun upsertById(arr: JSONArray, item: JSONObject): Pair<JSONArray, JSONObject> {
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

    fun removeById(arr: JSONArray, id: String): JSONArray {
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id", "") != id) out.put(obj)
        }
        return out
    }

    fun getPrimaryAbi(): String = Build.SUPPORTED_ABIS?.firstOrNull() ?: "arm64-v8a"

    fun getAppVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                ?: net.gokturka.xhermes.BuildConfig.VERSION_NAME
        } catch (_: Throwable) {
            net.gokturka.xhermes.BuildConfig.VERSION_NAME
        }
    }
}
