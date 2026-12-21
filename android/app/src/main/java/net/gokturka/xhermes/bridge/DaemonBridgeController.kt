package net.gokturka.xhermes.bridge

import android.os.ParcelFileDescriptor
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.modules.core.DeviceEventManagerModule
import net.gokturka.xhermes.IShizukuRemoteCallback
import net.gokturka.xhermes.ShizukuManager
import net.gokturka.xhermes.XHermesDaemonService
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the privileged Shizuku/Sui AIDL daemon vs Foreground Service lifecycle
 * and forwards AIDL remote state / RPC events to React Native JS.
 */
class DaemonBridgeController(
    private val reactContext: ReactApplicationContext,
    private val shizukuProvider: () -> ShizukuManager,
    private val runIo: (Promise, String, () -> Unit) -> Unit,
) {
    private val daemonRemoteCallbackRegistered = AtomicBoolean(false)

    fun ensureRemoteCallbackRegistered() {
        if (!daemonRemoteCallbackRegistered.compareAndSet(false, true)) return
        val shizuku = shizukuProvider()
        shizuku.setRemoteCallback(object : IShizukuRemoteCallback.Stub() {
            override fun onConnectionStateChanged(state: String?, errorMessage: String?) {
                try {
                    if (!reactContext.hasActiveReactInstance()) return
                    val map = Arguments.createMap().apply {
                        putString("state", state ?: "disconnected")
                        if (errorMessage != null) putString("error", errorMessage) else putNull("error")
                    }
                    reactContext
                        .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                        .emit("XHermesDaemonRemoteState", map)
                } catch (_: Throwable) {}
            }

            override fun onRpcRequest(reqId: String?, method: String?, paramsJson: String?) {
                emitDaemonRpcToJs(reqId ?: return, method ?: return, paramsJson ?: "{}")
            }

            override fun onRpcRequestFd(reqId: String?, method: String?, paramsFd: ParcelFileDescriptor?) {
                if (reqId == null || method == null) {
                    try { paramsFd?.close() } catch (_: Throwable) {}
                    return
                }
                if (paramsFd == null) {
                    shizuku.sendDaemonRpcResponse(reqId, null, -32602, "Missing params file descriptor")
                    return
                }
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(paramsFd).use { input ->
                        val paramsJson = input.bufferedReader(Charsets.UTF_8).readText()
                        emitDaemonRpcToJs(reqId, method, paramsJson)
                    }
                } catch (e: Throwable) {
                    try { paramsFd.close() } catch (_: Throwable) {}
                    shizuku.sendDaemonRpcResponse(reqId, null, -32603, e.message ?: "Failed to read FD params")
                }
            }
        })
    }

    fun startWithMode(mode: String?, promise: Promise) {
        val normMode = (mode ?: "auto").trim().lowercase(Locale.ROOT)
        ensureRemoteCallbackRegistered()
        runIo(promise, "DAEMON_START_ERROR") {
            val shizuku = shizukuProvider()
            val usePrivileged = when (normMode) {
                "privileged" -> true
                "foreground" -> false
                else -> shizuku.isPermissionGranted()
            }
            if (usePrivileged) {
                val ok = shizuku.startPrivilegedDaemon()
                if (ok) {
                    try { XHermesDaemonService.stop(reactContext) } catch (_: Throwable) {}
                    promise.resolve(buildStatusJson().toString())
                    return@runIo
                } else if (normMode == "privileged") {
                    promise.reject("PRIVILEGED_DAEMON_FAILED", "Shizuku / Sui / Nightzuku AIDL daemon could not be started.")
                    return@runIo
                }
            }
            shizuku.keepDaemonAliveOnDestroy = false
            XHermesDaemonService.start(reactContext)
            promise.resolve(buildStatusJson().toString())
        }
    }

    fun stop(promise: Promise) {
        runIo(promise, "DAEMON_STOP_ERROR") {
            XHermesDaemonService.stop(reactContext)
            shizukuProvider().stopPrivilegedDaemon()
            promise.resolve(true)
        }
    }

    fun isRunning(): Boolean =
        XHermesDaemonService.isRunning || XHermesDaemonService.isStarting || shizukuProvider().isServiceAlive()

    fun buildStatusJson(): JSONObject {
        val shizuku = shizukuProvider()
        val privAlive = shizuku.isServiceAlive()
        val fgAlive = XHermesDaemonService.isRunning || XHermesDaemonService.isStarting
        val activeBackend = when {
            privAlive && shizuku.keepDaemonAliveOnDestroy -> "privileged"
            fgAlive -> "foreground"
            privAlive -> "privileged"
            else -> "stopped"
        }
        val shizukuStatus = shizuku.getStatusJson()
        return JSONObject().apply {
            put("running", privAlive || fgAlive)
            put("activeBackend", activeBackend)
            put("privilegedAlive", privAlive)
            put("foregroundAlive", fgAlive)
            put("uid", shizukuStatus.optInt("uid", -1))
            put("isSui", shizukuStatus.optBoolean("isSui", false))
            put("uptimeMs", shizukuStatus.optLong("daemonUptimeMs", 0L))
        }
    }

    fun invalidate() {
        daemonRemoteCallbackRegistered.set(false)
    }

    private fun emitDaemonRpcToJs(reqId: String, method: String, paramsJson: String) {
        val shizuku = shizukuProvider()
        try {
            if (!reactContext.hasActiveReactInstance()) {
                shizuku.sendDaemonRpcResponse(reqId, null, -32001, "React Native UI not active")
                return
            }
            val map = Arguments.createMap().apply {
                putString("reqId", reqId)
                putString("method", method)
                putString("paramsJson", paramsJson)
            }
            reactContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesDaemonRpcRequest", map)
        } catch (e: Throwable) {
            shizuku.sendDaemonRpcResponse(reqId, null, -32603, e.message ?: "UI emit error")
        }
    }
}
