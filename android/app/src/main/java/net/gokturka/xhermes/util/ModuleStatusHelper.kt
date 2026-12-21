package net.gokturka.xhermes.util

import android.content.Context
import net.gokturka.xhermes.ModuleStatus
import net.gokturka.xhermes.SettingsProvider
import org.json.JSONArray
import java.io.File
import java.util.Locale

/**
 * Shared Xposed/NPatch module activation detection and hooked-package TTL queries
 * used by both [net.gokturka.xhermes.XHermesModule] and [net.gokturka.xhermes.bridge.HeadlessRpcHandler].
 */
object ModuleStatusHelper {
    private const val HOOKED_TTL_MS = 24L * 60L * 60L * 1000L

    private val XPOSED_PROP_KEYS = arrayOf(
        "ro.lsposed.version", "persist.sys.lsposed.version", "lsp.version",
        "ro.zygisk.version", "persist.sys.zygisk.version",
        "vxp", "xposed.version",
    )

    private val XPOSED_MAP_MARKERS = arrayOf(
        "liblsplant", "liblspd", "libzygisk", "libriru",
        "lsposed", "libxposed", "npatch", "edxposed",
        "sandhook", "libpine.so", "libwhale.so", "libdobby.so",
    )

    private val MANAGER_PACKAGES = arrayOf(
        "org.lsposed.manager",
        "org.meowcat.edxposed.manager",
        "de.robv.android.xposed.installer",
    )

    fun isXposedMapsDetected(): Boolean {
        return try {
            val maps = File("/proc/self/maps")
            if (!maps.exists() || !maps.canRead()) return false
            maps.useLines { seq ->
                seq.any { line ->
                    val lower = line.lowercase(Locale.ROOT)
                    XPOSED_MAP_MARKERS.any { lower.contains(it) }
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isEnvironmentDetected(context: Context?): Boolean {
        try {
            for (k in XPOSED_PROP_KEYS) {
                if (!getSystemProperty(k).isNullOrEmpty()) return true
            }
            if (isXposedMapsDetected()) return true
            if (context != null) {
                val pm = context.packageManager
                for (p in MANAGER_PACKAGES) {
                    try {
                        pm.getPackageInfo(p, 0)
                        return true
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Throwable) {}
        return false
    }

    fun isHookedFlagActive(context: Context): Boolean = synchronized(SettingsProvider.HOOKED_LOCK) {
        context.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
            .getBoolean("module_active", false)
    }

    fun isModuleActive(context: Context, checkManagerPackages: Boolean = false): Boolean {
        if (ModuleStatus.isSelfHooked()) return true
        if (XposedRemoteStore.isServiceBound()) return true
        if (checkManagerPackages && isEnvironmentDetected(context)) return true
        if (isHookedFlagActive(context)) return true
        return isXposedMapsDetected()
    }

    fun getActiveHookedPackages(context: Context): List<String> = synchronized(SettingsProvider.HOOKED_LOCK) {
        val prefs = context.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
        val set = prefs.getStringSet("hooked_packages", emptySet())?.toSet() ?: emptySet()
        val now = System.currentTimeMillis()
        val active = LinkedHashSet<String>()
        for (pkg in set) {
            val ts = prefs.getLong("ts_$pkg", 0L)
            if (ts > 0L && (now - ts) < HOOKED_TTL_MS) {
                active.add(pkg)
            }
        }
        active.addAll(XposedRemoteStore.getModuleScopePackages())
        active.addAll(XposedRemoteStore.getRunningHookedPackages())
        active.sorted()
    }

    fun getActiveHookedPackagesJson(context: Context): JSONArray =
        JSONArray(getActiveHookedPackages(context))

    private fun getSystemProperty(key: String): String? {
        return try {
            val c = Class.forName("android.os.SystemProperties")
            val get = c.getMethod("get", String::class.java)
            val result = get.invoke(null, key) as? String
            if (result.isNullOrBlank()) null else result
        } catch (_: Throwable) {
            null
        }
    }
}
