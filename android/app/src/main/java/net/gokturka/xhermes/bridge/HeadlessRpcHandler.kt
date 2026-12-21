package net.gokturka.xhermes.bridge

import android.content.Context
import net.gokturka.xhermes.ModuleStatus
import net.gokturka.xhermes.SettingsProvider
import net.gokturka.xhermes.util.ModuleStatusHelper
import net.gokturka.xhermes.util.XposedRemoteStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native Kotlin router for all XHMP v1 RPCs executed headlessly inside
 * [SettingsProvider.call] when the XHermes UI app is closed (AIDL Daemon mode).
 *
 * Delegates persistence to [HeadlessStateStore], config/script/backup operations to
 * [HeadlessConfigRpc], and library/bundle/frida operations to [HeadlessLibraryRpc].
 */
object HeadlessRpcHandler {
    private val stateLock get() = SettingsProvider.CONFIGS_LOCK

    fun handle(context: Context, method: String, params: JSONObject): JSONObject {
        return when (method) {
            // --- Scripts ---
            "scripts.list" -> synchronized(stateLock) {
                JSONObject().put("scripts", HeadlessStateStore.loadState(context).scripts)
            }
            "scripts.get" -> synchronized(stateLock) {
                val id = params.optString("id", "")
                val found = HeadlessStateStore.findById(HeadlessStateStore.loadState(context).scripts, id)
                    ?: throw IllegalArgumentException("Script not found: $id")
                JSONObject().put("script", found)
            }
            "scripts.upsert" -> synchronized(stateLock) {
                val script = params.optJSONObject("script") ?: throw IllegalArgumentException("Missing script object")
                val id = script.optString("id", "").trim()
                if (id.isEmpty()) throw IllegalArgumentException("Missing script.id")
                val st = HeadlessStateStore.loadState(context)
                val (nextArr, merged) = HeadlessStateStore.upsertById(st.scripts, script)
                st.scripts = nextArr
                HeadlessStateStore.persistState(context, st)
                JSONObject().put("ok", true).put("script", merged)
            }
            "scripts.delete" -> HeadlessConfigRpc.handleScriptsDelete(context, params)

            // --- Frida Gadget ---
            "frida.status" -> HeadlessLibraryRpc.handleFridaStatus(context)
            "frida.configure" -> HeadlessLibraryRpc.handleFridaConfigure(context, params)

            // --- Configs ---
            "configs.list" -> synchronized(stateLock) {
                JSONObject().put("configs", HeadlessStateStore.loadState(context).configs)
            }
            "configs.get" -> synchronized(stateLock) {
                val id = params.optString("id", "")
                val found = HeadlessStateStore.findById(HeadlessStateStore.loadState(context).configs, id)
                    ?: throw IllegalArgumentException("Config not found: $id")
                JSONObject().put("config", found)
            }
            "configs.upsert" -> HeadlessConfigRpc.handleConfigsUpsert(context, params)
            "configs.delete" -> synchronized(stateLock) {
                val id = params.optString("id", "").trim()
                val st = HeadlessStateStore.loadState(context)
                st.configs = HeadlessStateStore.removeById(st.configs, id)
                HeadlessStateStore.persistState(context, st)
                JSONObject().put("ok", true)
            }
            "configs.toggle" -> HeadlessConfigRpc.handleConfigsToggle(context, params)

            // --- Dynamic Libraries (.so) ---
            "libs.list" -> synchronized(stateLock) {
                JSONObject()
                    .put("libs", HeadlessStateStore.loadState(context).libraries)
                    .put("deviceAbi", HeadlessStateStore.getPrimaryAbi())
            }
            "libs.symbols" -> HeadlessLibraryRpc.handleLibsSymbols(context, params)
            "libs.upload" -> HeadlessLibraryRpc.handleLibsUpload(context, params)
            "libs.upsert" -> synchronized(stateLock) {
                val lib = params.optJSONObject("lib") ?: throw IllegalArgumentException("Missing lib object")
                val id = lib.optString("id", "").trim()
                if (id.isEmpty()) throw IllegalArgumentException("Missing lib.id")
                val st = HeadlessStateStore.loadState(context)
                val (nextArr, merged) = HeadlessStateStore.upsertById(st.libraries, lib)
                st.libraries = nextArr
                HeadlessStateStore.persistState(context, st)
                JSONObject().put("ok", true).put("lib", merged)
            }
            "libs.delete" -> HeadlessLibraryRpc.handleLibsDelete(context, params)

            // --- Bundles (.xhermes / .zip) ---
            "bundles.list" -> synchronized(stateLock) {
                JSONObject().put("bundles", HeadlessStateStore.loadState(context).bundles)
            }
            "bundles.install" -> HeadlessLibraryRpc.handleBundlesInstall(context, params)
            "bundles.toggle" -> HeadlessLibraryRpc.handleBundlesToggle(context, params)
            "bundles.setOptions" -> HeadlessLibraryRpc.handleBundlesSetOptions(context, params)
            "bundles.delete" -> HeadlessLibraryRpc.handleBundlesDelete(context, params)

            // --- Apps ---
            "apps.list" -> JSONObject().put("apps", JSONArray(InstalledAppsHelper.listInstalledAppsJson(context)))
            "apps.hooked" -> {
                XposedRemoteStore.awaitBoundBriefly(context, 300L)
                val pkgs = ModuleStatusHelper.getActiveHookedPackagesJson(context)
                JSONObject().put("packages", pkgs).put("hooked", pkgs)
            }

            // --- Live Hermes REPL ---
            "repl.eval" -> {
                val pkg = params.optString("packageName", "").trim()
                val code = params.optString("code", "")
                val timeoutMs = params.optLong("timeoutMs", 10000L).coerceIn(1000L, 60000L)
                if (pkg.isEmpty()) throw IllegalArgumentException("Missing packageName for repl.eval")
                if (code.trim().isEmpty()) throw IllegalArgumentException("Missing code for repl.eval")
                val startMs = System.currentTimeMillis()
                XposedRemoteStore.ensureReplReady(context)
                val res = SettingsProvider.ReplBroker.enqueueAndWait(pkg, code, timeoutMs)
                JSONObject().apply {
                    put("ok", res.ok)
                    put("packageName", pkg)
                    put("value", res.value)
                    put("error", res.error ?: JSONObject.NULL)
                    put("durationMs", System.currentTimeMillis() - startMs)
                }
            }

            // --- Backup ---
            "backup.export" -> HeadlessConfigRpc.handleBackupExport(context)
            "backup.import" -> HeadlessConfigRpc.handleBackupImport(context, params)

            // --- Status ---
            "status.read" -> {
                XposedRemoteStore.awaitBoundBriefly(context, 300L)
                val active = ModuleStatusHelper.isModuleActive(context)
                val svcBound = XposedRemoteStore.isServiceBound()
                val fwLabel = ModuleStatus.getFrameworkInfo()
                    .ifBlank { XposedRemoteStore.getFrameworkLabel() ?: "AIDL Daemon (headless)" }
                JSONObject().apply {
                    put("moduleActive", active)
                    put("appVersion", HeadlessStateStore.getAppVersionName(context))
                    put(
                        "activationMethod",
                        when {
                            ModuleStatus.isSelfHooked() || svcBound -> "self-scope"
                            active -> "fallback-ipc"
                            else -> "inactive"
                        },
                    )
                    put("frameworkInfo", fwLabel)
                    put("daemonStandby", true)
                }
            }

            // --- Internal daemon snapshot refresh ---
            "__snapshot__" -> synchronized(stateLock) {
                val st = HeadlessStateStore.loadState(context)
                JSONObject().apply {
                    put("enabled", st.remote.optBoolean("enabled", false))
                    put("serverUrl", st.remote.optString("serverUrl", ""))
                    put("token", st.remote.optString("token", ""))
                    put("deviceId", st.remote.optString("deviceId", "android-daemon"))
                    put("deviceName", st.remote.optString("deviceName", "Android Device"))
                    put("appVersion", HeadlessStateStore.getAppVersionName(context))
                    put("deviceAbi", HeadlessStateStore.getPrimaryAbi())
                    put("moduleActive", ModuleStatusHelper.isModuleActive(context))
                    put("scripts", st.scripts)
                    put("configs", st.configs)
                    put("libs", st.libraries)
                    put("bundles", st.bundles)
                    put("hookedPackages", ModuleStatusHelper.getActiveHookedPackagesJson(context))
                }
            }

            else -> throw UnsupportedOperationException("Method not found: $method")
        }
    }
}
