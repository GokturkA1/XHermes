package net.gokturka.xhermes.bridge

import org.json.JSONArray
import org.json.JSONObject

/**
 * Thread-safe snapshot and installed-apps TTL cache for [PrivilegedXhmpRelay],
 * enabling fast headless read responses when the XHermes UI is closed or background-frozen.
 */
internal class DaemonSnapshotCache {
    companion object {
        private const val APPS_CACHE_TTL_MS = 60_000L
    }

    private val snapshotLock = Any()

    @Volatile
    private var snapshot: JSONObject? = null

    @Volatile
    private var installedAppsCachedAtMs: Long = 0L

    fun current(): JSONObject? = synchronized(snapshotLock) { snapshot }

    fun update(parsed: JSONObject) {
        synchronized(snapshotLock) {
            snapshot = parsed
            if ((parsed.optJSONArray("installedApps")?.length() ?: 0) > 0) {
                installedAppsCachedAtMs = System.currentTimeMillis()
            }
        }
    }

    fun buildEndpointKey(snap: JSONObject): String {
        val remoteEnabled = snap.optBoolean("enabled", false)
        val url = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        val deviceId = snap.optString("deviceId", "").trim()
        val deviceName = snap.optString("deviceName", "").trim()
        return "$remoteEnabled|$url|$token|$deviceId|$deviceName"
    }

    fun tryServeCachedRead(method: String, params: JSONObject): JSONObject? {
        val snap = synchronized(snapshotLock) { snapshot } ?: return null
        return when (method) {
            "scripts.list" -> if (snap.has("scripts")) {
                JSONObject().apply {
                    put("scripts", snap.optJSONArray("scripts") ?: JSONArray())
                }
            } else null

            "configs.list" -> if (snap.has("configs")) {
                JSONObject().apply {
                    put("configs", snap.optJSONArray("configs") ?: JSONArray())
                }
            } else null

            "libs.list" -> if (snap.has("libs")) {
                JSONObject().apply {
                    put("libs", snap.optJSONArray("libs") ?: JSONArray())
                    put("deviceAbi", snap.optString("deviceAbi", "arm64-v8a"))
                }
            } else null

            "bundles.list" -> if (snap.has("bundles")) {
                JSONObject().apply {
                    put("bundles", snap.optJSONArray("bundles") ?: JSONArray())
                }
            } else null

            "apps.list" -> {
                val forceRefresh = params.optBoolean("forceRefresh", false)
                val cachedApps = snap.optJSONArray("installedApps")
                val freshEnough = (System.currentTimeMillis() - installedAppsCachedAtMs) < APPS_CACHE_TTL_MS
                if (!forceRefresh && freshEnough && cachedApps != null && cachedApps.length() > 0) {
                    JSONObject().apply { put("apps", cachedApps) }
                } else {
                    null
                }
            }

            else -> null
        }
    }

    fun updateAppsCache(apps: JSONArray) {
        if (apps.length() == 0) return
        synchronized(snapshotLock) {
            val curSnap = snapshot ?: return
            try {
                val nextSnap = JSONObject(curSnap.toString())
                nextSnap.put("installedApps", apps)
                snapshot = nextSnap
                installedAppsCachedAtMs = System.currentTimeMillis()
            } catch (_: Throwable) {}
        }
    }

    fun mergeFreshSnapshot(fresh: JSONObject) {
        synchronized(snapshotLock) {
            val cachedApps = snapshot?.optJSONArray("installedApps")
            if (cachedApps != null && !fresh.has("installedApps")) {
                fresh.put("installedApps", cachedApps)
            }
            snapshot = fresh
        }
    }
}
