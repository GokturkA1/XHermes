package com.xhermes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import java.io.File
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class XHermesModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    private val promiseLock = Any()
    private var pendingPickPromise: Promise? = null
    private var pendingPickCustomName: String = ""
    private var pendingBundlePromise: Promise? = null
    private var pendingBackupPickPromise: Promise? = null
    private var pendingQrPromise: Promise? = null

    private val logStreamLock = Any()
    private val logStreamRunning = AtomicBoolean(false)
    private val logStreamGen = AtomicInteger(0)
    private val logBufferLock = Any()
    private val recentLogs = ArrayDeque<org.json.JSONObject>(320)

    private val daemonRemoteCallbackRegistered = AtomicBoolean(false)
    private val ioExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "XHermesModuleIO").apply { isDaemon = true }
    }

    private val shizukuManager: ShizukuManager by lazy {
        ShizukuManager(reactApplicationContext) { statusJson ->
            emitShizukuState(statusJson)
        }
    }

    companion object {
        private const val REQUEST_PICK_SO = 9481
        private const val REQUEST_PICK_BUNDLE = 9482
        private const val REQUEST_PICK_BACKUP = 9483
        private const val REQUEST_SCAN_QR = 9484
        private const val MAX_RECENT_LOGS = 300
        private const val MAX_LIB_BYTES = 128 * 1024 * 1024
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }

    private val activityEventListener = object : BaseActivityEventListener() {
        override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
            if (requestCode == REQUEST_SCAN_QR) {
                val promise = synchronized(promiseLock) {
                    val p = pendingQrPromise
                    pendingQrPromise = null
                    p
                } ?: return
                if (resultCode != Activity.RESULT_OK || data == null) {
                    promise.reject("QR_CANCELLED", "QR scan cancelled.")
                    return
                }
                val contents = data.getStringExtra(com.google.zxing.client.android.Intents.Scan.RESULT)
                if (contents.isNullOrBlank()) {
                    promise.reject("QR_EMPTY", "QR code content could not be read.")
                } else {
                    promise.resolve(contents)
                }
                return
            }

            if (requestCode == REQUEST_PICK_BACKUP) {
                val promise = synchronized(promiseLock) {
                    val p = pendingBackupPickPromise
                    pendingBackupPickPromise = null
                    p
                } ?: return
                if (resultCode != Activity.RESULT_OK || data?.data == null) {
                    promise.reject("PICK_CANCELLED", "Backup selection cancelled.")
                    return
                }
                val uri: Uri = data.data!!
                runIo(promise, "BACKUP_PICK_ERROR") {
                    val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw Exception("Failed to read selected backup file.")
                    promise.resolve(String(bytes, Charsets.UTF_8))
                }
                return
            }

            if (requestCode == REQUEST_PICK_BUNDLE) {
                val promise = synchronized(promiseLock) {
                    val p = pendingBundlePromise
                    pendingBundlePromise = null
                    p
                } ?: return
                if (resultCode != Activity.RESULT_OK || data?.data == null) {
                    promise.reject("PICK_CANCELLED", "Bundle selection cancelled.")
                    return
                }
                val uri: Uri = data.data!!
                runIo(promise, "BUNDLE_INSTALL_ERROR") {
                    try {
                        val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw BundleValidationException("Failed to read selected bundle file.")
                        val installed = BundlePackageManager.installFromBytes(reactApplicationContext, bytes)
                        promise.resolve(installed.toString())
                    } catch (e: BundleValidationException) {
                        promise.reject("INVALID_BUNDLE", e.message, e)
                    }
                }
                return
            }

            if (requestCode != REQUEST_PICK_SO) return
            val (promise, customName) = synchronized(promiseLock) {
                val p = pendingPickPromise
                val name = pendingPickCustomName
                pendingPickPromise = null
                pendingPickCustomName = ""
                Pair(p, name)
            }
            if (promise == null) return

            if (resultCode != Activity.RESULT_OK || data?.data == null) {
                promise.reject("PICK_CANCELLED", "File selection cancelled.")
                return
            }

            val uri: Uri = data.data!!
            runIo(promise, "PICK_ERROR") {
                val resolvedFileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.so"
                val safeFileName = File(resolvedFileName).name.let {
                    if (it.endsWith(".so", ignoreCase = true)) it else "$it.so"
                }
                if (safeFileName.isEmpty() || safeFileName == "." || safeFileName == ".." || safeFileName.contains("..")) {
                    throw IllegalArgumentException("Invalid library filename: $resolvedFileName")
                }
                val libsDir = File(reactApplicationContext.filesDir, "xhermes_libs")
                if (!libsDir.exists()) libsDir.mkdirs()

                val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw Exception("Failed to read selected file.")
                if (bytes.size > MAX_LIB_BYTES) {
                    throw IllegalArgumentException("Library file exceeds maximum size (128 MB).")
                }
                if (!isElfHeader(bytes)) {
                    throw IllegalArgumentException("Selected file is not a valid ELF (.so) binary.")
                }

                val outFile = File(libsDir, safeFileName)
                writeBytesAtomically(outFile, bytes)

                val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                val sha256 = digest.joinToString("") { "%02x".format(it) }

                val displayName = customName.trim().ifEmpty { safeFileName }
                val res = org.json.JSONObject().apply {
                    put("name", displayName)
                    put("fileName", safeFileName)
                    put("sizeBytes", bytes.size)
                    put("sha256", sha256)
                    put("path", outFile.absolutePath)
                }
                promise.resolve(res.toString())
            }
        }
    }

    init {
        ensureDaemonRemoteCallbackRegistered()
        reactContext.addActivityEventListener(activityEventListener)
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

    private fun isElfHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x7F.toByte() &&
            bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    private fun writeBytesAtomically(outFile: File, bytes: ByteArray) {
        val parent = outFile.parentFile ?: throw IllegalArgumentException("Invalid target directory")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile("xh_lib_", ".tmp", parent)
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(outFile)) {
                tmp.copyTo(outFile, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            reactApplicationContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }

    override fun getName(): String = "XHermesModule"

    @ReactMethod
    fun saveConfigs(configsJson: String, promise: Promise) {
        try {
            synchronized(SettingsProvider.CONFIGS_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
                prefs.edit().putString("configs_json", configsJson).commit()
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("SAVE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getConfigs(promise: Promise) {
        try {
            val configsJson = synchronized(SettingsProvider.CONFIGS_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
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
            promise.resolve(com.xhermes.bridge.InstalledAppsHelper.listInstalledAppsJson(reactApplicationContext))
        }
    }

    @ReactMethod
    fun isModuleActive(promise: Promise) {
        try {
            if (ModuleStatus.isSelfHooked()) {
                promise.resolve(true)
                return
            }
            if (isLSPosedEnvironmentDetected()) {
                promise.resolve(true)
                return
            }
            val hookedActive = synchronized(SettingsProvider.HOOKED_LOCK) {
                reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
                    .getBoolean("module_active", false)
            }
            if (hookedActive) {
                promise.resolve(true)
                return
            }
            val lsPatchPrefs = reactApplicationContext.getSharedPreferences("com.xhermes_module_status", Context.MODE_PRIVATE)
            promise.resolve(lsPatchPrefs.getBoolean("module_active", false))
        } catch (e: Exception) {
            promise.resolve(false)
        }
    }

    @ReactMethod
    fun getModuleStatusDetail(promise: Promise) {
        try {
            val result = org.json.JSONObject()
            if (ModuleStatus.isSelfHooked()) {
                result.put("active", true)
                result.put("method", "self-scope")
                result.put("frameworkInfo", ModuleStatus.getFrameworkInfo().ifBlank { "Vector / libxposed" })
                promise.resolve(result.toString())
                return
            }
            if (isLSPosedEnvironmentDetected()) {
                result.put("active", true)
                result.put("method", "fallback-env")
                result.put("frameworkInfo", "LSPosed / Zygisk (Fallback)")
                promise.resolve(result.toString())
                return
            }
            val hookedActive = synchronized(SettingsProvider.HOOKED_LOCK) {
                reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
                    .getBoolean("module_active", false)
            }
            val lsPatchPrefs = reactApplicationContext.getSharedPreferences("com.xhermes_module_status", Context.MODE_PRIVATE)
            if (hookedActive || lsPatchPrefs.getBoolean("module_active", false)) {
                result.put("active", true)
                result.put("method", "fallback-ipc")
                result.put("frameworkInfo", "IPC / LSPatch (Fallback)")
                promise.resolve(result.toString())
                return
            }
            result.put("active", false)
            result.put("method", "inactive")
            result.put("frameworkInfo", "Not detected")
            promise.resolve(result.toString())
        } catch (e: Exception) {
            promise.resolve("""{"active":false,"method":"error","frameworkInfo":""}""")
        }
    }

    @ReactMethod
    fun getAppVersion(promise: Promise) {
        try {
            val pm = reactApplicationContext.packageManager
            val pkgInfo = pm.getPackageInfo(reactApplicationContext.packageName, 0)
            val versionName = pkgInfo.versionName ?: "1.0.0"
            val versionCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
            val obj = org.json.JSONObject().apply {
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
            val abis = android.os.Build.SUPPORTED_ABIS ?: emptyArray()
            val obj = org.json.JSONObject().apply {
                put("primary", abis.firstOrNull() ?: "arm64-v8a")
                put("supported", org.json.JSONArray(abis.toList()))
            }
            promise.resolve(obj.toString())
        } catch (e: Exception) {
            promise.reject("ABI_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun saveDynamicLibrary(fileName: String, base64Data: String, promise: Promise) {
        runIo(promise, "SAVE_LIB_ERROR") {
            val safeName = File(fileName).name
            if (safeName.isEmpty() || safeName == "." || safeName == ".." || safeName.contains("..")) {
                promise.reject("INVALID_NAME", "Invalid library filename")
                return@runIo
            }
            val libsDir = File(reactApplicationContext.filesDir, "xhermes_libs")
            if (!libsDir.exists()) libsDir.mkdirs()

            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            if (bytes.size > MAX_LIB_BYTES) {
                promise.reject("INVALID_LIB", "Library binary exceeds maximum size (128 MB)")
                return@runIo
            }
            if (!isElfHeader(bytes)) {
                promise.reject("INVALID_LIB", "File is not a valid ELF (.so) binary")
                return@runIo
            }

            val outFile = File(libsDir, safeName)
            writeBytesAtomically(outFile, bytes)

            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val sha256 = digest.joinToString("") { "%02x".format(it) }

            val res = org.json.JSONObject().apply {
                put("fileName", safeName)
                put("sizeBytes", bytes.size)
                put("sha256", sha256)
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
                "com.xhermes_preferences",
                Context.MODE_PRIVATE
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
            val res = org.json.JSONObject().apply {
                put("ok", stopped)
                put("packageName", pkg)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun pickAndImportDynamicLibrary(customName: String, promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingPickPromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A file picker is already open.")
                return
            }
            pendingPickPromise = promise
            pendingPickCustomName = customName
        }
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_SO)
        } catch (e: Exception) {
            synchronized(promiseLock) {
                pendingPickPromise = null
                pendingPickCustomName = ""
            }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun listLibrarySymbols(fileName: String, promise: Promise) {
        runIo(promise, "SYMBOL_PARSE_ERROR") {
            val relPath = fileName.replace('\\', '/').trimStart('/')
            val segments = relPath.split("/")
            if (relPath.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
                promise.reject("INVALID_PATH", "Invalid library path: $fileName")
                return@runIo
            }
            val libsRoot = File(reactApplicationContext.filesDir, "xhermes_libs").canonicalFile
            val libFile = File(libsRoot, relPath).canonicalFile
            if (!libFile.path.startsWith(libsRoot.path + File.separator) || !libFile.exists() || !libFile.isFile) {
                promise.reject("NOT_FOUND", "Library file not found: $relPath")
                return@runIo
            }
            val parsed = ElfSymbolParser.parseExportedSymbols(libFile)
            val res = org.json.JSONObject().apply {
                put("functions", org.json.JSONArray(parsed.functions))
                put("objects", org.json.JSONArray(parsed.objects))
                put("other", org.json.JSONArray(parsed.other))
                put("total", parsed.functions.size + parsed.objects.size + parsed.other.size)
            }
            promise.resolve(res.toString())
        }
    }

    @ReactMethod
    fun pickAndInstallBundle(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingBundlePromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A bundle picker is already open.")
                return
            }
            pendingBundlePromise = promise
        }
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_BUNDLE)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingBundlePromise = null }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun installBundleFromBase64(base64Data: String, promise: Promise) {
        runIo(promise, "BUNDLE_INSTALL_ERROR") {
            try {
                val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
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
            val relPath = fileName.replace('\\', '/').trimStart('/')
            val segments = relPath.split("/")
            if (relPath.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
                promise.resolve(false)
                return
            }
            val libsRoot = File(reactApplicationContext.filesDir, "xhermes_libs").canonicalFile
            val target = File(libsRoot, relPath).canonicalFile
            if (target.path.startsWith(libsRoot.path + File.separator) && target.exists() && target.isFile) {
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
            val result = org.json.JSONArray()
            synchronized(SettingsProvider.HOOKED_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
                val packagesSet = prefs.getStringSet("hooked_packages", emptySet())?.toSet() ?: emptySet()
                val now = System.currentTimeMillis()
                for (pkg in packagesSet) {
                    val ts = prefs.getLong("ts_$pkg", 0L)
                    if (ts > 0L && now - ts < 24 * 60 * 60 * 1000L) {
                        result.put(pkg)
                    }
                }
            }
            promise.resolve(result.toString())
        } catch (e: Exception) {
            promise.resolve("[]")
        }
    }

    @ReactMethod
    fun clearHookedStatus(promise: Promise) {
        try {
            synchronized(SettingsProvider.HOOKED_LOCK) {
                val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
                val wasActive = prefs.getBoolean("module_active", false)
                val isEnvActive = isLSPosedEnvironmentDetected() || wasActive

                val editor = prefs.edit()
                editor.remove("hooked_packages")
                for (key in prefs.all.keys) {
                    if (key.startsWith("ts_")) {
                        editor.remove(key)
                    }
                }
                editor.putBoolean("module_active", isEnvActive)
                editor.commit()
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("CLEAR_ERROR", e.message, e)
        }
    }

    private fun isLSPosedEnvironmentDetected(): Boolean {
        try {
            val keys = arrayOf(
                "ro.lsposed.version", "persist.sys.lsposed.version", "lsp.version",
                "ro.zygisk.version", "persist.sys.zygisk.version",
                "vxp", "xposed.version"
            )
            for (k in keys) {
                if (!getSystemProperty(k).isNullOrEmpty()) return true
            }

            val mapsFile = File("/proc/self/maps")
            if (mapsFile.exists() && mapsFile.canRead()) {
                val found = mapsFile.useLines { seq ->
                    seq.any { line ->
                        val l = line.lowercase(Locale.ROOT)
                        l.contains("liblsplant") || l.contains("liblspd") ||
                            l.contains("libzygisk") || l.contains("libriru") ||
                            l.contains("lsposed") || l.contains("edxposed") ||
                            l.contains("sandhook") || l.contains("libpine.so")
                    }
                }
                if (found) return true
            }

            val pm = reactApplicationContext.packageManager
            val lspPkgs = arrayOf("org.lsposed.manager", "org.meowcat.edxposed.manager", "de.robv.android.xposed.installer")
            for (p in lspPkgs) {
                try {
                    pm.getPackageInfo(p, 0)
                    return true
                } catch (_: Exception) {}
            }
        } catch (_: Throwable) {}
        return false
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required for React Native NativeEventEmitter
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required for React Native NativeEventEmitter
    }

    @ReactMethod
    fun startDaemonService(promise: Promise) {
        startDaemonServiceWithMode("auto", promise)
    }

    @ReactMethod
    fun startDaemonServiceWithMode(mode: String?, promise: Promise) {
        val normMode = (mode ?: "auto").trim().lowercase(Locale.ROOT)
        ensureDaemonRemoteCallbackRegistered()
        runIo(promise, "DAEMON_START_ERROR") {
            val usePrivileged = when (normMode) {
                "privileged" -> true
                "foreground" -> false
                else -> shizukuManager.isPermissionGranted()
            }
            if (usePrivileged) {
                val ok = shizukuManager.startPrivilegedDaemon()
                if (ok) {
                    try { XHermesDaemonService.stop(reactApplicationContext) } catch (_: Throwable) {}
                    promise.resolve(buildDaemonStatusJson().toString())
                    return@runIo
                } else if (normMode == "privileged") {
                    promise.reject("PRIVILEGED_DAEMON_FAILED", "Shizuku / Sui / Nightzuku AIDL daemon could not be started.")
                    return@runIo
                }
            }
            shizukuManager.keepDaemonAliveOnDestroy = false
            XHermesDaemonService.start(reactApplicationContext)
            promise.resolve(buildDaemonStatusJson().toString())
        }
    }

    @ReactMethod
    fun stopDaemonService(promise: Promise) {
        runIo(promise, "DAEMON_STOP_ERROR") {
            XHermesDaemonService.stop(reactApplicationContext)
            shizukuManager.stopPrivilegedDaemon()
            promise.resolve(true)
        }
    }

    @ReactMethod
    fun isDaemonRunning(promise: Promise) {
        promise.resolve(XHermesDaemonService.isRunning || XHermesDaemonService.isStarting || shizukuManager.isServiceAlive())
    }

    @ReactMethod
    fun getDaemonStatus(promise: Promise) {
        runIo(promise, "DAEMON_STATUS_ERROR") {
            promise.resolve(buildDaemonStatusJson().toString())
        }
    }

    @ReactMethod
    fun syncRemoteSnapshotToDaemon(snapshotJson: String, promise: Promise) {
        try {
            ensureDaemonRemoteCallbackRegistered()
            shizukuManager.syncRemoteSnapshot(snapshotJson)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_SNAPSHOT_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun setDaemonRemoteEnabled(enabled: Boolean, promise: Promise) {
        try {
            ensureDaemonRemoteCallbackRegistered()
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
            ensureDaemonRemoteCallbackRegistered()
            promise.resolve(shizukuManager.getDaemonRemoteStateJson())
        } catch (e: Exception) {
            promise.resolve("""{"state":"disconnected"}""")
        }
    }

    private fun ensureDaemonRemoteCallbackRegistered() {
        if (!daemonRemoteCallbackRegistered.compareAndSet(false, true)) return
        shizukuManager.setRemoteCallback(object : IShizukuRemoteCallback.Stub() {
            override fun onConnectionStateChanged(state: String?, errorMessage: String?) {
                try {
                    if (!reactApplicationContext.hasActiveReactInstance()) return
                    val map = Arguments.createMap().apply {
                        putString("state", state ?: "disconnected")
                        if (errorMessage != null) putString("error", errorMessage) else putNull("error")
                    }
                    reactApplicationContext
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
                    shizukuManager.sendDaemonRpcResponse(reqId, null, -32602, "Missing params file descriptor")
                    return
                }
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(paramsFd).use { input ->
                        val paramsJson = input.bufferedReader(Charsets.UTF_8).readText()
                        emitDaemonRpcToJs(reqId, method, paramsJson)
                    }
                } catch (e: Throwable) {
                    try { paramsFd.close() } catch (_: Throwable) {}
                    shizukuManager.sendDaemonRpcResponse(reqId, null, -32603, e.message ?: "Failed to read FD params")
                }
            }
        })
    }

    private fun emitDaemonRpcToJs(reqId: String, method: String, paramsJson: String) {
        try {
            if (!reactApplicationContext.hasActiveReactInstance()) {
                shizukuManager.sendDaemonRpcResponse(reqId, null, -32001, "React Native UI not active")
                return
            }
            val map = Arguments.createMap().apply {
                putString("reqId", reqId)
                putString("method", method)
                putString("paramsJson", paramsJson)
            }
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesDaemonRpcRequest", map)
        } catch (e: Throwable) {
            shizukuManager.sendDaemonRpcResponse(reqId, null, -32603, e.message ?: "UI emit error")
        }
    }

    private fun buildDaemonStatusJson(): org.json.JSONObject {
        val privAlive = shizukuManager.isServiceAlive()
        val fgAlive = XHermesDaemonService.isRunning || XHermesDaemonService.isStarting
        val activeBackend = when {
            privAlive && shizukuManager.keepDaemonAliveOnDestroy -> "privileged"
            fgAlive -> "foreground"
            privAlive -> "privileged"
            else -> "stopped"
        }
        val shizukuStatus = shizukuManager.getStatusJson()
        return org.json.JSONObject().apply {
            put("running", privAlive || fgAlive)
            put("activeBackend", activeBackend)
            put("privilegedAlive", privAlive)
            put("foregroundAlive", fgAlive)
            put("uid", shizukuStatus.optInt("uid", -1))
            put("isSui", shizukuStatus.optBoolean("isSui", false))
            put("uptimeMs", shizukuStatus.optLong("daemonUptimeMs", 0L))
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
            val requested = shizukuManager.requestPermission()
            promise.resolve(requested)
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
                "Shizuku / Sui permission is required to restart target apps."
            )
            return
        }

        runIo(promise, "RESTART_ERROR") {
            val svc = shizukuManager.ensureServiceBound(4000L)
            if (svc == null) {
                promise.reject("SHIZUKU_BIND_FAILED", "Failed to bind Shizuku / Sui service.")
                return@runIo
            }

            val stopped = try {
                svc.forceStopPackage(pkg)
            } catch (_: Throwable) {
                false
            }

            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }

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
                launched = try {
                    svc.launchPackage(pkg)
                } catch (_: Throwable) {
                    false
                }
            }

            val svcUid = try { svc.uid } catch (_: Throwable) { -1 }
            val res = org.json.JSONObject().apply {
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
    fun pickBackupJson(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingBackupPickPromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A backup picker is already open.")
                return
            }
            pendingBackupPickPromise = promise
        }
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_BACKUP)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingBackupPickPromise = null }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun startLogStream(packageFilter: String?, promise: Promise) {
        if (!shizukuManager.isPermissionGranted()) {
            promise.reject(
                "SHIZUKU_PERMISSION_REQUIRED",
                "Shizuku / Sui permission is required for live log streaming."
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
            val svc = shizukuManager.ensureServiceBound(4000L)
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
                    val entry = parseLogcatLine(line) ?: return
                    if (filterLower.isNotEmpty()) {
                        val combined = "${entry.optString("tag")} ${entry.optString("message")}".lowercase(Locale.ROOT)
                        if (!combined.contains(filterLower)) return
                    }
                    synchronized(logBufferLock) {
                        if (recentLogs.size >= MAX_RECENT_LOGS) {
                            recentLogs.removeFirst()
                        }
                        recentLogs.addLast(entry)
                    }
                    emitLogEntry(entry)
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
            val initEntry = org.json.JSONObject().apply {
                put("timestamp", java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(java.util.Date()))
                put("ts", System.currentTimeMillis())
                put("pid", android.os.Process.myPid())
                put("level", "info")
                put("tag", "XHermes")
                put("category", "xhermes")
                put("message", "Live logcat stream started (Shizuku/Sui UID=$uid)")
            }
            synchronized(logBufferLock) {
                if (recentLogs.size >= MAX_RECENT_LOGS) recentLogs.removeFirst()
                recentLogs.addLast(initEntry)
            }
            emitLogEntry(initEntry)
            promise.resolve(true)
        }
    }

    @ReactMethod
    fun stopLogStream(promise: Promise) {
        stopLogStreamInternal()
        promise.resolve(true)
    }

    @ReactMethod
    fun getRecentLogs(limit: Int, promise: Promise) {
        runIo(promise, "LOGS_ERROR") {
            val safeLimit = if (limit <= 0) 100 else limit.coerceAtMost(MAX_RECENT_LOGS)
            val arr = org.json.JSONArray()
            synchronized(logBufferLock) {
                val list = recentLogs.toList()
                val start = (list.size - safeLimit).coerceAtLeast(0)
                for (i in start until list.size) {
                    arr.put(list[i])
                }
            }
            if (arr.length() == 0 && shizukuManager.isServiceAlive()) {
                val daemonJson = try {
                    shizukuManager.ensureServiceBound(500L)?.getRecentLogsJson(safeLimit)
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

    @ReactMethod
    fun clearRecentLogs(promise: Promise) {
        synchronized(logBufferLock) {
            recentLogs.clear()
        }
        try {
            if (shizukuManager.isServiceAlive()) {
                shizukuManager.ensureServiceBound(300L)?.clearRecentLogs()
            }
        } catch (_: Throwable) {}
        promise.resolve(true)
    }

    override fun invalidate() {
        try {
            reactApplicationContext.removeActivityEventListener(activityEventListener)
        } catch (_: Throwable) {}
        synchronized(promiseLock) {
            pendingPickPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingPickPromise = null
            pendingPickCustomName = ""
            pendingBundlePromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingBundlePromise = null
            pendingBackupPickPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingBackupPickPromise = null
            pendingQrPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingQrPromise = null
        }
        daemonRemoteCallbackRegistered.set(false)
        if (!shizukuManager.keepDaemonAliveOnDestroy) {
            stopLogStreamInternal()
        } else {
            synchronized(logStreamLock) {
                logStreamGen.incrementAndGet()
                logStreamRunning.set(false)
            }
        }
        try {
            shizukuManager.destroy()
        } catch (_: Throwable) {}
        try {
            ioExecutor.shutdownNow()
        } catch (_: Throwable) {}
        super.invalidate()
    }

    private fun stopLogStreamInternal() {
        synchronized(logStreamLock) {
            logStreamGen.incrementAndGet()
            logStreamRunning.set(false)
        }
        try {
            if (shizukuManager.isServiceAlive()) {
                shizukuManager.ensureServiceBound(300L)?.stopLogcat()
            }
        } catch (_: Throwable) {}
    }

    private fun emitShizukuState(statusJson: org.json.JSONObject) {
        try {
            if (!reactApplicationContext.hasActiveReactInstance()) return
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesShizukuStateChanged", statusJson.toString())
        } catch (_: Throwable) {}
    }

    private fun parseLogcatLine(line: String): org.json.JSONObject? =
        com.xhermes.bridge.LogcatParser.parseLine(line)

    private fun emitLogEntry(entry: org.json.JSONObject) {
        try {
            if (!reactApplicationContext.hasActiveReactInstance()) return
            val map = Arguments.createMap().apply {
                putString("timestamp", entry.optString("timestamp"))
                putDouble("ts", entry.optDouble("ts", System.currentTimeMillis().toDouble()))
                putInt("pid", entry.optInt("pid", 0))
                putString("level", entry.optString("level", "info"))
                putString("tag", entry.optString("tag", "XHermes"))
                putString("category", entry.optString("category", "xhermes"))
                putString("message", entry.optString("message", ""))
            }
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("XHermesLogEntry", map)
        } catch (_: Throwable) {}
    }

    @ReactMethod
    fun downloadFridaGadget(version: String, abi: String, customUrl: String?, promise: Promise) {
        runIo(promise, "FRIDA_DOWNLOAD_ERROR") {
            val res = com.xhermes.bridge.FridaGadgetDownloader.download(
                reactApplicationContext,
                version,
                abi,
                customUrl
            )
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
            val res = SettingsProvider.ReplBroker.enqueueAndWait(
                pkg,
                code,
                if (timeoutMs > 0) timeoutMs.toLong() else 10000L,
            )
            val obj = org.json.JSONObject().apply {
                put("ok", res.ok)
                put("packageName", pkg)
                put("value", res.value)
                put("error", res.error ?: org.json.JSONObject.NULL)
                put("durationMs", System.currentTimeMillis() - started)
            }
            promise.resolve(obj.toString())
        }
    }

    @ReactMethod
    fun scanQrCode(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingQrPromise != null) {
                promise.reject("QR_IN_PROGRESS", "QR scanner is already open.")
                return
            }
            pendingQrPromise = promise
        }
        try {
            val options = com.journeyapps.barcodescanner.ScanOptions().apply {
                setCaptureActivity(PortraitCaptureActivity::class.java)
                setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                setPrompt("Scan XHermes Web Studio QR code")
                setBeepEnabled(false)
                setOrientationLocked(true)
            }
            val intent = options.createScanIntent(activity)
            activity.startActivityForResult(intent, REQUEST_SCAN_QR)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingQrPromise = null }
            promise.reject("QR_SCAN_ERROR", e.message, e)
        }
    }

    private fun getSystemProperty(key: String): String? {
        return try {
            val c = Class.forName("android.os.SystemProperties")
            val get = c.getMethod("get", String::class.java)
            val result = get.invoke(null, key) as? String
            if (result.isNullOrBlank()) null else result
        } catch (_: Throwable) {
            null
        }
    }
}
