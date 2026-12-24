package net.gokturka.xhermes.module

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import io.github.libxposed.api.XposedInterface
import net.gokturka.xhermes.util.RemoteIpcNames
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Target-process REPL & hook-registration IPC client with dual transport:
 * tries `SettingsProvider` ContentProvider first (with a 30s negative-cache backoff on Android 11+
 * AppsFilter blocks), then falls back seamlessly to the authenticated `127.0.0.1` loopback server
 * published via LibXposed `RemotePreferences`.
 *
 * Uses raw loopback TCP sockets (`127.0.0.1`) rather than `HttpURLConnection` so Android's
 * `NetworkSecurityPolicy` cleartext checks and system/VPN HTTP proxies can never block local IPC.
 */
internal object TargetReplClient {
    private const val PROVIDER_BACKOFF_MS = 30_000L
    private const val MAX_RESP_BYTES = 2 * 1024 * 1024

    @Volatile
    private var replResolver: ContentResolver? = null

    @Volatile
    private var replPackageName: String = ""

    @Volatile
    private var replXposed: XposedInterface? = null

    @Volatile
    private var providerBlockedUntilMs: Long = 0L

    private val loggedProviderFallback = AtomicBoolean(false)
    private val loggedEndpointMissing = AtomicBoolean(false)
    private val loggedLoopbackPollError = AtomicBoolean(false)
    private val loggedLoopbackResultError = AtomicBoolean(false)
    private val loggedLoopbackConnected = AtomicBoolean(false)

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
            if (loggedProviderFallback.compareAndSet(false, true)) {
                XLog.i("TargetReplClient: ContentProvider unavailable for '$pkg'; switching to loopback REPL broker.")
            }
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
        return try {
            val body = JSONObject().put("packageName", pkg).toString()
            val (status, _) = loopbackHttpRequest(
                port = endpoint.first,
                token = endpoint.second,
                method = "POST",
                pathAndQuery = "/register_hook",
                body = body,
                timeoutMs = 1500,
            )
            status == 200
        } catch (t: Throwable) {
            XLog.w("TargetReplClient: registerHookViaLoopback failed (127.0.0.1:${endpoint.first}): ${t.message}")
            false
        }
    }

    private fun getLoopbackReplEndpoint(xposed: XposedInterface? = replXposed): Pair<Int, String>? {
        val xp = xposed
        if (xp == null) {
            if (loggedEndpointMissing.compareAndSet(false, true)) {
                XLog.w("TargetReplClient: XposedInterface is null; cannot read RemotePreferences('${RemoteIpcNames.REMOTE_REPL_GROUP}').")
            }
            return null
        }
        return try {
            val prefs = xp.getRemotePreferences(RemoteIpcNames.REMOTE_REPL_GROUP)
            val p = prefs.getInt(RemoteIpcNames.KEY_REPL_PORT, 0)
            val tok = prefs.getString(RemoteIpcNames.KEY_REPL_TOKEN, "") ?: ""
            if (p in 1..65535 && tok.isNotEmpty()) {
                loggedEndpointMissing.set(false)
                Pair(p, tok)
            } else {
                if (loggedEndpointMissing.compareAndSet(false, true)) {
                    XLog.w("TargetReplClient: Loopback REPL endpoint not published yet in RemotePreferences (port=$p, tokenEmpty=${tok.isEmpty()}).")
                }
                null
            }
        } catch (t: Throwable) {
            if (loggedEndpointMissing.compareAndSet(false, true)) {
                XLog.w("TargetReplClient: Failed to read RemotePreferences('${RemoteIpcNames.REMOTE_REPL_GROUP}'): ${t.message}")
            }
            null
        }
    }

    private fun pollReplViaLoopback(pkg: String): JSONArray {
        val endpoint = getLoopbackReplEndpoint() ?: return JSONArray()
        return try {
            val (status, respBody) = loopbackHttpRequest(
                port = endpoint.first,
                token = endpoint.second,
                method = "GET",
                pathAndQuery = "/repl/poll?pkg=${Uri.encode(pkg)}",
                body = null,
                timeoutMs = 1500,
            )
            if (status == 200) {
                if (loggedLoopbackConnected.compareAndSet(false, true)) {
                    XLog.i("TargetReplClient: Connected to loopback REPL broker on 127.0.0.1:${endpoint.first}.")
                }
                loggedLoopbackPollError.set(false)
                JSONObject(respBody).optJSONArray("commands") ?: JSONArray()
            } else {
                if (loggedLoopbackPollError.compareAndSet(false, true)) {
                    XLog.w("TargetReplClient: Loopback REPL poll HTTP $status from 127.0.0.1:${endpoint.first}: $respBody")
                }
                JSONArray()
            }
        } catch (t: Throwable) {
            if (loggedLoopbackPollError.compareAndSet(false, true)) {
                XLog.w("TargetReplClient: Loopback REPL poll failed (127.0.0.1:${endpoint.first}): ${t.javaClass.simpleName}: ${t.message}")
            }
            JSONArray()
        }
    }

    private fun postReplResultViaLoopback(jsonBody: String) {
        val endpoint = getLoopbackReplEndpoint() ?: return
        try {
            val (status, respBody) = loopbackHttpRequest(
                port = endpoint.first,
                token = endpoint.second,
                method = "POST",
                pathAndQuery = "/repl/result",
                body = jsonBody,
                timeoutMs = 1800,
            )
            if (status == 200) {
                loggedLoopbackResultError.set(false)
            } else if (loggedLoopbackResultError.compareAndSet(false, true)) {
                XLog.w("TargetReplClient: Loopback REPL result HTTP $status from 127.0.0.1:${endpoint.first}: $respBody")
            }
        } catch (t: Throwable) {
            if (loggedLoopbackResultError.compareAndSet(false, true)) {
                XLog.w("TargetReplClient: Loopback REPL result post failed (127.0.0.1:${endpoint.first}): ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun loopbackHttpRequest(
        port: Int,
        token: String,
        method: String,
        pathAndQuery: String,
        body: String?,
        timeoutMs: Int,
    ): Pair<Int, String> {
        val bodyBytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        Socket().use { sock ->
            sock.soTimeout = timeoutMs
            sock.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), timeoutMs)
            val header = buildString {
                append("$method $pathAndQuery HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("X-XHermes-Repl-Token: $token\r\n")
                if (body != null) {
                    append("Content-Type: application/json; charset=utf-8\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            val out = sock.getOutputStream()
            out.write(header.toByteArray(Charsets.ISO_8859_1))
            if (bodyBytes.isNotEmpty()) {
                out.write(bodyBytes)
            }
            out.flush()

            val input = BufferedInputStream(sock.getInputStream())
            val raw = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (total < MAX_RESP_BYTES) {
                val n = input.read(buf)
                if (n == -1) break
                raw.write(buf, 0, n)
                total += n
            }
            val respBytes = raw.toByteArray()
            val sepIdx = findHeaderBodySplit(respBytes)
            if (sepIdx < 0) return Pair(0, "")
            val headerStr = String(respBytes, 0, sepIdx, Charsets.ISO_8859_1)
            val statusLine = headerStr.substringBefore("\r\n")
            val statusCode = statusLine.split(' ').getOrNull(1)?.trim()?.toIntOrNull() ?: 0
            val bodyStart = sepIdx + 4
            val respBody = if (bodyStart <= respBytes.size) {
                String(respBytes, bodyStart, respBytes.size - bodyStart, Charsets.UTF_8)
            } else {
                ""
            }
            return Pair(statusCode, respBody)
        }
    }

    private fun findHeaderBodySplit(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }
}
