package com.xhermes.bridge

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight native Kotlin XHMP v1 WebSocket standby client running inside the privileged
 * Shizuku / Sui / Nightzuku AIDL daemon (`com.xhermes:shizuku_daemon`).
 *
 * Lifecycle:
 * - While XHermes UI is alive, UI's JS XhmpDeviceClient owns the WebSocket connection.
 * - The instant XHermes UI is swiped away / killed (`Binder.DeathRecipient.binderDied`),
 *   this relay takes over the XHMP WebSocket connection so Remote Server & VS Code stay online,
 *   streaming live logcat, restarting packages, and serving the latest synced state.
 * - The instant XHermes UI reopens (`attachUiClient`), this relay cleanly steps down so JS resumes.
 */
class PrivilegedXhmpRelay(
    private val getUid: () -> Int,
    private val getUptimeMs: () -> Long,
    private val onRestartPackage: (String) -> Pair<Boolean, Boolean>,
    private val onStartLogStream: ((JSONObject) -> Unit) -> Boolean,
    private val onStopLogStream: () -> Unit,
    private val onGetRecentLogsJson: (Int) -> String,
) {
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "XHermesDaemonXhmp").apply { isDaemon = true }
    }

    @Volatile
    private var snapshot: JSONObject? = null
    @Volatile
    private var ws: WebSocket? = null
    private val active = AtomicBoolean(false)
    private val seq = AtomicInteger(1)
    @Volatile
    private var reconnectTask: ScheduledFuture<*>? = null

    fun updateSnapshot(json: String?) {
        if (json.isNullOrBlank()) return
        try {
            snapshot = JSONObject(json)
        } catch (_: Throwable) {}
    }

    fun startStandby() {
        val snap = snapshot ?: return
        if (!snap.optBoolean("enabled", false)) return
        val url = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        if (url.isEmpty() || token.isEmpty()) return

        if (active.compareAndSet(false, true)) {
            connectNow()
        }
    }

    fun stopStandby() {
        active.set(false)
        cancelReconnect()
        val existing = ws
        ws = null
        try {
            existing?.close(1000, "UI reattached")
        } catch (_: Throwable) {}
    }

    fun shutdown() {
        stopStandby()
        scheduler.shutdownNow()
    }

    private fun cancelReconnect() {
        try {
            reconnectTask?.cancel(false)
        } catch (_: Throwable) {}
        reconnectTask = null
    }

    private fun scheduleReconnect() {
        if (!active.get()) return
        cancelReconnect()
        reconnectTask = scheduler.schedule({
            if (active.get()) connectNow()
        }, 3, TimeUnit.SECONDS)
    }

    private fun normalizeDeviceWsUrl(raw: String): String {
        var url = raw.trim()
        val qIdx = url.indexOfAny(charArrayOf('?', '#'))
        if (qIdx >= 0) url = url.substring(0, qIdx).trim()
        val lower = url.lowercase()
        url = when {
            lower.startsWith("http://") -> "ws://" + url.substring(7)
            lower.startsWith("https://") -> "wss://" + url.substring(8)
            lower.startsWith("ws://") -> "ws://" + url.substring(5)
            lower.startsWith("wss://") -> "wss://" + url.substring(6)
            else -> {
                val host = url.substringBefore('/').lowercase()
                val isHttps = host.endsWith(":443") ||
                    host.contains("ngrok") ||
                    host.contains("trycloudflare.com") ||
                    host.contains("loca.lt")
                (if (isHttps) "wss://" else "ws://") + url
            }
        }
        url = url.trimEnd('/')
        if (!url.endsWith("/ws/device") && !url.endsWith("/ws")) {
            url += "/ws/device"
        }
        return url
    }

    private fun connectNow() {
        val snap = snapshot ?: return
        val rawUrl = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        if (rawUrl.isEmpty() || token.isEmpty()) return

        val wsUrl = normalizeDeviceWsUrl(rawUrl)
        val req = Request.Builder()
            .url(wsUrl)
            .header("ngrok-skip-browser-warning", "true")
            .header("User-Agent", "XHermes-AIDL-Daemon")
            .build()

        ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active.get()) {
                    webSocket.close(1000, "Inactive")
                    return
                }
                sendHello(webSocket, snap, token)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!active.get()) return
                handleMessage(webSocket, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (ws === webSocket) ws = null
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (ws === webSocket) ws = null
                scheduleReconnect()
            }
        })
    }

    private fun sendHello(webSocket: WebSocket, snap: JSONObject, token: String) {
        val id = "daemon-${seq.getAndIncrement()}"
        val params = JSONObject().apply {
            put("protocolVersion", "1.0")
            put("role", "device")
            put("deviceId", snap.optString("deviceId", "android-daemon"))
            put("deviceName", snap.optString("deviceName", "Android Device"))
            put("appVersion", snap.optString("appVersion", "2.4.1"))
            put("platform", "android")
            put("capabilities", JSONArray(listOf(
                "scripts.crud", "configs.crud", "libs.crud", "bundles.crud",
                "apps.restart", "logs.subscribe", "daemon.standby"
            )))
            put("auth", JSONObject().apply { put("token", token) })
        }
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", "session.hello")
            put("params", params)
        }
        webSocket.send(frame.toString())
    }

    private fun sendResult(webSocket: WebSocket, id: Any, result: JSONObject) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }
        webSocket.send(frame.toString())
    }

    private fun sendError(webSocket: WebSocket, id: Any, code: Int, message: String) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", JSONObject().apply {
                put("code", code)
                put("message", message)
            })
        }
        webSocket.send(frame.toString())
    }

    private fun sendNotify(method: String, params: JSONObject) {
        val activeWs = ws ?: return
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        try {
            activeWs.send(frame.toString())
        } catch (_: Throwable) {}
    }

    private fun handleMessage(webSocket: WebSocket, raw: String) {
        val msg = try { JSONObject(raw) } catch (_: Throwable) { return }
        val method = msg.optString("method", "")
        if (method.isEmpty()) return
        val id = msg.opt("id") ?: return
        val params = msg.optJSONObject("params") ?: JSONObject()
        val snap = snapshot ?: JSONObject()

        try {
            when (method) {
                "session.ping" -> sendResult(webSocket, id, JSONObject().apply {
                    put("pong", true)
                    put("daemonStandby", true)
                })
                "status.read" -> sendResult(webSocket, id, JSONObject().apply {
                    put("moduleActive", snap.optBoolean("moduleActive", false))
                    put("frameworkInfo", "AIDL Daemon (UID ${getUid()}, standby)")
                    put("daemonStandby", true)
                    put("uptimeMs", getUptimeMs())
                })
                "scripts.list" -> sendResult(webSocket, id, JSONObject().apply {
                    put("scripts", snap.optJSONArray("scripts") ?: JSONArray())
                })
                "configs.list" -> sendResult(webSocket, id, JSONObject().apply {
                    put("configs", snap.optJSONArray("configs") ?: JSONArray())
                })
                "libs.list" -> sendResult(webSocket, id, JSONObject().apply {
                    put("libs", snap.optJSONArray("libs") ?: JSONArray())
                    put("deviceAbi", snap.optString("deviceAbi", "arm64-v8a"))
                })
                "bundles.list" -> sendResult(webSocket, id, JSONObject().apply {
                    put("bundles", snap.optJSONArray("bundles") ?: JSONArray())
                })
                "apps.hooked" -> sendResult(webSocket, id, JSONObject().apply {
                    put("packages", snap.optJSONArray("hookedPackages") ?: JSONArray())
                })
                "apps.restart" -> {
                    val pkg = params.optString("packageName", "").trim()
                    val (stopped, launched) = onRestartPackage(pkg)
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", stopped || launched)
                        put("packageName", pkg)
                        put("usedRoot", getUid() == 0)
                        put("launched", launched)
                    })
                }
                "logs.start" -> {
                    val started = onStartLogStream { entry ->
                        sendNotify("logs.entry", entry)
                    }
                    sendResult(webSocket, id, JSONObject().apply { put("ok", started) })
                }
                "logs.stop" -> {
                    onStopLogStream()
                    sendResult(webSocket, id, JSONObject().apply { put("ok", true) })
                }
                "logs.recent" -> {
                    val limit = params.optInt("limit", 100)
                    val arr = try { JSONArray(onGetRecentLogsJson(limit)) } catch (_: Throwable) { JSONArray() }
                    sendResult(webSocket, id, JSONObject().apply { put("logs", arr) })
                }
                else -> sendError(
                    webSocket,
                    id,
                    -32001,
                    "XHermes UI is closed (AIDL Daemon Standby). Open XHermes on device for write/REPL RPC '$method'."
                )
            }
        } catch (t: Throwable) {
            sendError(webSocket, id, -32603, t.message ?: "Daemon RPC error")
        }
    }
}
