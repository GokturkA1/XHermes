package net.gokturka.xhermes

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import net.gokturka.xhermes.bridge.ExternalProviderClient
import net.gokturka.xhermes.bridge.LogcatParser
import net.gokturka.xhermes.bridge.PrivilegedXhmpRelay
import net.gokturka.xhermes.util.TempDirUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Persistent Privileged Shizuku / Sui / Nightzuku UserService (`daemon = true`).
 * Runs in shell (UID 2000) or root (UID 0), survives XHermes UI closure,
 * applies Doze/AppOps background exemptions, maintains a live logcat ring buffer,
 * and seamlessly takes over the XHMP WebSocket connection via [PrivilegedXhmpRelay]
 * the instant XHermes UI is closed/killed.
 */
@Keep
class XHermesShizukuService() : IXHermesShizukuService.Stub() {
    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    private fun resolveTempDir(): File = TempDirUtil.resolveWritableTempDir()

    @Suppress("DEPRECATION")
    private fun callSettingsProviderRpc(method: String, params: JSONObject): Pair<JSONObject?, Pair<Int, String>?> {
        var reqPfd: ParcelFileDescriptor? = null
        return try {
            val extras = Bundle()
            val paramsStr = params.toString()
            if (paramsStr.length > 120_000) {
                val tmp = File.createTempFile("xh_hreq_", ".json", resolveTempDir())
                try {
                    tmp.writeText(paramsStr, Charsets.UTF_8)
                    reqPfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                } finally {
                    tmp.delete()
                }
                extras.putParcelable("params_fd", reqPfd)
            } else {
                extras.putString("params_json", paramsStr)
            }

            val userId = (Process.myUid() / 100_000).coerceAtLeast(0)
            val reply = ExternalProviderClient.call(
                authority = "net.gokturka.xhermes.provider",
                method = "xhermes_rpc",
                arg = method,
                extras = extras,
                userId = userId,
            ) ?: return Pair(null, Pair(-32603, "Empty response from SettingsProvider for '$method'"))

            val errCode = reply.getInt("error_code", 0)
            val errMsg = reply.getString("error_message")
            if (errCode != 0 || !errMsg.isNullOrEmpty()) {
                return Pair(null, Pair(if (errCode != 0) errCode else -32603, errMsg ?: "Headless RPC error"))
            }

            val resPfd = reply.getParcelable<ParcelFileDescriptor>("result_fd")
            val resJsonStr = if (resPfd != null) {
                ParcelFileDescriptor.AutoCloseInputStream(resPfd).use { input ->
                    input.bufferedReader(Charsets.UTF_8).readText()
                }
            } else {
                reply.getString("result_json") ?: "{}"
            }
            val resObj = if (resJsonStr.isBlank()) JSONObject() else JSONObject(resJsonStr)
            Pair(resObj, null)
        } catch (t: java.lang.reflect.InvocationTargetException) {
            val cause = t.targetException ?: t
            Pair(null, Pair(-32603, "Headless RPC '$method' failed: ${cause.message}"))
        } catch (t: Throwable) {
            Pair(null, Pair(-32603, "Headless RPC '$method' failed: ${t.message}"))
        } finally {
            try { reqPfd?.close() } catch (_: Throwable) {}
        }
    }

    private val startedAtMs = SystemClock.elapsedRealtime()
    private val logLock = Any()
    private val logRunning = AtomicBoolean(false)
    @Volatile
    private var logProc: java.lang.Process? = null
    @Volatile
    private var logThread: Thread? = null
    @Volatile
    private var activeCallback: IShizukuLogCallback? = null
    @Volatile
    private var relayLogSink: ((JSONObject) -> Unit)? = null

    private val recentLogsLock = Any()
    private val recentLogs = ArrayDeque<JSONObject>(320)

    private val uiLock = Any()
    private var currentUiToken: IBinder? = null
    private var currentUiDeathRecipient: IBinder.DeathRecipient? = null

    private val xhmpRelay: PrivilegedXhmpRelay = PrivilegedXhmpRelay(
        getUid = { Process.myUid() },
        getUptimeMs = { SystemClock.elapsedRealtime() - startedAtMs },
        onRestartPackage = { pkg ->
            val stopped = forceStopPackage(pkg)
            try { Thread.sleep(250) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            val launched = launchPackage(pkg)
            Pair(stopped, launched)
        },
        onForceStopPackage = { pkg -> forceStopPackage(pkg) },
        onStartLogStream = { sink ->
            relayLogSink = sink
            val started = startLogcatInternal()
            // Emit immediate confirmation & replay recent buffered entries so Web Studio sees logs instantly
            try {
                val initEntry = JSONObject().apply {
                    put("timestamp", java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date()))
                    put("ts", System.currentTimeMillis())
                    put("pid", Process.myPid())
                    put("level", "info")
                    put("tag", "XHermes")
                    put("category", "xhermes")
                    put("message", "Live logcat stream active (AIDL Daemon UID=${Process.myUid()})")
                }
                sink(initEntry)
                synchronized(recentLogsLock) {
                    val tail = recentLogs.toList().takeLast(30)
                    for (item in tail) {
                        sink(item)
                    }
                }
            } catch (_: Throwable) {}
            started
        },
        onStopLogStream = {
            synchronized(logLock) {
                relayLogSink = null
                if (activeCallback == null) {
                    stopLogcatProcessOnlyLocked()
                }
            }
        },
        isLogStreaming = { isLogcatRunning() },
        onGetRecentLogsJson = { limit -> getRecentLogsJson(limit) },
        onHeadlessRpc = { method, params -> callSettingsProviderRpc(method, params) },
    )

    companion object {
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private const val MAX_RECENT_LOGS = 300
        // Keep sync Binder reply safely below 1MB TransactionTooLargeException ceiling
        private const val MAX_RECENT_LOGS_BYTES = 240_000
    }

    override fun destroy() {
        xhmpRelay.shutdown()
        synchronized(logLock) {
            activeCallback = null
            relayLogSink = null
            stopLogcatProcessOnlyLocked()
        }
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun ping(): Boolean = true

    override fun getUptimeMs(): Long = SystemClock.elapsedRealtime() - startedAtMs

    override fun isLogcatRunning(): Boolean = logRunning.get()

    override fun attachUiClient(uiToken: IBinder?) {
        synchronized(uiLock) {
            val prevToken = currentUiToken
            val prevRecipient = currentUiDeathRecipient
            if (prevToken != null && prevRecipient != null) {
                try { prevToken.unlinkToDeath(prevRecipient, 0) } catch (_: Throwable) {}
            }
            currentUiToken = uiToken
            currentUiDeathRecipient = null

            if (uiToken != null) {
                val recipient = IBinder.DeathRecipient {
                    synchronized(uiLock) {
                        if (currentUiToken === uiToken) {
                            currentUiToken = null
                            currentUiDeathRecipient = null
                            // UI process closed/killed -> detach UI RPC callback; WebSocket stays 100% open!
                            xhmpRelay.setRemoteCallback(null)
                        }
                    }
                }
                try {
                    uiToken.linkToDeath(recipient, 0)
                    currentUiDeathRecipient = recipient
                } catch (_: Throwable) {
                    currentUiToken = null
                    currentUiDeathRecipient = null
                    xhmpRelay.setRemoteCallback(null)
                }
            }
        }
    }

    override fun registerRemoteCallback(callback: IShizukuRemoteCallback?) {
        xhmpRelay.setRemoteCallback(callback)
    }

    override fun sendRpcResponse(reqId: String?, resultJson: String?, errorCode: Int, errorMessage: String?) {
        if (reqId.isNullOrEmpty()) return
        xhmpRelay.sendUiRpcResponse(reqId, resultJson, errorCode, errorMessage)
    }

    override fun sendRpcResponseFd(reqId: String?, resultFd: ParcelFileDescriptor?, errorCode: Int, errorMessage: String?) {
        if (reqId.isNullOrEmpty()) {
            try { resultFd?.close() } catch (_: Throwable) {}
            return
        }
        if (resultFd == null) {
            xhmpRelay.sendUiRpcResponse(reqId, null, errorCode, errorMessage)
            return
        }
        try {
            ParcelFileDescriptor.AutoCloseInputStream(resultFd).use { input ->
                val json = input.bufferedReader(Charsets.UTF_8).readText()
                xhmpRelay.sendUiRpcResponse(reqId, json, errorCode, errorMessage)
            }
        } catch (e: Throwable) {
            try { resultFd.close() } catch (_: Throwable) {}
            xhmpRelay.sendUiRpcResponse(reqId, null, -32603, e.message ?: "Failed to read RPC response FD")
        }
    }

    override fun sendRemoteNotification(method: String?, paramsJson: String?) {
        if (method.isNullOrEmpty()) return
        xhmpRelay.sendNotification(method, paramsJson)
    }

    override fun setDaemonRemoteEnabled(enabled: Boolean) {
        xhmpRelay.setOwnerEnabled(enabled)
    }

    override fun getRemoteConnectionState(): String {
        return xhmpRelay.getConnectionStateJson()
    }

    override fun updateRemoteSnapshot(snapshotJson: String?) {
        xhmpRelay.updateSnapshot(snapshotJson)
    }

    override fun updateRemoteSnapshotFd(pfd: ParcelFileDescriptor?) {
        if (pfd == null) return
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val json = input.bufferedReader(Charsets.UTF_8).readText()
                xhmpRelay.updateSnapshot(json)
            }
        } catch (_: Throwable) {
            try { pfd.close() } catch (_: Throwable) {}
        }
    }

    private fun runShortCommand(cmd: Array<String>, timeoutSeconds: Long): Boolean {
        var proc: java.lang.Process? = null
        return try {
            val pb = ProcessBuilder(*cmd).redirectErrorStream(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                pb.redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
            }
            proc = pb.start()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                // Drain stream so child cannot block on full stdout/stderr pipe
                try {
                    proc.inputStream.use { input ->
                        val buf = ByteArray(1024)
                        while (input.read(buf) > 0) { /* discard */ }
                    }
                } catch (_: Throwable) {}
            }
            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Throwable) {
            try { proc?.destroyForcibly() } catch (_: Throwable) {}
            false
        } finally {
            try { proc?.inputStream?.close() } catch (_: Throwable) {}
            try { proc?.outputStream?.close() } catch (_: Throwable) {}
            try { proc?.errorStream?.close() } catch (_: Throwable) {}
        }
    }

    override fun applyBackgroundExemptions(packageName: String?) {
        val pkg = (packageName ?: "").trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) return
        val cmds = listOf(
            arrayOf("dumpsys", "deviceidle", "whitelist", "+$pkg"),
            arrayOf("cmd", "appops", "set", pkg, "RUN_IN_BACKGROUND", "allow"),
            arrayOf("cmd", "appops", "set", pkg, "RUN_ANY_IN_BACKGROUND", "allow"),
            arrayOf("am", "set-inactive", pkg, "false"),
        )
        for (cmd in cmds) {
            runShortCommand(cmd, 2L)
        }
    }

    override fun getRecentLogsJson(limit: Int): String {
        val cap = if (limit <= 0) 200 else minOf(limit, MAX_RECENT_LOGS)
        val snapshotList = synchronized(recentLogsLock) {
            val all = recentLogs.toList()
            val start = maxOf(0, all.size - cap)
            all.subList(start, all.size)
        }
        // Walk backwards to preserve newest logs while staying strictly within MAX_RECENT_LOGS_BYTES
        val selected = ArrayList<JSONObject>(snapshotList.size)
        var approxBytes = 2
        for (i in snapshotList.indices.reversed()) {
            val item = snapshotList[i]
            val itemBytes = item.toString().length + 2
            if (approxBytes + itemBytes > MAX_RECENT_LOGS_BYTES && selected.isNotEmpty()) break
            selected.add(item)
            approxBytes += itemBytes
        }
        val arr = JSONArray()
        for (i in selected.indices.reversed()) {
            arr.put(selected[i])
        }
        return arr.toString()
    }

    override fun clearRecentLogs() {
        synchronized(recentLogsLock) {
            recentLogs.clear()
        }
    }

    override fun forceStopPackage(packageName: String?): Boolean {
        val pkg = (packageName ?: "").trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) return false
        return runShortCommand(arrayOf("am", "force-stop", pkg), 4L)
    }

    override fun launchPackage(packageName: String?): Boolean {
        val pkg = (packageName ?: "").trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) return false
        return runShortCommand(
            arrayOf("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"),
            4L,
        )
    }

    override fun startLogcat(callback: IShizukuLogCallback?): Boolean {
        if (callback == null) return false
        val started: Boolean
        val wasRunning: Boolean
        synchronized(logLock) {
            wasRunning = logRunning.get() && logProc != null && logThread?.isAlive == true
            activeCallback = callback
            started = startLogcatInternal()
        }
        if (started && !wasRunning) {
            try {
                xhmpRelay.sendNotification("logs.status", """{"streaming":true}""")
            } catch (_: Throwable) {}
        }
        return started
    }

    private fun startLogcatInternal(): Boolean {
        synchronized(logLock) {
            if (logRunning.get() && logProc != null && logThread?.isAlive == true) {
                return true
            }
            stopLogcatProcessOnlyLocked()
            logRunning.set(true)
            val t = Thread {
                val me = Thread.currentThread()
                var proc: java.lang.Process? = null
                try {
                    val pb = ProcessBuilder(
                        "logcat",
                        "-v", "threadtime",
                        "-T", "80",
                        "-b", "main,crash",
                        "XHermes:V",
                        "XHermesFFI:V",
                        "XHermes-FFI:V",
                        "ReactNativeJS:V",
                        "Vector:V",
                        "LSPosed-Bridge:I",
                        "*:S"
                    )
                    pb.redirectErrorStream(true)
                    proc = pb.start()
                    synchronized(logLock) {
                        if (logThread !== me || !logRunning.get()) {
                            try { proc.destroyForcibly() } catch (_: Throwable) {}
                            return@Thread
                        }
                        logProc = proc
                    }
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (logRunning.get() && logThread === me) {
                            val line = reader.readLine() ?: break
                            val parsed = LogcatParser.parseLine(line)
                            if (parsed != null) {
                                synchronized(recentLogsLock) {
                                    recentLogs.addLast(parsed)
                                    while (recentLogs.size > MAX_RECENT_LOGS) {
                                        recentLogs.removeFirst()
                                    }
                                }
                                try {
                                    val sink = relayLogSink
                                    if (sink != null) {
                                        sink.invoke(parsed)
                                    } else if (activeCallback != null) {
                                        xhmpRelay.sendNotification("logs.entry", parsed.toString())
                                    }
                                } catch (_: Throwable) {}
                            }
                            val cb = activeCallback
                            if (cb != null) {
                                try {
                                    cb.onLogLine(line)
                                } catch (_: DeadObjectException) {
                                    activeCallback = null
                                } catch (_: Throwable) {
                                    // Transient oneway buffer pressure: drop line without detaching live UI
                                }
                            }
                        }
                    }
                } catch (e: Throwable) {
                    if (logRunning.get() && logThread === me) {
                        try {
                            activeCallback?.onLogLine("00-00 00:00:00.000 0 0 E XHermes: Logcat error: ${e.message}")
                        } catch (_: Throwable) {}
                    }
                } finally {
                    try { proc?.destroyForcibly() } catch (_: Throwable) {}
                    try { proc?.inputStream?.close() } catch (_: Throwable) {}
                    try { proc?.outputStream?.close() } catch (_: Throwable) {}
                    try { proc?.errorStream?.close() } catch (_: Throwable) {}
                    synchronized(logLock) {
                        if (logProc === proc) logProc = null
                        if (logThread === me) {
                            logThread = null
                            logRunning.set(false)
                        }
                    }
                }
            }
            t.isDaemon = true
            t.name = "XHermesShizukuLogcat"
            logThread = t
            t.start()
            return true
        }
    }

    private fun stopLogcatProcessOnlyLocked() {
        logRunning.set(false)
        try { logProc?.destroyForcibly() } catch (_: Throwable) {}
        logProc = null
        try { logThread?.interrupt() } catch (_: Throwable) {}
        logThread = null
    }

    override fun stopLogcat() {
        val wasRunning: Boolean
        synchronized(logLock) {
            wasRunning = logRunning.get()
            activeCallback = null
            relayLogSink = null
            stopLogcatProcessOnlyLocked()
        }
        if (wasRunning) {
            try {
                xhmpRelay.sendNotification("logs.status", """{"streaming":false}""")
            } catch (_: Throwable) {}
        }
    }
}
