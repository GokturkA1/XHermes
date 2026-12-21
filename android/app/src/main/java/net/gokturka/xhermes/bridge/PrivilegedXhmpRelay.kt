package net.gokturka.xhermes.bridge

import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import net.gokturka.xhermes.IShizukuRemoteCallback
import net.gokturka.xhermes.util.TempDirUtil
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single-Owner native Kotlin XHMP v1 WebSocket client running permanently inside the privileged
 * Shizuku / Sui / Nightzuku AIDL daemon (`net.gokturka.xhermes:shizuku_daemon`).
 *
 * Zero-disconnect lifecycle:
 * - While AIDL Daemon mode is active, this client is the SOLE owner of the WebSocket connection.
 * - Closing or reopening XHermes UI NEVER closes the WebSocket (0ms disconnect!).
 * - When XHermes UI is attached (`remoteCallback != null`), RPCs are forwarded over AIDL
 *   (using ParcelFileDescriptor for payloads > 32KB to stay well below the 508KB oneway Binder buffer).
 * - When XHermes UI is closed (`remoteCallback == null`), read/list/status/logcat/restart/headless RPCs
 *   continue seamlessly from the daemon process!
 */
class PrivilegedXhmpRelay(
    private val getUid: () -> Int,
    private val getUptimeMs: () -> Long,
    private val onRestartPackage: (String) -> Pair<Boolean, Boolean>,
    private val onForceStopPackage: (String) -> Boolean,
    private val onStartLogStream: ((JSONObject) -> Unit) -> Boolean,
    private val onStopLogStream: () -> Unit,
    private val isLogStreaming: () -> Boolean,
    private val onGetRecentLogsJson: (Int) -> String,
    private val onHeadlessRpc: (String, JSONObject) -> Pair<JSONObject?, Pair<Int, String>?>,
) {
    private data class PendingUiRpc(
        val ws: WebSocket,
        val jsonRpcId: Any,
        val timeoutTask: ScheduledFuture<*>,
    )

    companion object {
        // Oneway Binder async buffer is ~508KB process-wide; switch to FD at 32K chars (~64KB UTF-16)
        private const val ONEWAY_FD_THRESHOLD_CHARS = 32_000
        private const val APPS_CACHE_TTL_MS = 60_000L
        private const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 30_000L
    }

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "XHermesDaemonXhmp").apply { isDaemon = true }
    }

    // Bounded pool prevents Binder thread-pool starvation during concurrent headless RPC & repl.eval calls
    private val headlessExecutor = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "XHermesHeadlessRpc").apply { isDaemon = true }
    }

    private val wsLock = Any()
    private val snapshotLock = Any()

    @Volatile
    private var snapshot: JSONObject? = null
    @Volatile
    private var installedAppsCachedAtMs: Long = 0L
    @Volatile
    private var uiFrozenUntilMs: Long = 0L
    private var lastEndpointKey: String = ""
    private var authFailed: Boolean = false
    private var backoffMs: Long = INITIAL_BACKOFF_MS
    @Volatile
    private var isShutdown: Boolean = false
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
    private var reconnectTask: ScheduledFuture<*>? = null

    private fun resolveTempDir(): File = TempDirUtil.resolveWritableTempDir()

    fun setRemoteCallback(cb: IShizukuRemoteCallback?) {
        remoteCallback = cb
        uiFrozenUntilMs = 0L
        if (cb != null) {
            try {
                cb.onConnectionStateChanged(connectionState, lastError)
            } catch (_: DeadObjectException) {
                remoteCallback = null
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
        synchronized(wsLock) {
            if (isShutdown) return
            val prev = ownerEnabled.getAndSet(enabled)
            if (enabled) {
                if (!prev || ws == null) {
                    backoffMs = INITIAL_BACKOFF_MS
                    connectIfReadyLocked()
                }
            } else {
                disconnectNowLocked("Daemon remote disabled")
            }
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
        uiFrozenUntilMs = 0L
        val parsed = try { JSONObject(json) } catch (_: Throwable) { return }
        synchronized(snapshotLock) {
            snapshot = parsed
            if (parsed.optJSONArray("installedApps")?.length() ?: 0 > 0) {
                installedAppsCachedAtMs = System.currentTimeMillis()
            }
        }
        synchronized(wsLock) {
            if (isShutdown) return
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
                disconnectNowLocked("Remote disabled in settings")
            } else if (nextKey != lastEndpointKey || ws == null) {
                val changed = lastEndpointKey.isNotEmpty() && nextKey != lastEndpointKey
                lastEndpointKey = nextKey
                if (changed && ws != null) {
                    disconnectNowLocked("Settings changed", keepOwnerFlag = true)
                }
                if (ws == null) {
                    backoffMs = INITIAL_BACKOFF_MS
                    connectIfReadyLocked()
                }
            }
        }
    }

    fun sendUiRpcResponse(reqId: String, resultJson: String?, errorCode: Int, errorMessage: String?) {
        uiFrozenUntilMs = 0L
        val pending = pendingUiRpcs.remove(reqId) ?: return
        try { pending.timeoutTask.cancel(false) } catch (_: Throwable) {}
        if (errorCode != 0 || !errorMessage.isNullOrEmpty()) {
            sendError(pending.ws, pending.jsonRpcId, if (errorCode != 0) errorCode else -32000, errorMessage ?: "RPC error")
        } else {
            val resVal: Any = try {
                if (resultJson.isNullOrBlank()) {
                    JSONObject()
                } else {
                    when (val parsed = JSONTokener(resultJson).nextValue()) {
                        is JSONObject -> parsed
                        is JSONArray -> JSONObject().apply { put("value", parsed) }
                        else -> JSONObject().apply { put("value", parsed) }
                    }
                }
            } catch (_: Throwable) {
                JSONObject().apply { put("value", resultJson ?: "") }
            }
            sendResult(pending.ws, pending.jsonRpcId, resVal as JSONObject)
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
        synchronized(wsLock) {
            isShutdown = true
            ownerEnabled.set(false)
            disconnectNowLocked("Daemon shutdown")
        }
        try { scheduler.shutdownNow() } catch (_: Throwable) {}
        try { headlessExecutor.shutdownNow() } catch (_: Throwable) {}
        try { httpClient.dispatcher.executorService.shutdown() } catch (_: Throwable) {}
        try { httpClient.connectionPool.evictAll() } catch (_: Throwable) {}
    }

    private fun setState(state: String, err: String? = null) {
        connectionState = state
        lastError = err
        val cb = remoteCallback ?: return
        try {
            cb.onConnectionStateChanged(state, err)
        } catch (_: DeadObjectException) {
            remoteCallback = null
        } catch (_: Throwable) {}
    }

    private fun cancelReconnectLocked() {
        try { reconnectTask?.cancel(false) } catch (_: Throwable) {}
        reconnectTask = null
    }

    private fun scheduleReconnectLocked() {
        if (isShutdown || !ownerEnabled.get() || authFailed || scheduler.isShutdown) return
        val snap = snapshot ?: return
        if (!snap.optBoolean("enabled", false)) return
        cancelReconnectLocked()
        val delayMs = backoffMs
        backoffMs = minOf(backoffMs * 2L, MAX_BACKOFF_MS)
        try {
            reconnectTask = scheduler.schedule({
                synchronized(wsLock) {
                    if (!isShutdown && ownerEnabled.get() && !authFailed && ws == null) {
                        connectIfReadyLocked()
                    }
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            reconnectTask = null
        }
    }

    private fun disconnectNowLocked(reason: String, keepOwnerFlag: Boolean = false) {
        if (!keepOwnerFlag) {
            cancelReconnectLocked()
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

    private fun normalizeDeviceWsUrl(raw: String): String? {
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

    private fun connectIfReadyLocked() {
        if (isShutdown || !ownerEnabled.get()) return
        val snap = snapshot ?: return
        if (!snap.optBoolean("enabled", false)) return
        val rawUrl = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        if (rawUrl.isEmpty() || token.isEmpty()) return

        cancelReconnectLocked()
        // Close any previous socket before opening a new one
        ws?.let { prev ->
            ws = null
            try { prev.close(1000, "Replacing connection") } catch (_: Throwable) {}
        }

        authFailed = false
        lastEndpointKey = buildEndpointKey(snap)
        setState("connecting", null)

        val wsUrl = normalizeDeviceWsUrl(rawUrl)
        if (wsUrl == null) {
            setState("error", "Invalid server URL")
            return
        }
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
                val shouldHello = synchronized(wsLock) {
                    !isShutdown && ownerEnabled.get() && ws === webSocket
                }
                if (!shouldHello) {
                    try { webSocket.close(1000, "Superseded") } catch (_: Throwable) {}
                    return
                }
                sendHello(webSocket, snap, token)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (isShutdown || !ownerEnabled.get() || ws !== webSocket) return
                handleMessage(webSocket, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                synchronized(wsLock) {
                    if (ws !== webSocket) return
                    ws = null
                    if (code == 4001) {
                        authFailed = true
                        setState("error", reason.ifBlank { "Unauthorized token (4001)" })
                    } else if (!authFailed) {
                        setState("disconnected", null)
                        scheduleReconnectLocked()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(wsLock) {
                    if (ws !== webSocket) return
                    ws = null
                    if (!authFailed) {
                        setState("error", t.message ?: "WebSocket connection failed")
                        scheduleReconnectLocked()
                    }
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
            put("appVersion", snap.optString("appVersion", net.gokturka.xhermes.BuildConfig.VERSION_NAME))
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
        try { webSocket.send(frame.toString()) } catch (_: Throwable) {}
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
        if (isShutdown || scheduler.isShutdown) return false
        if (System.currentTimeMillis() < uiFrozenUntilMs) return false
        val reqId = "rpc-${seq.getAndIncrement()}"
        val isHeavyUpload = method == "libs.upload" || method == "bundles.install" || method == "backup.import"
        val uiTimeoutMs = if (isHeavyUpload) 15_000L else 2_500L
        val timeoutTask = try {
            scheduler.schedule({
                val expired = pendingUiRpcs.remove(reqId)
                if (expired != null) {
                    // Android background app freezer / throttled JS thread: bypass UI briefly and serve headlessly
                    uiFrozenUntilMs = System.currentTimeMillis() + 15_000L
                    handleHeadlessOrCached(expired.ws, expired.jsonRpcId, method, params)
                }
            }, uiTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return false
        }

        pendingUiRpcs[reqId] = PendingUiRpc(webSocket, jsonRpcId, timeoutTask)
        val paramsStr = params.toString()
        return try {
            if (paramsStr.length > ONEWAY_FD_THRESHOLD_CHARS) {
                val tmp = File.createTempFile("xh_rpc_", ".json", resolveTempDir())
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
        } catch (e: DeadObjectException) {
            val removed = pendingUiRpcs.remove(reqId)
            try { removed?.timeoutTask?.cancel(false) } catch (_: Throwable) {}
            remoteCallback = null
            false
        } catch (_: Throwable) {
            // Local IOException or transient TransactionTooLargeException: fall back to headless RPC without detaching live UI
            val removed = pendingUiRpcs.remove(reqId)
            try { removed?.timeoutTask?.cancel(false) } catch (_: Throwable) {}
            false
        }
    }

    private fun handleMessage(webSocket: WebSocket, raw: String) {
        val msg = try { JSONObject(raw) } catch (_: Throwable) { return }

        // Handle response to our own session.hello
        val respId = msg.optString("id", "")
        if (respId.startsWith("daemon-hello-") && !msg.has("method")) {
            val errObj = msg.optJSONObject("error")
            synchronized(wsLock) {
                if (ws !== webSocket) return
                if (errObj != null) {
                    authFailed = true
                    setState("error", errObj.optString("message", "Authentication failed"))
                    try { webSocket.close(1000, "Auth error") } catch (_: Throwable) {}
                } else {
                    authFailed = false
                    backoffMs = INITIAL_BACKOFF_MS
                    setState("connected", null)
                }
            }
            return
        }

        val method = msg.optString("method", "")
        if (method.isEmpty()) return
        val id = msg.opt("id")
        if (id == null || id === JSONObject.NULL) return
        val params = msg.optJSONObject("params") ?: JSONObject()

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
                    headlessExecutor.execute {
                        try {
                            val (stopped, launched) = onRestartPackage(pkg)
                            sendResult(webSocket, id, JSONObject().apply {
                                put("ok", stopped || launched)
                                put("packageName", pkg)
                                put("usedRoot", getUid() == 0)
                                put("launched", launched)
                            })
                        } catch (t: Throwable) {
                            sendError(webSocket, id, -32603, t.message ?: "apps.restart failed")
                        }
                    }
                    return
                }
                "apps.forceStop" -> {
                    val pkg = params.optString("packageName", "").trim()
                    headlessExecutor.execute {
                        try {
                            val stopped = onForceStopPackage(pkg)
                            sendResult(webSocket, id, JSONObject().apply {
                                put("ok", stopped)
                                put("packageName", pkg)
                                put("usedRoot", getUid() == 0)
                            })
                        } catch (t: Throwable) {
                            sendError(webSocket, id, -32603, t.message ?: "apps.forceStop failed")
                        }
                    }
                    return
                }
                "logs.start" -> {
                    val filter = params.optString("packageFilter", "").trim().lowercase(Locale.ROOT)
                    val started = onStartLogStream { entry ->
                        if (filter.isEmpty() || entry.toString().lowercase(Locale.ROOT).contains(filter)) {
                            ws?.let { activeWs -> sendNotify(activeWs, "logs.entry", entry) }
                        }
                    }
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", started)
                        put("streaming", started)
                    })
                    sendNotify(webSocket, "logs.status", JSONObject().put("streaming", started))
                    return
                }
                "logs.stop" -> {
                    onStopLogStream()
                    sendResult(webSocket, id, JSONObject().apply {
                        put("ok", true)
                        put("streaming", false)
                    })
                    sendNotify(webSocket, "logs.status", JSONObject().put("streaming", false))
                    return
                }
                "logs.recent" -> {
                    val limit = params.optInt("limit", 100)
                    val arr = try { JSONArray(onGetRecentLogsJson(limit)) } catch (_: Throwable) { JSONArray() }
                    sendResult(webSocket, id, JSONObject().apply { put("logs", arr) })
                    return
                }
            }

            // repl.eval never touches React state; always run directly on headless native broker to avoid JS thread stalls
            if (method == "repl.eval") {
                handleHeadlessOrCached(webSocket, id, method, params)
                return
            }

            // When XHermes UI is attached and responsive, forward state/list/write RPCs to UI so state is never stale
            if (remoteCallback != null && forwardToUi(webSocket, id, method, params)) {
                return
            }

            handleHeadlessOrCached(webSocket, id, method, params)
        } catch (t: Throwable) {
            sendError(webSocket, id, -32603, t.message ?: "Daemon RPC error")
        }
    }

    private fun handleHeadlessOrCached(webSocket: WebSocket, id: Any, method: String, params: JSONObject) {
        try {
            // UI is closed or frozen in background: serve fast cached reads when fresh
            val snap = synchronized(snapshotLock) { snapshot } ?: JSONObject()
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
                    val forceRefresh = params.optBoolean("forceRefresh", false)
                    val cachedApps = snap.optJSONArray("installedApps")
                    val freshEnough = (System.currentTimeMillis() - installedAppsCachedAtMs) < APPS_CACHE_TTL_MS
                    if (!forceRefresh && freshEnough && cachedApps != null && cachedApps.length() > 0) {
                        sendResult(webSocket, id, JSONObject().apply { put("apps", cachedApps) })
                        return
                    }
                }
            }

            // Execute FULL XHMP v1 RPC headlessly via SettingsProvider.call() on bounded worker pool
            headlessExecutor.execute {
                try {
                    val (result, err) = onHeadlessRpc(method, params)
                    if (err != null) {
                        sendError(webSocket, id, err.first, err.second)
                        return@execute
                    }
                    val resObj = result ?: JSONObject()
                    if (method == "status.read") {
                        val existingFw = resObj.optString("frameworkInfo", "").trim()
                        if (existingFw.isEmpty()) {
                            resObj.put("frameworkInfo", "AIDL Daemon (UID ${getUid()}, headless)")
                        }
                        resObj.put("shizukuAvailable", true)
                        resObj.put("shizukuGranted", true)
                        resObj.put("shizukuMode", if (getUid() == 0) "root" else "shell")
                        resObj.put("daemonStandby", true)
                        resObj.put("uptimeMs", getUptimeMs())
                        resObj.put("logStreaming", isLogStreaming())
                    }
                    if (method == "apps.list") {
                        val apps = resObj.optJSONArray("apps")
                        if (apps != null && apps.length() > 0) {
                            synchronized(snapshotLock) {
                                val curSnap = snapshot
                                if (curSnap != null) {
                                    try {
                                        val nextSnap = JSONObject(curSnap.toString())
                                        nextSnap.put("installedApps", apps)
                                        snapshot = nextSnap
                                        installedAppsCachedAtMs = System.currentTimeMillis()
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                    sendResult(webSocket, id, resObj)

                    // If a write RPC mutated state, refresh daemon snapshot & notify remote clients on active socket
                    val notifyEvents = mutationNotifyEvents(method)
                    if (notifyEvents.isNotEmpty()) {
                        refreshSnapshotFromProvider()
                        val currentWs = ws ?: webSocket
                        for (ev in notifyEvents) {
                            sendNotify(currentWs, ev, JSONObject())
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
                synchronized(snapshotLock) {
                    val cachedApps = snapshot?.optJSONArray("installedApps")
                    if (cachedApps != null && !fresh.has("installedApps")) {
                        fresh.put("installedApps", cachedApps)
                    }
                    snapshot = fresh
                }
            }
        } catch (_: Throwable) {}
    }
}
