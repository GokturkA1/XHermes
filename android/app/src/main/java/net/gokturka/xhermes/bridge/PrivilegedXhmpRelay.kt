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
    private val snapshotCache = DaemonSnapshotCache()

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

    fun updateSnapshot(json: String?) {
        if (json.isNullOrBlank()) return
        uiFrozenUntilMs = 0L
        val parsed = try { JSONObject(json) } catch (_: Throwable) { return }
        snapshotCache.update(parsed)
        synchronized(wsLock) {
            if (isShutdown) return
            val nextKey = snapshotCache.buildEndpointKey(parsed)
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
            XhmpFrameCodec.sendError(
                pending.ws,
                pending.jsonRpcId,
                if (errorCode != 0) errorCode else -32000,
                errorMessage ?: "RPC error",
            )
        } else {
            val resVal: JSONObject = try {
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
            XhmpFrameCodec.sendResult(pending.ws, pending.jsonRpcId, resVal)
        }
    }

    fun sendNotification(method: String, paramsJson: String?) {
        val activeWs = ws ?: return
        val params = try {
            if (paramsJson.isNullOrBlank()) JSONObject() else JSONObject(paramsJson)
        } catch (_: Throwable) {
            JSONObject()
        }
        XhmpFrameCodec.sendNotify(activeWs, method, params)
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
        val snap = snapshotCache.current() ?: return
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

    private fun connectIfReadyLocked() {
        if (isShutdown || !ownerEnabled.get()) return
        val snap = snapshotCache.current() ?: return
        if (!snap.optBoolean("enabled", false)) return
        val rawUrl = snap.optString("serverUrl", "").trim()
        val token = snap.optString("token", "").trim()
        if (rawUrl.isEmpty() || token.isEmpty()) return

        cancelReconnectLocked()
        ws?.let { prev ->
            ws = null
            try { prev.close(1000, "Replacing connection") } catch (_: Throwable) {}
        }

        authFailed = false
        lastEndpointKey = snapshotCache.buildEndpointKey(snap)
        setState("connecting", null)

        val wsUrl = XhmpFrameCodec.normalizeDeviceWsUrl(rawUrl)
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
                XhmpFrameCodec.sendHello(webSocket, "daemon-hello-${seq.getAndIncrement()}", snap, token)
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
        } catch (_: DeadObjectException) {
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
                    XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply {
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
                            XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply {
                                put("ok", stopped || launched)
                                put("packageName", pkg)
                                put("usedRoot", getUid() == 0)
                                put("launched", launched)
                            })
                        } catch (t: Throwable) {
                            XhmpFrameCodec.sendError(webSocket, id, -32603, t.message ?: "apps.restart failed")
                        }
                    }
                    return
                }
                "apps.forceStop" -> {
                    val pkg = params.optString("packageName", "").trim()
                    headlessExecutor.execute {
                        try {
                            val stopped = onForceStopPackage(pkg)
                            XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply {
                                put("ok", stopped)
                                put("packageName", pkg)
                                put("usedRoot", getUid() == 0)
                            })
                        } catch (t: Throwable) {
                            XhmpFrameCodec.sendError(webSocket, id, -32603, t.message ?: "apps.forceStop failed")
                        }
                    }
                    return
                }
                "logs.start" -> {
                    val filter = params.optString("packageFilter", "").trim().lowercase(Locale.ROOT)
                    val started = onStartLogStream { entry ->
                        if (filter.isEmpty() || entry.toString().lowercase(Locale.ROOT).contains(filter)) {
                            ws?.let { activeWs -> XhmpFrameCodec.sendNotify(activeWs, "logs.entry", entry) }
                        }
                    }
                    XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply {
                        put("ok", started)
                        put("streaming", started)
                    })
                    XhmpFrameCodec.sendNotify(webSocket, "logs.status", JSONObject().put("streaming", started))
                    return
                }
                "logs.stop" -> {
                    onStopLogStream()
                    XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply {
                        put("ok", true)
                        put("streaming", false)
                    })
                    XhmpFrameCodec.sendNotify(webSocket, "logs.status", JSONObject().put("streaming", false))
                    return
                }
                "logs.recent" -> {
                    val limit = params.optInt("limit", 100)
                    val arr = try { JSONArray(onGetRecentLogsJson(limit)) } catch (_: Throwable) { JSONArray() }
                    XhmpFrameCodec.sendResult(webSocket, id, JSONObject().apply { put("logs", arr) })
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
            XhmpFrameCodec.sendError(webSocket, id, -32603, t.message ?: "Daemon RPC error")
        }
    }

    private fun handleHeadlessOrCached(webSocket: WebSocket, id: Any, method: String, params: JSONObject) {
        try {
            // UI is closed or frozen in background: serve fast cached reads when fresh
            val cached = snapshotCache.tryServeCachedRead(method, params)
            if (cached != null) {
                XhmpFrameCodec.sendResult(webSocket, id, cached)
                return
            }

            // Execute FULL XHMP v1 RPC headlessly via SettingsProvider.call() on bounded worker pool
            headlessExecutor.execute {
                try {
                    val (result, err) = onHeadlessRpc(method, params)
                    if (err != null) {
                        XhmpFrameCodec.sendError(webSocket, id, err.first, err.second)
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
                            snapshotCache.updateAppsCache(apps)
                        }
                    }
                    XhmpFrameCodec.sendResult(webSocket, id, resObj)

                    // If a write RPC mutated state, refresh daemon snapshot & notify remote clients on active socket
                    val notifyEvents = XhmpFrameCodec.mutationNotifyEvents(method)
                    if (notifyEvents.isNotEmpty()) {
                        refreshSnapshotFromProvider()
                        val currentWs = ws ?: webSocket
                        for (ev in notifyEvents) {
                            XhmpFrameCodec.sendNotify(currentWs, ev, JSONObject())
                        }
                    }
                } catch (t: Throwable) {
                    XhmpFrameCodec.sendError(webSocket, id, -32603, t.message ?: "Headless RPC error")
                }
            }
        } catch (t: Throwable) {
            XhmpFrameCodec.sendError(webSocket, id, -32603, t.message ?: "Daemon RPC error")
        }
    }

    private fun refreshSnapshotFromProvider() {
        try {
            val (fresh, err) = onHeadlessRpc("__snapshot__", JSONObject())
            if (err == null && fresh != null) {
                snapshotCache.mergeFreshSnapshot(fresh)
            }
        } catch (_: Throwable) {}
    }
}
