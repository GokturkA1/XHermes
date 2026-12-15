package com.xhermes

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.sui.Sui
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Manages Shizuku / Sui / Nightzuku binder lifecycle, instant startup detection,
 * permission requests, and persistent AIDL UserService (`daemon = true`) binding.
 */
class ShizukuManager(
    private val context: Context,
    private val onStateChanged: (JSONObject) -> Unit
) {
    companion object {
        const val REQUEST_CODE_SHIZUKU = 9490
    }

    @Volatile
    private var binderAlive: Boolean = false
    @Volatile
    private var userService: IXHermesShizukuService? = null
    @Volatile
    private var pendingBindLatch: CountDownLatch? = null
    @Volatile
    var keepDaemonAliveOnDestroy: Boolean = true
    private val bindLock = Any()
    private val warmExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "XHermesShizukuWarm").apply { isDaemon = true }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, XHermesShizukuService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("shizuku_daemon")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .tag("xhermes_shizuku_daemon")
    }

    private val uiAliveToken = android.os.Binder()
    @Volatile
    private var lastRemoteSnapshotJson: String? = null
    @Volatile
    private var remoteCallback: IShizukuRemoteCallback? = null
    @Volatile
    private var desiredDaemonRemoteEnabled: Boolean = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val svc = if (service != null && service.pingBinder()) {
                IXHermesShizukuService.Stub.asInterface(service)
            } else {
                null
            }
            userService = svc
            if (svc != null) {
                warmExecutor.execute {
                    try {
                        svc.attachUiClient(uiAliveToken)
                        remoteCallback?.let { svc.registerRemoteCallback(it) }
                        pushSnapshotFdToService(svc)
                        if (desiredDaemonRemoteEnabled) {
                            svc.setDaemonRemoteEnabled(true)
                        }
                        svc.applyBackgroundExemptions(context.packageName)
                    } catch (_: Throwable) {}
                }
            }
            pendingBindLatch?.countDown()
            emitState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userService = null
            emitState()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderAlive = true
        emitState()
        prewarmIfGrantedAsync()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binderAlive = false
        userService = null
        emitState()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQUEST_CODE_SHIZUKU) {
            emitState()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                prewarmIfGrantedAsync()
            }
        }
    }

    init {
        try {
            Sui.init(context.packageName)
        } catch (_: Throwable) {}

        try {
            binderAlive = Shizuku.pingBinder()
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            if (binderAlive) {
                prewarmIfGrantedAsync()
            }
        } catch (_: Throwable) {}
    }

    private fun prewarmIfGrantedAsync() {
        warmExecutor.execute {
            try {
                if (isPermissionGranted() && !isServiceAlive()) {
                    ensureServiceBound(2500L)
                }
            } catch (_: Throwable) {}
        }
    }

    fun isAvailable(): Boolean {
        return try {
            val alive = Shizuku.pingBinder()
            binderAlive = alive
            alive
        } catch (_: Throwable) {
            false
        }
    }

    fun isServiceAlive(): Boolean {
        val svc = userService ?: return false
        return try {
            svc.asBinder().pingBinder() && svc.ping()
        } catch (_: Throwable) {
            userService = null
            false
        }
    }

    fun isPermissionGranted(): Boolean {
        if (!isAvailable()) return false
        return try {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun requestPermission(): Boolean {
        if (!isAvailable()) return false
        return try {
            if (Shizuku.isPreV11()) {
                false
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                emitState()
                prewarmIfGrantedAsync()
                true
            } else {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun getStatusJson(): JSONObject {
        val available = isAvailable()
        val granted = if (available) isPermissionGranted() else false
        val version = if (available) try { Shizuku.getVersion() } catch (_: Throwable) { -1 } else -1
        val uid = if (available) try { Shizuku.getUid() } catch (_: Throwable) { -1 } else -1
        val isSui = try { Sui.isSui() } catch (_: Throwable) { false }
        val shouldShowRationale = if (available && !granted) {
            try { Shizuku.shouldShowRequestPermissionRationale() } catch (_: Throwable) { false }
        } else {
            false
        }
        val serviceBound = isServiceAlive()
        val uptimeMs = if (serviceBound) {
            try { userService?.uptimeMs ?: 0L } catch (_: Throwable) { 0L }
        } else {
            0L
        }

        val mode = when {
            !available -> "unavailable"
            !granted -> "permission_required"
            isSui && uid == 0 -> "sui_root"
            isSui -> "sui"
            uid == 0 -> "shizuku_root"
            else -> "shizuku_adb"
        }

        return JSONObject().apply {
            put("available", available)
            put("granted", granted)
            put("shouldShowRationale", shouldShowRationale)
            put("version", version)
            put("uid", uid)
            put("isSui", isSui)
            put("serviceBound", serviceBound)
            put("daemonUptimeMs", uptimeMs)
            put("mode", mode)
        }
    }

    fun ensureServiceBound(timeoutMs: Long = 3000L): IXHermesShizukuService? {
        if (!isPermissionGranted()) return null
        if (isServiceAlive()) return userService

        val latch: CountDownLatch
        synchronized(bindLock) {
            if (isServiceAlive()) return userService
            latch = CountDownLatch(1)
            pendingBindLatch = latch
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (_: Throwable) {
                pendingBindLatch = null
                return null
            }
        }

        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}
        return if (isServiceAlive()) userService else null
    }

    private fun getSnapshotFile(): java.io.File {
        return java.io.File(context.filesDir, "xhermes_daemon_snapshot.json")
    }

    private fun pushSnapshotFdToService(svc: IXHermesShizukuService) {
        val file = getSnapshotFile()
        if (!file.exists() || file.length() == 0L) return
        try {
            android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                svc.updateRemoteSnapshotFd(pfd)
            }
        } catch (_: Throwable) {}
    }

    fun setRemoteCallback(cb: IShizukuRemoteCallback?) {
        remoteCallback = cb
        warmExecutor.execute {
            try {
                val svc = userService
                if (svc != null && svc.asBinder().pingBinder()) {
                    svc.registerRemoteCallback(cb)
                }
            } catch (_: Throwable) {}
        }
    }

    fun setDaemonRemoteEnabled(enabled: Boolean) {
        desiredDaemonRemoteEnabled = enabled
        warmExecutor.execute {
            try {
                val svc = if (enabled) ensureServiceBound(3000L) else userService
                if (svc != null && svc.asBinder().pingBinder()) {
                    pushSnapshotFdToService(svc)
                    svc.setDaemonRemoteEnabled(enabled)
                }
            } catch (_: Throwable) {}
        }
    }

    fun sendDaemonRpcResponse(reqId: String, resultJson: String?, errorCode: Int, errorMessage: String?) {
        warmExecutor.execute {
            try {
                val svc = userService
                if (svc != null && svc.asBinder().pingBinder()) {
                    if (resultJson != null && resultJson.length > 120_000) {
                        val tmp = java.io.File.createTempFile("xh_resp_", ".json", context.cacheDir)
                        try {
                            tmp.writeText(resultJson, Charsets.UTF_8)
                            android.os.ParcelFileDescriptor.open(
                                tmp,
                                android.os.ParcelFileDescriptor.MODE_READ_ONLY
                            ).use { pfd ->
                                svc.sendRpcResponseFd(reqId, pfd, errorCode, errorMessage)
                            }
                        } finally {
                            tmp.delete()
                        }
                    } else {
                        svc.sendRpcResponse(reqId, resultJson, errorCode, errorMessage)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    fun sendDaemonNotification(method: String, paramsJson: String?) {
        warmExecutor.execute {
            try {
                val svc = userService
                if (svc != null && svc.asBinder().pingBinder()) {
                    svc.sendRemoteNotification(method, paramsJson)
                }
            } catch (_: Throwable) {}
        }
    }

    fun getDaemonRemoteStateJson(): String {
        return try {
            val svc = userService
            if (svc != null && svc.asBinder().pingBinder()) {
                svc.remoteConnectionState ?: """{"state":"disconnected"}"""
            } else {
                """{"state":"disconnected"}"""
            }
        } catch (_: Throwable) {
            """{"state":"disconnected"}"""
        }
    }

    fun syncRemoteSnapshot(snapshotJson: String) {
        // Deduplicate so periodic 5s status polls never spam Binder transactions
        if (snapshotJson == lastRemoteSnapshotJson) return
        lastRemoteSnapshotJson = snapshotJson
        warmExecutor.execute {
            try {
                val file = getSnapshotFile()
                val tmp = java.io.File(context.filesDir, "xhermes_daemon_snapshot.json.tmp")
                tmp.writeText(snapshotJson, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                val svc = userService
                if (svc != null && svc.asBinder().pingBinder()) {
                    pushSnapshotFdToService(svc)
                }
            } catch (_: Throwable) {}
        }
    }

    fun startPrivilegedDaemon(): Boolean {
        val svc = ensureServiceBound(3500L) ?: return false
        keepDaemonAliveOnDestroy = true
        warmExecutor.execute {
            try {
                svc.attachUiClient(uiAliveToken)
                pushSnapshotFdToService(svc)
                svc.applyBackgroundExemptions(context.packageName)
            } catch (_: Throwable) {}
        }
        emitState()
        return try {
            svc.ping()
        } catch (_: Throwable) {
            false
        }
    }

    fun stopPrivilegedDaemon() {
        keepDaemonAliveOnDestroy = false
        try {
            userService?.stopLogcat()
        } catch (_: Throwable) {}
        try {
            if (isAvailable()) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        } catch (_: Throwable) {}
        try {
            userService?.destroy()
        } catch (_: Throwable) {}
        userService = null
        emitState()
    }

    fun unbindService(remove: Boolean = false) {
        if (remove) {
            try { userService?.stopLogcat() } catch (_: Throwable) {}
        }
        try {
            if (isAvailable()) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, remove)
            }
        } catch (_: Throwable) {}
        userService = null
    }

    fun destroy() {
        // Detach without killing the persistent privileged daemon if keepDaemonAliveOnDestroy is true
        unbindService(remove = !keepDaemonAliveOnDestroy)
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        } catch (_: Throwable) {}
        warmExecutor.shutdownNow()
    }

    private fun emitState() {
        try {
            onStateChanged(getStatusJson())
        } catch (_: Throwable) {}
    }
}
