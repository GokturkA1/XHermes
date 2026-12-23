package net.gokturka.xhermes.module

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import io.github.libxposed.api.XposedInterface
import net.gokturka.xhermes.util.RemoteIpcNames
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Target-process REPL & hook-registration IPC client with dual transport:
 * tries `SettingsProvider` ContentProvider first (with a 30s negative-cache backoff on Android 11+
 * AppsFilter blocks), then falls back seamlessly to the authenticated `127.0.0.1` loopback server
 * published via LibXposed `RemotePreferences`.
 */
internal object TargetReplClient {
    private const val PROVIDER_BACKOFF_MS = 30_000L

    @Volatile
    private var replResolver: ContentResolver? = null

    @Volatile
    private var replPackageName: String = ""

    @Volatile
    private var replXposed: XposedInterface? = null

    @Volatile
    private var providerBlockedUntilMs: Long = 0L

    fun configure(resolver: ContentResolver, packageName: String, xposed: XposedInterface?) {
        replResolver = resolver
        replPackageName = packageName
        if (xposed != null) {
            replXposed = xposed
        }
    }

    fun pollCommands(): JSONArray {
        val resolver = replResolver
        val pkg = replPackageName
        var cmdsArr = JSONArray()
        var providerOk = false
        val nowMs = System.currentTimeMillis()
        if (resolver != null && pkg.isNotBlank() && nowMs >= providerBlockedUntilMs) {
            try {
                val pollUri = Uri.parse("content://net.gokturka.xhermes.provider/repl/poll?pkg=${Uri.encode(pkg)}")
                val cursor = resolver.query(pollUri, null, null, null, null)
                if (cursor != null) {
                    providerOk = true
                    cursor.use { c ->
                        val idIdx = c.getColumnIndex("id")
                        val codeIdx = c.getColumnIndex("code")
                        while (c.moveToNext()) {
                            if (idIdx != -1 && codeIdx != -1) {
                                cmdsArr.put(
                                    JSONObject().apply {
                                        put("id", c.getString(idIdx))
                                        put("code", c.getString(codeIdx))
                                    }
                                )
                            }
                        }
                    }
                } else {
                    providerBlockedUntilMs = nowMs + PROVIDER_BACKOFF_MS
                }
            } catch (_: Throwable) {
                providerBlockedUntilMs = nowMs + PROVIDER_BACKOFF_MS
            }
        }
        if (!providerOk && pkg.isNotBlank()) {
            cmdsArr = pollReplViaLoopback(pkg)
        }
        return cmdsArr
    }

    fun postResult(req: JSONObject, rawJsonBody: String) {
        val resolver = replResolver
        var providerOk = false
        val nowMs = System.currentTimeMillis()
        if (resolver != null && nowMs >= providerBlockedUntilMs) {
            try {
                val resUri = Uri.parse("content://net.gokturka.xhermes.provider/repl/result")
                val values = ContentValues().apply {
                    put("id", req.optString("id", ""))
                    put("ok", req.optBoolean("ok", false))
                    put("value", req.optString("value", ""))
                    if (!req.isNull("error")) {
                        put("error", req.optString("error", ""))
                    }
                }
                providerOk = resolver.insert(resUri, values) != null
                if (!providerOk) providerBlockedUntilMs = nowMs + PROVIDER_BACKOFF_MS
            } catch (_: Throwable) {
                providerBlockedUntilMs = nowMs + PROVIDER_BACKOFF_MS
            }
        }
        if (!providerOk) {
            postReplResultViaLoopback(rawJsonBody)
        }
    }

    fun registerHookViaLoopback(pkg: String, xposed: XposedInterface?): Boolean {
        val endpoint = getLoopbackReplEndpoint(xposed ?: replXposed) ?: return false
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://127.0.0.1:${endpoint.first}/register_hook")
            val bodyBytes = JSONObject().put("packageName", pkg).toString().toByteArray(Charsets.UTF_8)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 800
                readTimeout = 1200
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            conn.responseCode == 200
        } catch (_: Throwable) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun getLoopbackReplEndpoint(xposed: XposedInterface? = replXposed): Pair<Int, String>? {
        val xp = xposed ?: return null
        return try {
            val prefs = xp.getRemotePreferences(RemoteIpcNames.REMOTE_REPL_GROUP)
            val p = prefs.getInt(RemoteIpcNames.KEY_REPL_PORT, 0)
            val tok = prefs.getString(RemoteIpcNames.KEY_REPL_TOKEN, "") ?: ""
            if (p in 1..65535 && tok.isNotEmpty()) Pair(p, tok) else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun pollReplViaLoopback(pkg: String): JSONArray {
        val endpoint = getLoopbackReplEndpoint() ?: return JSONArray()
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://127.0.0.1:${endpoint.first}/repl/poll?pkg=${Uri.encode(pkg)}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 800
                readTimeout = 1200
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                JSONObject(text).optJSONArray("commands") ?: JSONArray()
            } else {
                JSONArray()
            }
        } catch (_: Throwable) {
            JSONArray()
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun postReplResultViaLoopback(jsonBody: String) {
        val endpoint = getLoopbackReplEndpoint() ?: return
        var conn: HttpURLConnection? = null
        try {
            val url = URL("http://127.0.0.1:${endpoint.first}/repl/result")
            val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 800
                readTimeout = 1500
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            conn.responseCode
        } catch (_: Throwable) {
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }
}
