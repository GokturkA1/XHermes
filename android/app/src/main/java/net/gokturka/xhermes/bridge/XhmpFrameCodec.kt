package net.gokturka.xhermes.bridge

import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * XHMP v1 JSON-RPC frame builders, WebSocket URL normalization, and mutation notification routing
 * used exclusively by [PrivilegedXhmpRelay].
 */
internal object XhmpFrameCodec {
    fun normalizeDeviceWsUrl(raw: String): String? {
        var url = raw.trim()
        if (url.isEmpty()) return null
        val qIdx = url.indexOfAny(charArrayOf('?', '#'))
        if (qIdx >= 0) url = url.substring(0, qIdx).trim()
        val lower = url.lowercase(Locale.ROOT)
        url = when {
            lower.startsWith("http://") -> "ws://" + url.substring(7)
            lower.startsWith("https://") -> "wss://" + url.substring(8)
            lower.startsWith("ws://") -> "ws://" + url.substring(5)
            lower.startsWith("wss://") -> "wss://" + url.substring(6)
            lower.contains("://") -> return null
            else -> {
                val host = url.substringBefore('/').lowercase(Locale.ROOT)
                val isHttps = host.endsWith(":443") ||
                    host.contains("ngrok") ||
                    host.contains("trycloudflare.com") ||
                    host.contains("loca.lt") ||
                    host.contains("serveo.net") ||
                    host.contains("pinggy.link")
                (if (isHttps) "wss://" else "ws://") + url
            }
        }
        url = url.trimEnd('/')
        if (url == "ws://" || url == "wss://") return null
        if (!url.endsWith("/ws/device") && !url.endsWith("/ws")) {
            url += "/ws/device"
        }
        return url
    }

    fun sendHello(webSocket: WebSocket, id: String, snap: JSONObject, token: String) {
        val params = JSONObject().apply {
            put("protocolVersion", "1.0")
            put("role", "device")
            put("deviceId", snap.optString("deviceId", "android-daemon"))
            put("deviceName", snap.optString("deviceName", "Android Device"))
            put("appVersion", snap.optString("appVersion", net.gokturka.xhermes.BuildConfig.VERSION_NAME))
            put("platform", "android")
            put(
                "capabilities",
                JSONArray(
                    listOf(
                        "scripts.crud", "configs.crud", "libs.crud", "libs.symbols",
                        "bundles.crud", "apps.list", "apps.restart", "apps.forceStop",
                        "logs.subscribe", "repl.eval", "frida.control", "status.read",
                        "backup.export", "backup.import",
                        "daemon.zero_disconnect", "daemon.headless_rpc"
                    )
                )
            )
            put("auth", JSONObject().apply { put("token", token) })
        }
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", "session.hello")
            put("params", params)
        }
        try {
            webSocket.send(frame.toString())
        } catch (_: Throwable) {}
    }

    fun sendResult(webSocket: WebSocket, id: Any, result: JSONObject) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
        try {
            webSocket.send(frame.toString())
        } catch (_: Throwable) {}
    }

    fun sendError(webSocket: WebSocket, id: Any, code: Int, message: String) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", JSONObject().apply {
                put("code", code)
                put("message", message)
            })
        }
        try {
            webSocket.send(frame.toString())
        } catch (_: Throwable) {}
    }

    fun sendNotify(webSocket: WebSocket, method: String, params: JSONObject) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        try {
            webSocket.send(frame.toString())
        } catch (_: Throwable) {}
    }

    fun mutationNotifyEvents(method: String): List<String> = when (method) {
        "scripts.upsert", "scripts.delete" -> listOf("scripts.changed")
        "configs.upsert", "configs.delete", "configs.toggle", "frida.configure" -> listOf("configs.changed")
        "libs.upload", "libs.upsert", "libs.delete" -> listOf("libs.changed")
        "bundles.install", "bundles.toggle", "bundles.setOptions", "bundles.delete" -> listOf("bundles.changed")
        "backup.import" -> listOf("scripts.changed", "configs.changed")
        else -> emptyList()
    }
}
