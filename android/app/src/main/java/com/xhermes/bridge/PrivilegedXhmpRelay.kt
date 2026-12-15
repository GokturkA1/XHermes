package com.xhermes.bridge

import android.os.ParcelFileDescriptor
import com.xhermes.IShizukuRemoteCallback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single-Owner native Kotlin XHMP v1 WebSocket client running permanently inside the privileged
 * Shizuku / Sui / Nightzuku AIDL daemon (`com.xhermes:shizuku_daemon`).
 *
 * Zero-disconnect lifecycle:
 * - While AIDL Daemon mode is active, this client is the SOLE owner of the WebSocket connection.
 * - Closing or reopening XHermes UI NEVER closes the WebSocket (0ms disconnect!).
 * - When XHermes UI is attached (`remoteCallback != null`), write/REPL/full RPCs are forwarded
 *   over AIDL (using ParcelFileDescriptor for large payloads > 200KB to bypass 1MB Binder limit).
 * - When XHermes UI is closed (`remoteCallback == null`), read/list/status/logcat/restart RPCs
 *   continue seamlessly from the daemon process!
 */
class PrivilegedXhmpRelay(
    private val getUid: () -> Int,
    private val getUptimeMs: () -> Long,
    private val onRestartPackage: (String) -> Pair<Boolean, Boolean>,
    private val onForceStopPackage: (String) -> Boolean,
    private val onStartLogStream: ((JSONObject) -> Unit) -> Boolean,
    private val onStopLogStream: () -> Unit,
    private val onGetRecentLogsJson: (Int) -> String,
    private val onHeadlessRpc: (String, JSONObject) -> Pair<JSONObject?, Pair<Int, String>?>,
) {
    private data class PendingUiRpc(
        val ws: WebSocket,
        val jsonRpcId: Any,
        val timeoutTask: ScheduledFuture<*>,
    )

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "XHermesDaemonXhmp").apply { isDaemon = true }
    }

    private val headlessExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "XHermesHeadlessRpc").apply { isDaemon = true }
    }

    @Volatile
    private var snapshot: JSONObject? = null
    @Volatile
    private var lastEndpointKey: String = ""
    @Volatile
    private var authFailed: Boolean = false
    @Volatile
    private var ws: WebSocket? = null
    @Volatile
    private var remoteCallback: IShizukuRemoteCallback? = null
    @Volatile
    private var connectionState: String = "disconnected"
    @Volatile
    private var lastError: String? = null

    private val ownerEnabled = AtomicBoolean(false)
    private val seq = AtomicInteger(1)
    private val pendingUiRpcs = ConcurrentHashMap<String, PendingUiRpc>()
    @Volatile
    private var reconnectTask: ScheduledFuture<*>? = null

    fun setRemoteCallback(cb: IShizukuRemoteCallback?) {
        remoteCallback = cb
        if (cb != null) {
            try {
                cb.onConnectionStateChanged(connectionState, lastError)
            } catch (_: Throwable) {}
        }
    }

    fun getConnectionStateJson(): String {
        return JSONObject().apply {
            put("state", connectionState)
            put("error", lastError ?: JSONObject.NULL)
            put("ownerEnabled", ownerEnabled.get())
        }.toString()
    }

    fun setOwnerEnabled(enabled: Boolean) {
        val prev = ownerEnabled.getAndSet(enabled)
        if (enabled) {
            if (!prev || ws == null) {
                connectIfReady()
            }
        } else {
            disconnectNow("Daemon remote disabled")
        }
    }

    private fun buildEndpointKey(snap: JSONObject): String {
        val remoteEnabled = snap.optBoolean("enabled", false)
        val url = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        val deviceId = snap.optString("deviceId", "").trim()
        val deviceName = snap.optString("deviceName", "").trim()
        return "$remoteEnabled|$url|$token|$deviceId|$deviceName"
    }

    fun updateSnapshot(json: String?) {
        if (json.isNullOrBlank()) return
        try {
            val parsed = JSONObject(json)
            snapshot = parsed
            val nextKey = buildEndpointKey(parsed)
            if (!ownerEnabled.get()) {
                lastEndpointKey = nextKey
                return
            }

            val remoteEnabled = parsed.optBoolean("enabled", false)
            val url = parsed.optString("serverUrl", "").trim()
            val token = parsed.optString("token", "").trim()

            if (!remoteEnabled || url.isEmpty() || token.isEmpty()) {
                lastEndpointKey = ""
                disconnectNow("Remote disabled in settings")
            } else if (nextKey != lastEndpointKey || ws == null) {
                val changed = lastEndpointKey.isNotEmpty() && nextKey != lastEndpointKey
                lastEndpointKey = nextKey
                if (changed && ws != null) {
                    disconnectNow("Settings changed", keepOwnerFlag = true)
                }
                if (ws == null) {
                    connectIfReady()
                }
            }
        } catch (_: Throwable) {}
    }

    fun sendUiRpcResponse(reqId: String, resultJson: String?, errorCode: Int, errorMessage: String?) {
        val pending = pendingUiRpcs.remove(reqId) ?: return
        try { pending.timeoutTask.cancel(false) } catch (_: Throwable) {}
        if (errorCode != 0 || !errorMessage.isNullOrEmpty()) {
            sendError(pending.ws, pending.jsonRpcId, if (errorCode != 0) errorCode else -32000, errorMessage ?: "RPC error")
        } else {
            val resObj = try {
                if (resultJson.isNullOrBlank()) JSONObject() else JSONObject(resultJson)
            } catch (_: Throwable) {
                JSONObject().apply { put("value", resultJson ?: "") }
            }
            sendResult(pending.ws, pending.jsonRpcId, resObj)
        }
    }

    fun sendNotification(method: String, paramsJson: String?) {
        val activeWs = ws ?: return
        val params = try {
            if (paramsJson.isNullOrBlank()) JSONObject() else JSONObject(paramsJson)
        } catch (_: Throwable) {
            JSONObject()
        }
        sendNotify(activeWs, method, params)
    }

    fun shutdown() {
        ownerEnabled.set(false)
        disconnectNow("Daemon shutdown")
        scheduler.shutdownNow()
        headlessExecutor.shutdownNow()
    }

    private fun setState(state: String, err: String? = null) {
        connectionState = state
        lastError = err
        try {
            remoteCallback?.onConnectionStateChanged(state, err)
        } catch (_: Throwable) {}
    }

    private fun cancelReconnect() {
        try { reconnectTask?.cancel(false) } catch (_: Throwable) {}
        reconnectTask = null
    }

    private fun scheduleReconnect() {
        if (!ownerEnabled.get()) return
        val snap = snapshot ?: return
        if (!snap.optBoolean("enabled", false)) return
        cancelReconnect()
        reconnectTask = scheduler.schedule({
            if (ownerEnabled.get()) connectIfReady()
        }, 3, TimeUnit.SECONDS)
    }

    private fun disconnectNow(reason: String, keepOwnerFlag: Boolean = false) {
        if (!keepOwnerFlag) {
            cancelReconnect()
        }
        val existing = ws
        ws = null
        try { existing?.close(1000, reason) } catch (_: Throwable) {}
        for ((id, p) in pendingUiRpcs) {
            pendingUiRpcs.remove(id)
            try { p.timeoutTask.cancel(false) } catch (_: Throwable) {}
        }
        if (!keepOwnerFlag) {
            setState("disconnected", null)
        }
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

    private fun connectIfReady() {
        if (!ownerEnabled.get()) return
        val snap = snapshot ?: return
        if (!snap.optBoolean("enabled", false)) return
        val rawUrl = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        if (rawUrl.isEmpty() || token.isEmpty()) return

        cancelReconnect()
        authFailed = false
        lastEndpointKey = buildEndpointKey(snap)
        setState("connecting", null)
        val wsUrl = normalizeDeviceWsUrl(rawUrl)
        val req = try {
            Request.Builder()
                .url(wsUrl)
                .header("ngrok-skip-browser-warning", "true")
                .header("User-Agent", "XHermes-AIDL-Daemon")
                .build()
        } catch (t: Throwable) {
            setState("error", "Invalid server URL: ${t.message}")
            return
        }

        ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!ownerEnabled.get() || ws !== webSocket) {
                    webSocket.close(1000, "Superseded")
                    return
                }
                sendHello(webSocket, snap, token)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!ownerEnabled.get() || ws !== webSocket) return
                handleMessage(webSocket, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (ws === webSocket) {
                    ws = null
                    if (!authFailed) {
                        setState("disconnected", null)
                        scheduleReconnect()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (ws === webSocket) {
                    ws = null
                    setState("error", t.message ?: "WebSocket connection failed")
                    scheduleReconnect()
                }
            }
        })
    }

    private fun sendHello(webSocket: WebSocket, snap: JSONObject, token: String) {
        val id = "daemon-hello-${seq.getAndIncrement()}"
        val params = JSONObject().apply {
            put("protocolVersion", "1.0")
            put("role", "device")
            put("deviceId", snap.optString("deviceId", "android-daemon"))
            put("deviceName", snap.optString("deviceName", "Android Device"))
            put("appVersion", snap.optString("appVersion", com.xhermes.BuildConfig.VERSION_NAME))
            put("platform", "android")
            put("capabilities", JSONArray(listOf(
                "scripts.crud", "configs.crud", "libs.crud", "libs.symbols",
                "bundles.crud", "apps.list", "apps.restart", "apps.forceStop",
                "logs.subscribe", "repl.eval", "frida.control", "status.read",
                "backup.export", "backup.import",
                "daemon.zero_disconnect", "daemon.headless_rpc"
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
        try { webSocket.send(frame.toString()) } catch (_: Throwable) {}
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
        try { webSocket.send(frame.toString()) } catch (_: Throwable) {}
    }

    private fun sendNotify(webSocket: WebSocket, method: String, params: JSONObject) {
        val frame = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        try { webSocket.send(frame.toString()) } catch (_: Throwable) {}
    }

    private fun forwardToUi(webSocket: WebSocket, jsonRpcId: Any, method: String, params: JSONObject): Boolean {
        val cb = remoteCallback ?: return false
        val reqId = "rpc-${seq.getAndIncrement()}"
        val timeoutTask = scheduler.schedule({
            val expired = pendingUiRpcs.remove(reqId)
            if (expired != null) {
                sendError(expired.ws, expired.jsonRpcId, -32002, "UI RPC timeout: $method")
            }
        }, 45, TimeUnit.SECONDS)

        pendingUiRpcs[reqId] = PendingUiRpc(webSocket, jsonRpcId, timeoutTask)
        val paramsStr = params.toString()
        return try {
            if (paramsStr.length > 200_000) {
                val tmp = File.createTempFile("xh_rpc_", ".json")
                try {
                    tmp.writeText(paramsStr, Charsets.UTF_8)
                    ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        cb.onRpcRequestFd(reqId, method, pfd)
                    }
                } finally {
                    tmp.delete()
                }
            } else {
                cb.onRpcRequest(reqId, method, paramsStr)
            }
            true
        } catch (_: Throwable) {
            val removed = pendingUiRpcs.remove(reqId)
            try { removed?.timeoutTask?.cancel(false) } catch (_: Throwable) {}
            remoteCallback = null
            false
        }
    }

    private fun handleMessage(webSocket: WebSocket, raw: String) {
        val msg = try { JSONObject(raw) } catch (_: Throwable) { return }

        // Handle response to our own session.hello
        val respId = msg.optString("id", "")
        if (respId.startsWith("daemon-hello-") && !msg.has("method")) {
            val errObj = msg.optJSONObject("error")
            if (errObj != null) {
                authFailed = true
                setState("error", errObj.optString("message", "Authentication failed"))
                webSocket.close(1000, "Auth error")
            } else {
                authFailed = false
                setState("connected", null)
            }
            return
        }

        val method = msg.optString("method", "")
        if (method.isEmpty()) return
        val id = msg.opt("id") ?: return
        val params = msg.optJSONObject("params") ?: JSONObject()
        val snap = snapshot ?: JSONObject()

        try {
            // Fast daemon-native RPCs (always handled directly in UID 0 / 2000!)
            when (method) {
                "session.ping" -> {
                    sendResult(webSocket, id, JSONObject().apply {
                        put("pong", true)
                        put("daemonOwned", true)
                        put("uiAttached", remoteCallback != null)
                    })
                    return
                }
                "apps.restart" -> {
                    val pkg = params.optString("packageName", "").trim()
                    val (stopped, launched) = onRestartPackage(pkg)
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", stopped || launched)
                        put("packageName", pkg)
                        put("usedRoot", getUid() == 0)
                        put("launched", launched)
                    })
                    return
                }
                "apps.forceStop" -> {
                    val pkg = params.optString("packageName", "").trim()
                    val stopped = onForceStopPackage(pkg)
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", stopped)
                        put("packageName", pkg)
                        put("usedRoot", getUid() == 0)
                    })
                    return
                }
                "logs.start" -> {
                    val filter = params.optString("packageFilter", "").trim().lowercase()
                    val started = onStartLogStream { entry ->
                        if (filter.isEmpty() || entry.toString().lowercase().contains(filter)) {
                            ws?.let { activeWs -> sendNotify(activeWs, "logs.entry", entry) }
                        }
                    }
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", started)
                        put("streaming", started)
                    })
                    return
                }
                "logs.stop" -> {
                    onStopLogStream()
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", true)
                        put("streaming", false)
                    })
                    return
                }
                "logs.recent" -> {
                    val limit = params.optInt("limit", 100)
                    val arr = try { JSONArray(onGetRecentLogsJson(limit)) } catch (_: Throwable) { JSONArray() }
                    sendResult(webSocket, id, JSONObject().apply { put("logs", arr) })
                    return
                }
            }

            // Fast snapshot-backed read/list RPCs (0ms latency, zero Binder size limit, works with UI open OR closed!)
            when (method) {
                "scripts.list" -> if (snap.has("scripts")) {
                    sendResult(webSocket, id, JSONObject().apply {
                        put("scripts", snap.optJSONArray("scripts") ?: JSONArray())
                    })
                    return
                }
                "configs.list" -> if (snap.has("configs")) {
                    sendResult(webSocket, id, JSONObject().apply {
                        put("configs", snap.optJSONArray("configs") ?: JSONArray())
                    })
                    return
                }
                "libs.list" -> if (snap.has("libs")) {
                    sendResult(webSocket, id, JSONObject().apply {
                        put("libs", snap.optJSONArray("libs") ?: JSONArray())
                        put("deviceAbi", snap.optString("deviceAbi", "arm64-v8a"))
                    })
                    return
                }
                "bundles.list" -> if (snap.has("bundles")) {
                    sendResult(webSocket, id, JSONObject().apply {
                        put("bundles", snap.optJSONArray("bundles") ?: JSONArray())
                    })
                    return
                }
                "apps.list" -> {
                    val cachedApps = snap.optJSONArray("installedApps")
                    if (cachedApps != null && cachedApps.length() > 0) {
                        sendResult(webSocket, id, JSONObject().apply { put("apps", cachedApps) })
                        return
                    }
                }
            }

            // If XHermes UI is attached, forward write/REPL/symbols/backup/status RPCs to UI
            if (remoteCallback != null && forwardToUi(webSocket, id, method, params)) {
                return
            }

            // UI is closed -> execute FULL XHMP v1 RPC headlessly via SettingsProvider.call() on worker thread!
            headlessExecutor.execute {
                try {
                    val (result, err) = onHeadlessRpc(method, params)
                    if (err != null) {
                        sendError(webSocket, id, err.first, err.second)
                        return@execute
                    }
                    val resObj = result ?: JSONObject()
                    if (method == "status.read") {
                        resObj.put("frameworkInfo", "AIDL Daemon (UID ${getUid()}, headless)")
                        resObj.put("daemonStandby", true)
                        resObj.put("uptimeMs", getUptimeMs())
                    }
                    if (method == "apps.list") {
                        val apps = resObj.optJSONArray("apps")
                        val curSnap = snapshot
                        if (apps != null && apps.length() > 0 && curSnap != null) {
                            try {
                                val nextSnap = JSONObject(curSnap.toString())
                                nextSnap.put("installedApps", apps)
                                snapshot = nextSnap
                            } catch (_: Throwable) {}
                        }
                    }
                    sendResult(webSocket, id, resObj)

                    // If a write RPC mutated state, refresh daemon snapshot & notify remote clients
                    val notifyEvents = mutationNotifyEvents(method)
                    if (notifyEvents.isNotEmpty()) {
                        refreshSnapshotFromProvider()
                        for (ev in notifyEvents) {
                            sendNotify(webSocket, ev, JSONObject())
                        }
                    }
                } catch (t: Throwable) {
                    sendError(webSocket, id, -32603, t.message ?: "Headless RPC error")
                }
            }
        } catch (t: Throwable) {
            sendError(webSocket, id, -32603, t.message ?: "Daemon RPC error")
        }
    }

    private fun mutationNotifyEvents(method: String): List<String> = when (method) {
        "scripts.upsert", "scripts.delete" -> listOf("scripts.changed")
        "configs.upsert", "configs.delete", "configs.toggle", "frida.configure" -> listOf("configs.changed")
        "libs.upload", "libs.upsert", "libs.delete" -> listOf("libs.changed")
        "bundles.install", "bundles.toggle", "bundles.setOptions", "bundles.delete" -> listOf("bundles.changed")
        "backup.import" -> listOf("scripts.changed", "configs.changed")
        else -> emptyList()
    }

    private fun refreshSnapshotFromProvider() {
        try {
            val (fresh, err) = onHeadlessRpc("__snapshot__", JSONObject())
            if (err == null && fresh != null) {
                val cachedApps = snapshot?.optJSONArray("installedApps")
                if (cachedApps != null && !fresh.has("installedApps")) {
                    fresh.put("installedApps", cachedApps)
                }
                snapshot = fresh
            }
        } catch (_: Throwable) {}
    }
}
