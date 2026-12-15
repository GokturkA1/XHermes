package com.xhermes

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import com.xhermes.bridge.ExternalProviderClient
import com.xhermes.bridge.LogcatParser
import com.xhermes.bridge.PrivilegedXhmpRelay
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
    @Volatile
    private var serviceContext: Context? = null

    @Keep
    constructor(context: Context) : this() {
        this.serviceContext = context
    }

    private fun resolveContext(): Context? {
        serviceContext?.let { return it }
        return try {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
            val sysCtx = atClass.getMethod("getSystemContext").invoke(currentAt) as? Context
            if (sysCtx != null) serviceContext = sysCtx
            sysCtx
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun callSettingsProviderRpc(method: String, params: JSONObject): Pair<JSONObject?, Pair<Int, String>?> {
        var reqPfd: ParcelFileDescriptor? = null
        return try {
            val extras = Bundle()
            val paramsStr = params.toString()
            if (paramsStr.length > 120_000) {
                val tmp = File.createTempFile("xh_hreq_", ".json")
                tmp.writeText(paramsStr, Charsets.UTF_8)
                reqPfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                tmp.delete()
                extras.putParcelable("params_fd", reqPfd)
            } else {
                extras.putString("params_json", paramsStr)
            }

            val reply = ExternalProviderClient.call(
                authority = "com.xhermes.provider",
                method = "xhermes_rpc",
                arg = method,
                extras = extras,
                userId = 0,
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
    private val logRunning = AtomicBoolean(false)
    @Volatile
    private var logProc: java.lang.Process? = null
    private var logThread: Thread? = null
    @Volatile
    private var activeCallback: IShizukuLogCallback? = null
    @Volatile
    private var relayLogSink: ((JSONObject) -> Unit)? = null

    private val recentLogsLock = Any()
    private val recentLogs = ArrayDeque<JSONObject>(320)

    @Volatile
    private var currentUiToken: IBinder? = null
    private val uiDeathRecipient = IBinder.DeathRecipient {
        currentUiToken = null
        // UI process closed/killed -> detach UI RPC callback; WebSocket stays 100% open with 0ms disconnect!
        xhmpRelay.setRemoteCallback(null)
    }

    private val xhmpRelay: PrivilegedXhmpRelay = PrivilegedXhmpRelay(
        getUid = { Process.myUid() },
        getUptimeMs = { SystemClock.elapsedRealtime() - startedAtMs },
        onRestartPackage = { pkg ->
            val stopped = forceStopPackage(pkg)
            try { Thread.sleep(250) } catch (_: InterruptedException) {}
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
            relayLogSink = null
            if (activeCallback == null) stopLogcat()
        },
        onGetRecentLogsJson = { limit -> getRecentLogsJson(limit) },
        onHeadlessRpc = { method, params -> callSettingsProviderRpc(method, params) },
    )

    companion object {
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private const val MAX_RECENT_LOGS = 300
    }

    override fun destroy() {
        xhmpRelay.shutdown()
        stopLogcat()
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun ping(): Boolean = true

    override fun getUptimeMs(): Long = SystemClock.elapsedRealtime() - startedAtMs

    override fun isLogcatRunning(): Boolean = logRunning.get()

    override fun attachUiClient(uiToken: IBinder?) {
        val prev = currentUiToken
        if (prev != null && prev !== uiToken) {
            try { prev.unlinkToDeath(uiDeathRecipient, 0) } catch (_: Throwable) {}
        }
        currentUiToken = uiToken
        if (uiToken != null) {
            try {
                uiToken.linkToDeath(uiDeathRecipient, 0)
            } catch (_: Throwable) {
                currentUiToken = null
                xhmpRelay.setRemoteCallback(null)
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

    override fun sendRpcResponseFd(reqId: String?, resultFd: android.os.ParcelFileDescriptor?, errorCode: Int, errorMessage: String?) {
        if (reqId.isNullOrEmpty()) {
            try { resultFd?.close() } catch (_: Throwable) {}
            return
        }
        if (resultFd == null) {
            xhmpRelay.sendUiRpcResponse(reqId, null, errorCode, errorMessage)
            return
        }
        try {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(resultFd).use { input ->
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

    override fun updateRemoteSnapshotFd(pfd: android.os.ParcelFileDescriptor?) {
        if (pfd == null) return
        try {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                val json = input.bufferedReader(Charsets.UTF_8).readText()
                xhmpRelay.updateSnapshot(json)
            }
        } catch (_: Throwable) {
            try { pfd.close() } catch (_: Throwable) {}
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
            try {
                val p = Runtime.getRuntime().exec(cmd)
                p.waitFor(2, TimeUnit.SECONDS)
                p.destroy()
            } catch (_: Throwable) {}
        }
    }

    override fun getRecentLogsJson(limit: Int): String {
        val cap = if (limit <= 0) 200 else minOf(limit, MAX_RECENT_LOGS)
        val arr = JSONArray()
        synchronized(recentLogsLock) {
            val all = recentLogs.toList()
            val start = maxOf(0, all.size - cap)
            for (i in start until all.size) {
                arr.put(all[i])
            }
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
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("am", "force-stop", pkg))
            val finished = proc.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroy()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    override fun launchPackage(packageName: String?): Boolean {
        val pkg = (packageName ?: "").trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) return false
        return try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1")
            )
            val finished = proc.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroy()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    override fun startLogcat(callback: IShizukuLogCallback?): Boolean {
        if (callback == null) return false
        activeCallback = callback
        return startLogcatInternal()
    }

    private fun startLogcatInternal(): Boolean {
        if (logRunning.get() && logProc != null) {
            return true
        }
        stopLogcatProcessOnly()
        logRunning.set(true)
        val t = Thread {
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
                logProc = proc
                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                while (logRunning.get()) {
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
                            relayLogSink?.invoke(parsed)
                        } catch (_: Throwable) {}
                    }
                    val cb = activeCallback
                    if (cb != null) {
                        try {
                            cb.onLogLine(line)
                        } catch (_: Throwable) {
                            activeCallback = null
                        }
                    }
                }
            } catch (e: Throwable) {
                try {
                    activeCallback?.onLogLine("00-00 00:00:00.000 0 0 E XHermes: Logcat error: ${e.message}")
                } catch (_: Throwable) {}
            } finally {
                try { proc?.destroy() } catch (_: Throwable) {}
                if (logProc === proc) logProc = null
                logRunning.set(false)
            }
        }
        t.isDaemon = true
        t.name = "XHermesShizukuLogcat"
        logThread = t
        t.start()
        return true
    }

    private fun stopLogcatProcessOnly() {
        logRunning.set(false)
        try { logProc?.destroy() } catch (_: Throwable) {}
        logProc = null
        try { logThread?.interrupt() } catch (_: Throwable) {}
        logThread = null
    }

    override fun stopLogcat() {
        activeCallback = null
        relayLogSink = null
        stopLogcatProcessOnly()
    }
}
