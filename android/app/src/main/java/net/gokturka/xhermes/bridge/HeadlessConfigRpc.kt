package net.gokturka.xhermes.bridge

import android.content.Context
import net.gokturka.xhermes.SettingsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Headless XHMP v1 RPC handlers for scripts (`scripts.*`), target app configs (`configs.*`),
 * and backup/restore (`backup.*`).
 */
internal object HeadlessConfigRpc {
    private val stateLock get() = SettingsProvider.CONFIGS_LOCK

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

    fun handleScriptsDelete(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        if (id.isEmpty() || id.startsWith("default-")) {
            return JSONObject().put("ok", false)
        }
        val st = HeadlessStateStore.loadState(context)
        st.scripts = HeadlessStateStore.removeById(st.scripts, id)
        for (i in 0 until st.configs.length()) {
            val cfg = st.configs.optJSONObject(i) ?: continue
            if (cfg.optString("preScriptId", "") == id) cfg.put("preScriptId", JSONObject.NULL)
            if (cfg.optString("postScriptId", "") == id) cfg.put("postScriptId", JSONObject.NULL)
        }
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true)
    }

    fun handleConfigsUpsert(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val config = params.optJSONObject("config") ?: throw IllegalArgumentException("Missing config object")
        val id = config.optString("id", "").trim()
        val targetPkg = config.optString("targetPackage", "").trim()
        if (id.isEmpty()) throw IllegalArgumentException("Missing config.id")
        if (id == "__metadata__" || targetPkg == "__xhermes_metadata__") {
            throw IllegalArgumentException("Reserved config identifier")
        }
        val st = HeadlessStateStore.loadState(context)
        val (nextArr, merged) = HeadlessStateStore.upsertById(st.configs, config)
        st.configs = nextArr
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("config", merged)
    }

    fun handleConfigsToggle(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val id = params.optString("id", "").trim()
        val field = params.optString("field", "").trim()
        val value = params.optBoolean("value", false)
        if (id.isEmpty() || field.isEmpty()) {
            throw IllegalArgumentException("Missing id or field for configs.toggle")
        }
        if (!ALLOWED_TOGGLE_FIELDS.contains(field)) {
            throw IllegalArgumentException("Unsupported toggle field: $field")
        }
        val st = HeadlessStateStore.loadState(context)
        val matched = HeadlessStateStore.findById(st.configs, id)
            ?: return JSONObject().put("ok", false).put("config", JSONObject.NULL)
        matched.put(field, value)
        if (field == "injectWebView" && value) {
            matched.put("blockOriginalBundle", true)
        } else if (field == "blockOriginalBundle" && !value) {
            matched.put("injectWebView", false)
        }
        HeadlessStateStore.persistState(context, st)
        JSONObject().put("ok", true).put("config", matched)
    }

    fun handleBackupExport(context: Context): JSONObject = synchronized(stateLock) {
        val st = HeadlessStateStore.loadState(context)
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
            put("appVersion", HeadlessStateStore.getAppVersionName(context))
            put("exportedAt", iso)
            put("configs", st.configs)
            put("scripts", customScripts)
            put("librariesMeta", st.libraries)
        }
        JSONObject().put("ok", true).put("backup", backup)
    }

    fun handleBackupImport(context: Context, params: JSONObject): JSONObject = synchronized(stateLock) {
        val payload = params.optJSONObject("backup") ?: params
        val incomingConfigs = payload.optJSONArray("configs") ?: JSONArray()
        val incomingScripts = payload.optJSONArray("scripts") ?: JSONArray()
        val st = HeadlessStateStore.loadState(context)

        var importedScripts = 0
        for (i in 0 until incomingScripts.length()) {
            val sc = incomingScripts.optJSONObject(i) ?: continue
            val id = sc.optString("id", "").trim()
            if (id.isEmpty() || id.startsWith("default-")) continue
            val (nextScripts, _) = HeadlessStateStore.upsertById(st.scripts, sc)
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
                if (HeadlessStateStore.findById(st.configs, safeId) != null) {
                    cfg.put("id", "cfg-imp-${System.currentTimeMillis()}-$i")
                }
                st.configs.put(cfg)
            }
            importedConfigs++
        }
        HeadlessStateStore.persistState(context, st)
        JSONObject().apply {
            put("ok", true)
            put("configsCount", importedConfigs)
            put("scriptsCount", importedScripts)
        }
    }
}
