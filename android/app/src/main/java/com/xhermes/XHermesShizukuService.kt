package com.xhermes

import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import com.xhermes.bridge.LogcatParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Persistent Privileged Shizuku / Sui / Nightzuku UserService (`daemon = true`).
 * Runs in shell (UID 2000) or root (UID 0), survives XHermes UI closure,
 * bypasses Android Doze / FGS 6h timeout limits, and maintains an in-memory logcat ring buffer.
 */
@Keep
class XHermesShizukuService() : IXHermesShizukuService.Stub() {
    @Suppress("UNUSED_PARAMETER")
    @Keep
    constructor(context: Context) : this()

    private val startedAtMs = SystemClock.elapsedRealtime()
    private val logRunning = AtomicBoolean(false)
    @Volatile
    private var logProc: java.lang.Process? = null
    private var logThread: Thread? = null
    @Volatile
    private var activeCallback: IShizukuLogCallback? = null

    private val recentLogsLock = Any()
    private val recentLogs = ArrayDeque<JSONObject>(320)

    companion object {
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private const val MAX_RECENT_LOGS = 300
    }

    override fun destroy() {
        stopLogcat()
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun ping(): Boolean = true

    override fun getUptimeMs(): Long = SystemClock.elapsedRealtime() - startedAtMs

    override fun isLogcatRunning(): Boolean = logRunning.get()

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
        activeCallback = callback
        // If logcat is already running in daemon mode, simply attach the new callback without restarting process!
        if (logRunning.get() && logProc != null) {
            return true
        }
        stopLogcat()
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
                    }
                    val cb = activeCallback
                    if (cb != null) {
                        try {
                            cb.onLogLine(line)
                        } catch (_: Throwable) {
                            // UI process detached/died; keep collecting logs into daemon ring buffer!
                            activeCallback = null
                        }
                    }
                }
            } catch (e: Throwable) {
                try {
                    activeCallback?.onLogLine("00-00 00:00:00.000 0 0 E XHermes: Logcat error: ${e.message}")
                } catch (_: Throwable) {}
            } finally {
                try {
                    proc?.destroy()
                } catch (_: Throwable) {}
                if (logProc === proc) {
                    logProc = null
                }
                logRunning.set(false)
            }
        }
        t.isDaemon = true
        t.name = "XHermesShizukuLogcat"
        logThread = t
        t.start()
        return true
    }

    override fun stopLogcat() {
        logRunning.set(false)
        activeCallback = null
        try {
            logProc?.destroy()
        } catch (_: Throwable) {}
        logProc = null
        try {
            logThread?.interrupt()
        } catch (_: Throwable) {}
        logThread = null
    }
}
