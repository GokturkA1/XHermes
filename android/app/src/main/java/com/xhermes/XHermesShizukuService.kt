package com.xhermes

import android.content.Context
import android.os.Process
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Privileged Shizuku / Sui UserService running in shell (UID 2000) or root (UID 0).
 * Replaces direct `su` invocations for force-stopping packages and streaming logcat.
 */
@Keep
class XHermesShizukuService() : IXHermesShizukuService.Stub() {
    @Suppress("UNUSED_PARAMETER")
    @Keep
    constructor(context: Context) : this()

    private val logRunning = AtomicBoolean(false)
    @Volatile
    private var logProc: java.lang.Process? = null
    private var logThread: Thread? = null

    companion object {
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }

    override fun destroy() {
        stopLogcat()
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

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
                    try {
                        callback.onLogLine(line)
                    } catch (_: Throwable) {
                        break
                    }
                }
            } catch (e: Throwable) {
                try {
                    callback.onLogLine("00-00 00:00:00.000 0 0 E XHermes: Logcat hatası: ${e.message}")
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
