package net.gokturka.xhermes.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.modules.core.DeviceEventManagerModule
import net.gokturka.xhermes.IShizukuLogCallback
import net.gokturka.xhermes.ShizukuManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages the UI-side live logcat subscription, generation-guarded lifecycle,
 * and 300-entry recent log ring buffer for [net.gokturka.xhermes.XHermesModule].
 */
class LiveLogStreamController(
    private val reactContext: ReactApplicationContext,
    private val shizukuProvider: () -> ShizukuManager,
    private val runIo: (Promise, String, () -> Unit) -> Unit,
) {
    companion object {
        private const val MAX_RECENT_LOGS = 300
    }

    private val logStreamLock = Any()
    private val logStreamRunning = AtomicBoolean(false)
    private val logStreamGen = AtomicInteger(0)
    private val logBufferLock = Any()
    private val recentLogs = ArrayDeque<JSONObject>(320)

    fun start(packageFilter: String?, promise: Promise) {
        val shizuku = shizukuProvider()
        if (!shizuku.isPermissionGranted()) {
            promise.reject(
                "SHIZUKU_PERMISSION_REQUIRED",
                "Shizuku / Sui permission is required for live log streaming.",
            )
            return
        }

        val myGen: Int
        synchronized(logStreamLock) {
            if (logStreamRunning.get()) {
                promise.resolve(true)
                return
            }
            logStreamRunning.set(true)
            myGen = logStreamGen.incrementAndGet()
        }

        val filterLower = (packageFilter ?: "").trim().lowercase(Locale.ROOT)
        runIo(promise, "LOG_START_ERROR") {
            val svc = shizuku.ensureServiceBound(4000L)
            if (svc == null) {
                synchronized(logStreamLock) {
                    if (logStreamGen.get() == myGen) logStreamRunning.set(false)
                }
                promise.reject("SHIZUKU_BIND_FAILED", "Failed to bind Shizuku / Sui service.")
                return@runIo
            }

            if (logStreamGen.get() != myGen || !logStreamRunning.get()) {
                promise.resolve(false)
                return@runIo
            }

            val callback = object : IShizukuLogCallback.Stub() {
                override fun onLogLine(line: String?) {
                    if (!logStreamRunning.get() || logStreamGen.get() != myGen ||
                        line.isNullOrBlank() || line.startsWith("---------")
                    ) {
                        return
                    }
                    val entry = LogcatParser.parseLine(line) ?: return
                    if (filterLower.isNotEmpty()) {
                        val combined = "${entry.optString("tag")} ${entry.optString("message")}".lowercase(Locale.ROOT)
                        if (!combined.contains(filterLower)) return
                    }
                    appendAndEmit(entry)
                }
            }

            val started = svc.startLogcat(callback)
            if (!started || logStreamGen.get() != myGen) {
                synchronized(logStreamLock) {
                    if (logStreamGen.get() == myGen) logStreamRunning.set(false)
                }
                if (!started) {
                    promise.reject("LOG_START_ERROR", "Failed to start Shizuku logcat.")
                } else {
                    promise.resolve(false)
                }
                return@runIo
            }

            val uid = try { svc.uid } catch (_: Throwable) { -1 }
            val initEntry = JSONObject().apply {
                put("timestamp", SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date()))
                put("ts", System.currentTimeMillis())
                put("pid", android.os.Process.myPid())
                put("level", "info")
                put("tag", "XHermes")
                put("category", "xhermes")
                put("message", "Live logcat stream started (Shizuku/Sui UID=$uid)")
            }
            appendAndEmit(initEntry)
            promise.resolve(true)
        }
    }

    fun stop(promise: Promise) {
        stopInternal()
        promise.resolve(true)
    }

    /**
     * Synchronizes UI log-stream state with the persistent Shizuku/Sui AIDL daemon.
     * If logcat was already started remotely (e.g. via Web Studio while Android UI was closed),
     * re-attaches the UI callback to the running stream without restarting logcat.
     */
    fun syncWithDaemon(promise: Promise) {
        runIo(promise, "LOG_SYNC_ERROR") {
            val shizuku = shizukuProvider()
            if (!shizuku.isPermissionGranted() || !shizuku.isServiceAlive()) {
                synchronized(logStreamLock) {
                    logStreamRunning.set(false)
                }
                promise.resolve(false)
                return@runIo
            }
            val svc = shizuku.ensureServiceBound(1500L)
            if (svc == null) {
                promise.resolve(logStreamRunning.get())
                return@runIo
            }
            val daemonRunning = try { svc.isLogcatRunning } catch (_: Throwable) { false }
            if (!daemonRunning) {
                synchronized(logStreamLock) {
                    logStreamGen.incrementAndGet()
                    logStreamRunning.set(false)
                }
                promise.resolve(false)
                return@runIo
            }

            // Daemon is already streaming logcat -> attach UI callback if not already attached
            val needAttach: Boolean
            val myGen: Int
            synchronized(logStreamLock) {
                needAttach = !logStreamRunning.get()
                if (needAttach) {
                    logStreamRunning.set(true)
                    myGen = logStreamGen.incrementAndGet()
                } else {
                    myGen = logStreamGen.get()
                }
            }
            if (needAttach) {
                val callback = object : IShizukuLogCallback.Stub() {
                    override fun onLogLine(line: String?) {
                        if (!logStreamRunning.get() || logStreamGen.get() != myGen ||
                            line.isNullOrBlank() || line.startsWith("---------")
                        ) {
                            return
                        }
                        val entry = LogcatParser.parseLine(line) ?: return
                        appendAndEmit(entry)
                    }
                }
                try {
                    svc.startLogcat(callback)
                } catch (_: Throwable) {}
            }
            promise.resolve(true)
        }
    }

    fun getRecent(limit: Int, promise: Promise) {
        runIo(promise, "LOGS_ERROR") {
            val safeLimit = if (limit <= 0) 100 else limit.coerceAtMost(MAX_RECENT_LOGS)
            val arr = JSONArray()
            synchronized(logBufferLock) {
                val list = recentLogs.toList()
                val start = (list.size - safeLimit).coerceAtLeast(0)
                for (i in start until list.size) {
                    arr.put(list[i])
                }
            }
            val shizuku = shizukuProvider()
            if (arr.length() == 0 && shizuku.isServiceAlive()) {
                val daemonJson = try {
                    shizuku.ensureServiceBound(500L)?.getRecentLogsJson(safeLimit)
                } catch (_: Throwable) {
                    null
                }
                if (!daemonJson.isNullOrBlank()) {
                    promise.resolve(daemonJson)
                    return@runIo
                }
            }
            promise.resolve(arr.toString())
        }
    }

    fun clear(promise: Promise) {
        synchronized(logBufferLock) { recentLogs.clear() }
        try {
            val shizuku = shizukuProvider()
            if (shizuku.isServiceAlive()) {
                shizuku.ensureServiceBound(300L)?.clearRecentLogs()
            }
        } catch (_: Throwable) {}
        promise.resolve(true)
    }

    fun onModuleInvalidate(keepDaemonAlive: Boolean) {
        if (!keepDaemonAlive) {
            stopInternal()
        } else {
            synchronized(logStreamLock) {
                logStreamGen.incrementAndGet()
                logStreamRunning.set(false)
            }
        }
    }

    private fun stopInternal() {
        synchronized(logStreamLock) {
            logStreamGen.incrementAndGet()
            logStreamRunning.set(false)
        }
        try {
            val shizuku = shizukuProvider()
            if (shizuku.isServiceAlive()) {
                shizuku.ensureServiceBound(300L)?.stopLogcat()
            }
        } catch (_: Throwable) {}
    }

    private fun appendAndEmit(entry: JSONObject) {
        synchronized(logBufferLock) {
            if (recentLogs.size >= MAX_RECENT_LOGS) recentLogs.removeFirst()
            recentLogs.addLast(entry)
        }
        try {
            if (!reactContext.hasActiveReactInstance()) return
            val map = Arguments.createMap().apply {
                putString("timestamp", entry.optString("timestamp"))
                putDouble("ts", entry.optDouble("ts", System.currentTimeMillis().toDouble()))
                putInt("pid", entry.optInt("pid", 0))
                putString("level", entry.optString("level", "info"))
                putString("tag", entry.optString("tag", "XHermes"))
                putString("category", entry.optString("category", "xhermes"))
                putString("message", entry.optString("message", ""))
            }
            reactContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesLogEntry", map)
        } catch (_: Throwable) {}
    }
}
