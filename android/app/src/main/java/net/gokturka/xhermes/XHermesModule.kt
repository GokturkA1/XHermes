package net.gokturka.xhermes

import android.content.Context
import android.content.Intent
import android.os.Build
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import net.gokturka.xhermes.bridge.ActivityPickerCoordinator
import net.gokturka.xhermes.bridge.DaemonBridgeController
import net.gokturka.xhermes.bridge.FridaGadgetDownloader
import net.gokturka.xhermes.bridge.InstalledAppsHelper
import net.gokturka.xhermes.bridge.LiveLogStreamController
import net.gokturka.xhermes.util.AtomicFileUtil
import net.gokturka.xhermes.util.LibraryStorageUtil
import net.gokturka.xhermes.util.ModuleStatusHelper
import net.gokturka.xhermes.util.XposedRemoteStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class XHermesModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    private val ioExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "XHermesModuleIO").apply { isDaemon = true }
    }

    private val shizukuManager: ShizukuManager by lazy {
        ShizukuManager(reactApplicationContext) { statusJson ->
            emitShizukuState(statusJson)
        }
    }

    private val pickerCoordinator = ActivityPickerCoordinator(reactApplicationContext, ::runIo)
    private val logStreamController = LiveLogStreamController(reactApplicationContext, { shizukuManager }, ::runIo)
    private val daemonController = DaemonBridgeController(reactApplicationContext, { shizukuManager }, ::runIo)

    companion object {
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }

    init {
        daemonController.ensureRemoteCallbackRegistered()
        reactContext.addActivityEventListener(pickerCoordinator.activityEventListener)
    }

    private fun runIo(promise: Promise, errorCode: String, block: () -> Unit) {
        try {
            ioExecutor.execute {
                try {
                    block()
                } catch (e: Exception) {
                    promise.reject(errorCode, e.message ?: errorCode, e)
                } catch (t: Throwable) {
                    promise.reject(errorCode, t.message ?: errorCode)
                }
            }
        } catch (t: Throwable) {
            promise.reject(errorCode, t.message ?: "Executor unavailable")
        }
    }

    override fun getName(): String = "XHermesModule"

    override fun getConstants(): Map<String, Any> = mapOf(
        "IS_FDROID" to BuildConfig.IS_FDROID,
    )

    @ReactMethod
    fun saveConfigs(configsJson: String, promise: Promise) {
        try {
            synchronized(SettingsProvider.CONFIGS_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
                prefs.edit().putString("configs_json", configsJson).commit()
            }
            XposedRemoteStore.syncConfigsAsync(reactApplicationContext, configsJson)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("SAVE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getConfigs(promise: Promise) {
        try {
            val configsJson = synchronized(SettingsProvider.CONFIGS_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
                prefs.getString("configs_json", "[]") ?: "[]"
            }
            promise.resolve(configsJson)
        } catch (e: Exception) {
            promise.reject("GET_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getInstalledApps(promise: Promise) {
        runIo(promise, "GET_APPS_ERROR") {
            promise.resolve(InstalledAppsHelper.listInstalledAppsJson(reactApplicationContext))
        }
    }

    @ReactMethod
    fun isModuleActive(promise: Promise) {
        try {
            promise.resolve(ModuleStatusHelper.isModuleActive(reactApplicationContext, checkManagerPackages = true))
        } catch (_: Exception) {
            promise.resolve(false)
        }
    }

    @ReactMethod
    fun getModuleStatusDetail(promise: Promise) {
        try {
            val result = JSONObject()
            when {
                ModuleStatus.isSelfHooked() -> {
                    result.put("active", true)
                    result.put("method", "self-scope")
                    result.put("frameworkInfo", ModuleStatus.getFrameworkInfo().ifBlank { XposedRemoteStore.getFrameworkLabel() ?: "Vector / libxposed" })
                }
                XposedRemoteStore.isServiceBound() -> {
                    result.put("active", true)
                    result.put("method", "self-scope")
                    result.put("frameworkInfo", XposedRemoteStore.getFrameworkLabel() ?: "Vector / libxposed")
                }
                ModuleStatusHelper.isEnvironmentDetected(reactApplicationContext) -> {
                    result.put("active", true)
                    result.put("method", "fallback-env")
                    result.put("frameworkInfo", "LSPosed / Zygisk (Fallback)")
                }
                ModuleStatusHelper.isHookedFlagActive(reactApplicationContext) -> {
                    result.put("active", true)
                    result.put("method", "fallback-ipc")
                    result.put("frameworkInfo", "IPC / NPatch (Fallback)")
                }
                else -> {
                    result.put("active", false)
                    result.put("method", "inactive")
                    result.put("frameworkInfo", "Not detected")
                }
            }
            promise.resolve(result.toString())
        } catch (_: Exception) {
            promise.resolve("""{"active":false,"method":"error","frameworkInfo":""}""")
        }
    }

    @ReactMethod
    fun getAppVersion(promise: Promise) {
        try {
            val pm = reactApplicationContext.packageManager
            val pkgInfo = pm.getPackageInfo(reactApplicationContext.packageName, 0)
            val versionName = pkgInfo.versionName ?: "1.0.0"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val obj = JSONObject().apply {
                put("versionName", versionName)
                put("versionCode", versionCode)
                put("baseVersion", BuildConfig.XHERMES_BASE_VERSION)
                put("channel", BuildConfig.XHERMES_BUILD_CHANNEL)
                put("commitSha", BuildConfig.XHERMES_GIT_SHA)
                put("branch", BuildConfig.XHERMES_GIT_BRANCH)
                put("buildNumber", BuildConfig.XHERMES_BUILD_NUMBER)
                put("buildTime", BuildConfig.XHERMES_BUILD_TIME)
                put("builtAbis", BuildConfig.XHERMES_BUILT_ABIS)
            }
            promise.resolve(obj.toString())
        } catch (e: Exception) {
            promise.reject("VERSION_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getDeviceAbi(promise: Promise) {
        try {
            val abis = Build.SUPPORTED_ABIS ?: emptyArray()
            val obj = JSONObject().apply {
                put("primary", abis.firstOrNull() ?: "arm64-v8a")
                put("supported", JSONArray(abis.toList()))
            }
            promise.resolve(obj.toString())
        } catch (e: Exception) {
            promise.reject("ABI_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun saveDynamicLibrary(fileName: String, base64Data: String, promise: Promise) {
        runIo(promise, "SAVE_LIB_ERROR") {
            val safeName = try {
                LibraryStorageUtil.sanitizeSingleFileName(fileName)
            } catch (e: IllegalArgumentException) {
                promise.reject("INVALID_NAME", e.message ?: "Invalid library filename")
                return@runIo
            }
            val libsDir = File(reactApplicationContext.filesDir, "xhermes_libs")
            if (!libsDir.exists()) libsDir.mkdirs()

            val bytes = try {
                LibraryStorageUtil.decodeBase64Bounded(base64Data, LibraryStorageUtil.MAX_LIB_BYTES, "Library binary")
            } catch (e: IllegalArgumentException) {
                promise.reject("INVALID_LIB", e.message)
                return@runIo
            }
            if (!LibraryStorageUtil.isElfHeader(bytes)) {
                promise.reject("INVALID_LIB", "File is not a valid ELF (.so) binary")
                return@runIo
            }

            val outFile = File(libsDir, safeName)
            AtomicFileUtil.writeBytes(outFile, bytes, prefix = "xh_lib_")

            val res = JSONObject().apply {
                put("fileName", safeName)
                put("sizeBytes", bytes.size)
                put("sha256", LibraryStorageUtil.sha256Hex(bytes))
                put("path", outFile.absolutePath)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun setAppLanguage(language: String) {
        try {
            val normalized = language.trim().lowercase(Locale.ROOT)
            val prefs = reactApplicationContext.getSharedPreferences(
                "net.gokturka.xhermes_preferences",
                Context.MODE_PRIVATE,
            )
            prefs.edit().putString("app_language", normalized).apply()
            if (XHermesDaemonService.isRunning) {
                XHermesDaemonService.refreshLocale(reactApplicationContext)
            }
        } catch (_: Throwable) {}
    }

    @ReactMethod
    fun forceStopPackage(packageName: String, promise: Promise) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) {
            promise.reject("INVALID_PACKAGE", "Invalid package name: $pkg")
            return
        }
        if (!shizukuManager.isPermissionGranted()) {
            promise.reject("SHIZUKU_PERMISSION_REQUIRED", "Shizuku / Sui permission is required.")
            return
        }
        runIo(promise, "FORCE_STOP_ERROR") {
            val svc = shizukuManager.ensureServiceBound(4000L)
            if (svc == null) {
                promise.reject("SHIZUKU_BIND_FAILED", "Failed to bind Shizuku / Sui service.")
                return@runIo
            }
            val stopped = try { svc.forceStopPackage(pkg) } catch (_: Throwable) { false }
            val res = JSONObject().apply {
                put("ok", stopped)
                put("packageName", pkg)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun pickAndImportDynamicLibrary(customName: String, promise: Promise) =
        pickerCoordinator.launchPickLibrary(customName, promise)

    @ReactMethod
    fun listLibrarySymbols(fileName: String, promise: Promise) {
        runIo(promise, "SYMBOL_PARSE_ERROR") {
            val libFile = try {
                LibraryStorageUtil.resolveSafeLibFile(reactApplicationContext, fileName)
            } catch (e: Exception) {
                promise.reject("INVALID_PATH", e.message ?: "Invalid library path: $fileName")
                return@runIo
            }
            if (!libFile.exists() || !libFile.isFile) {
                promise.reject("NOT_FOUND", "Library file not found: $fileName")
                return@runIo
            }
            val parsed = ElfSymbolParser.parseExportedSymbols(libFile)
            val res = JSONObject().apply {
                put("functions", JSONArray(parsed.functions))
                put("objects", JSONArray(parsed.objects))
                put("other", JSONArray(parsed.other))
                put("total", parsed.functions.size + parsed.objects.size + parsed.other.size)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun pickAndInstallBundle(promise: Promise) =
        pickerCoordinator.launchPickBundle(promise)

    @ReactMethod
    fun installBundleFromBase64(base64Data: String, promise: Promise) {
        runIo(promise, "BUNDLE_INSTALL_ERROR") {
            try {
                val bytes = LibraryStorageUtil.decodeBase64Bounded(
                    base64Data,
                    LibraryStorageUtil.MAX_BUNDLE_ZIP_BYTES,
                    "Bundle archive",
                )
                val installed = BundlePackageManager.installFromBytes(reactApplicationContext, bytes)
                promise.resolve(installed.toString())
            } catch (e: BundleValidationException) {
                promise.reject("INVALID_BUNDLE", e.message, e)
            }
        }
    }

    @ReactMethod
    fun deleteBundleFiles(bundleId: String, promise: Promise) {
        try {
            BundlePackageManager.deleteBundleFiles(reactApplicationContext, bundleId)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DELETE_BUNDLE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun deleteDynamicLibraryFile(fileName: String, promise: Promise) {
        try {
            val target = try {
                LibraryStorageUtil.resolveSafeLibFile(reactApplicationContext, fileName)
            } catch (_: Exception) {
                promise.resolve(false)
                return
            }
            if (target.exists() && target.isFile) {
                target.delete()
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DELETE_LIB_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getHookedPackages(promise: Promise) {
        try {
            promise.resolve(ModuleStatusHelper.getActiveHookedPackagesJson(reactApplicationContext).toString())
        } catch (_: Exception) {
            promise.resolve("[]")
        }
    }

    @ReactMethod
    fun clearHookedStatus(promise: Promise) {
        try {
            synchronized(SettingsProvider.HOOKED_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
                val wasActive = prefs.getBoolean("module_active", false)
                val isEnvActive = ModuleStatusHelper.isEnvironmentDetected(reactApplicationContext) || wasActive
                val editor = prefs.edit()
                editor.remove("hooked_packages")
                for (key in prefs.all.keys) {
                    if (key.startsWith("ts_")) editor.remove(key)
                }
                editor.putBoolean("module_active", isEnvActive)
                editor.commit()
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("CLEAR_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun addListener(@Suppress("UNUSED_PARAMETER") eventName: String) {
        // Required for React Native NativeEventEmitter
    }

    @ReactMethod
    fun removeListeners(@Suppress("UNUSED_PARAMETER") count: Int) {
        // Required for React Native NativeEventEmitter
    }

    @ReactMethod
    fun startDaemonService(promise: Promise) = daemonController.startWithMode("auto", promise)

    @ReactMethod
    fun startDaemonServiceWithMode(mode: String?, promise: Promise) = daemonController.startWithMode(mode, promise)

    @ReactMethod
    fun stopDaemonService(promise: Promise) = daemonController.stop(promise)

    @ReactMethod
    fun isDaemonRunning(promise: Promise) {
        promise.resolve(daemonController.isRunning())
    }

    @ReactMethod
    fun getDaemonStatus(promise: Promise) {
        runIo(promise, "DAEMON_STATUS_ERROR") {
            promise.resolve(daemonController.buildStatusJson().toString())
        }
    }

    @ReactMethod
    fun syncRemoteSnapshotToDaemon(snapshotJson: String, promise: Promise) {
        try {
            daemonController.ensureRemoteCallbackRegistered()
            shizukuManager.syncRemoteSnapshot(snapshotJson)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_SNAPSHOT_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun setDaemonRemoteEnabled(enabled: Boolean, promise: Promise) {
        try {
            daemonController.ensureRemoteCallbackRegistered()
            shizukuManager.setDaemonRemoteEnabled(enabled)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_REMOTE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun sendDaemonRpcResponse(reqId: String, resultJson: String?, errorCode: Int, errorMessage: String?, promise: Promise) {
        try {
            shizukuManager.sendDaemonRpcResponse(reqId, resultJson, errorCode, errorMessage)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_RPC_RESP_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun sendDaemonNotification(method: String, paramsJson: String?, promise: Promise) {
        try {
            shizukuManager.sendDaemonNotification(method, paramsJson)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_NOTIFY_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getDaemonRemoteState(promise: Promise) {
        try {
            daemonController.ensureRemoteCallbackRegistered()
            promise.resolve(shizukuManager.getDaemonRemoteStateJson())
        } catch (_: Exception) {
            promise.resolve("""{"state":"disconnected"}""")
        }
    }

    @ReactMethod
    fun getShizukuStatus(promise: Promise) {
        runIo(promise, "SHIZUKU_STATUS_ERROR") {
            promise.resolve(shizukuManager.getStatusJson().toString())
        }
    }

    @ReactMethod
    fun requestShizukuPermission(promise: Promise) {
        try {
            if (!shizukuManager.isAvailable()) {
                promise.reject("SHIZUKU_UNAVAILABLE", "Shizuku or Sui service is not running.")
                return
            }
            promise.resolve(shizukuManager.requestPermission())
        } catch (e: Exception) {
            promise.reject("SHIZUKU_PERM_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun restartPackage(packageName: String, promise: Promise) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || !PKG_REGEX.matches(pkg)) {
            promise.reject("INVALID_PACKAGE", "Invalid package name: $pkg")
            return
        }
        if (!shizukuManager.isPermissionGranted()) {
            promise.reject(
                "SHIZUKU_PERMISSION_REQUIRED",
                "Shizuku / Sui permission is required to restart target apps.",
            )
            return
        }
        runIo(promise, "RESTART_ERROR") {
            val svc = shizukuManager.ensureServiceBound(4000L)
            if (svc == null) {
                promise.reject("SHIZUKU_BIND_FAILED", "Failed to bind Shizuku / Sui service.")
                return@runIo
            }
            val stopped = try { svc.forceStopPackage(pkg) } catch (_: Throwable) { false }
            try { Thread.sleep(300) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }

            var launched = false
            try {
                val launchIntent = reactApplicationContext.packageManager.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    reactApplicationContext.startActivity(launchIntent)
                    launched = true
                }
            } catch (_: Throwable) {}
            if (!launched) {
                launched = try { svc.launchPackage(pkg) } catch (_: Throwable) { false }
            }

            val svcUid = try { svc.uid } catch (_: Throwable) { -1 }
            val res = JSONObject().apply {
                put("ok", stopped || launched)
                put("packageName", pkg)
                put("viaShizuku", true)
                put("usedRoot", svcUid == 0)
                put("uid", svcUid)
                put("launched", launched)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun pickBackupJson(promise: Promise) = pickerCoordinator.launchPickBackup(promise)

    @ReactMethod
    fun pickBackupFile(promise: Promise) = pickerCoordinator.launchPickBackup(promise)

    @ReactMethod
    fun saveBackupJson(fileName: String, jsonContent: String, promise: Promise) =
        pickerCoordinator.launchSaveBackup(fileName, jsonContent, promise, asZip = false)

    @ReactMethod
    fun saveBackupArchive(fileName: String, backupJsonContent: String, promise: Promise) =
        pickerCoordinator.launchSaveBackup(fileName, backupJsonContent, promise, asZip = true)

    @ReactMethod
    fun startLogStream(packageFilter: String?, promise: Promise) = logStreamController.start(packageFilter, promise)

    @ReactMethod
    fun stopLogStream(promise: Promise) = logStreamController.stop(promise)

    @ReactMethod
    fun syncLogStreamState(promise: Promise) = logStreamController.syncWithDaemon(promise)

    @ReactMethod
    fun getRecentLogs(limit: Int, promise: Promise) = logStreamController.getRecent(limit, promise)

    @ReactMethod
    fun clearRecentLogs(promise: Promise) = logStreamController.clear(promise)

    @ReactMethod
    fun downloadFridaGadget(version: String, abi: String, customUrl: String?, promise: Promise) {
        runIo(promise, "FRIDA_DOWNLOAD_ERROR") {
            val res = FridaGadgetDownloader.download(reactApplicationContext, version, abi, customUrl)
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun evalInTargetApp(packageName: String, code: String, timeoutMs: Int, promise: Promise) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            promise.reject("INVALID_PACKAGE", "Target package name cannot be empty.")
            return
        }
        runIo(promise, "REPL_ERROR") {
            val started = System.currentTimeMillis()
            XposedRemoteStore.ensureReplReady(reactApplicationContext)
            val res = SettingsProvider.ReplBroker.enqueueAndWait(
                pkg,
                code,
                if (timeoutMs > 0) timeoutMs.toLong() else 10000L,
            )
            val obj = JSONObject().apply {
                put("ok", res.ok)
                put("packageName", pkg)
                put("value", res.value)
                put("error", res.error ?: JSONObject.NULL)
                put("durationMs", System.currentTimeMillis() - started)
            }
            promise.resolve(obj.toString())
        }
    }

    @ReactMethod
    fun scanQrCode(promise: Promise) = pickerCoordinator.launchQrScan(promise)

    override fun invalidate() {
        try { reactApplicationContext.removeActivityEventListener(pickerCoordinator.activityEventListener) } catch (_: Throwable) {}
        pickerCoordinator.invalidate()
        daemonController.invalidate()
        logStreamController.onModuleInvalidate(shizukuManager.keepDaemonAliveOnDestroy)
        try { shizukuManager.destroy() } catch (_: Throwable) {}
        try { ioExecutor.shutdownNow() } catch (_: Throwable) {}
        super.invalidate()
    }

    private fun emitShizukuState(statusJson: JSONObject) {
        try {
            if (!reactApplicationContext.hasActiveReactInstance()) return
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesShizukuStateChanged", statusJson.toString())
        } catch (_: Throwable) {}
    }
}
