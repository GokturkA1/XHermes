package com.xhermes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.Promise
import com.facebook.react.modules.core.DeviceEventManagerModule
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

class XHermesModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    private var pendingPickPromise: Promise? = null
    private var pendingPickCustomName: String = ""
    private var pendingBundlePromise: Promise? = null
    private var pendingBackupPickPromise: Promise? = null
    private var pendingQrPromise: Promise? = null

    private val logStreamRunning = AtomicBoolean(false)
    private val logBufferLock = Any()
    private val recentLogs = ArrayDeque<org.json.JSONObject>(320)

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
        private val PKG_REGEX = Regex("^[a-zA-Z0-9._-]+$")
        private val LOGCAT_LINE_REGEX = Regex("^(\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+([^:]+):\\s?(.*)$")
    }

    init {
        reactContext.addActivityEventListener(object : BaseActivityEventListener() {
            override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
                if (requestCode == REQUEST_SCAN_QR) {
                    val promise = pendingQrPromise ?: return
                    pendingQrPromise = null
                    if (resultCode != Activity.RESULT_OK || data == null) {
                        promise.reject("QR_CANCELLED", "QR tarama iptal edildi.")
                        return
                    }
                    val contents = data.getStringExtra(com.google.zxing.client.android.Intents.Scan.RESULT)
                    if (contents.isNullOrBlank()) {
                        promise.reject("QR_EMPTY", "QR kod içeriği okunamadı.")
                    } else {
                        promise.resolve(contents)
                    }
                    return
                }

                if (requestCode == REQUEST_PICK_BACKUP) {
                    val promise = pendingBackupPickPromise ?: return
                    pendingBackupPickPromise = null
                    if (resultCode != Activity.RESULT_OK || data?.data == null) {
                        promise.reject("PICK_CANCELLED", "Yedek seçimi iptal edildi.")
                        return
                    }
                    try {
                        val uri: Uri = data.data!!
                        val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw Exception("Seçilen yedek dosyası okunamadı.")
                        promise.resolve(String(bytes, Charsets.UTF_8))
                    } catch (e: Exception) {
                        promise.reject("BACKUP_PICK_ERROR", e.message, e)
                    }
                    return
                }

                if (requestCode == REQUEST_PICK_BUNDLE) {
                    val promise = pendingBundlePromise ?: return
                    pendingBundlePromise = null
                    if (resultCode != Activity.RESULT_OK || data?.data == null) {
                        promise.reject("PICK_CANCELLED", "Paket seçimi iptal edildi.")
                        return
                    }
                    try {
                        val uri: Uri = data.data!!
                        val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw BundleValidationException("Seçilen paket dosyası okunamadı.")
                        val installed = BundlePackageManager.installFromBytes(reactApplicationContext, bytes)
                        promise.resolve(installed.toString())
                    } catch (e: BundleValidationException) {
                        promise.reject("INVALID_BUNDLE", e.message, e)
                    } catch (e: Exception) {
                        promise.reject("BUNDLE_INSTALL_ERROR", e.message, e)
                    }
                    return
                }

                if (requestCode != REQUEST_PICK_SO) return
                val promise = pendingPickPromise ?: return
                val customName = pendingPickCustomName
                pendingPickPromise = null
                pendingPickCustomName = ""

                if (resultCode != Activity.RESULT_OK || data?.data == null) {
                    promise.reject("PICK_CANCELLED", "Dosya seçimi iptal edildi.")
                    return
                }

                try {
                    val uri: Uri = data.data!!
                    val resolvedFileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.so"
                    val safeFileName = java.io.File(resolvedFileName).name.let {
                        if (it.endsWith(".so", ignoreCase = true)) it else "$it.so"
                    }
                    val libsDir = java.io.File(reactApplicationContext.filesDir, "xhermes_libs")
                    if (!libsDir.exists()) libsDir.mkdirs()

                    val bytes = reactApplicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw Exception("Seçilen dosya okunamadı.")

                    val outFile = java.io.File(libsDir, safeFileName)
                    outFile.writeBytes(bytes)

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
                } catch (e: Exception) {
                    promise.reject("PICK_ERROR", e.message, e)
                }
            }
        })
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
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
            prefs.edit().putString("configs_json", configsJson).commit()
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("SAVE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getConfigs(promise: Promise) {
        try {
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
            val configsJson = prefs.getString("configs_json", "[]") ?: "[]"
            promise.resolve(configsJson)
        } catch (e: Exception) {
            promise.reject("GET_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getInstalledApps(promise: Promise) {
        try {
            val pm = reactApplicationContext.packageManager
            val apps = pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA)
            val appList = org.json.JSONArray()

            for (app in apps) {
                val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                val label = pm.getApplicationLabel(app).toString()
                val pkgName = app.packageName
                val isReactNative = isReactNativeApp(app)

                val item = org.json.JSONObject().apply {
                    put("label", label)
                    put("packageName", pkgName)
                    put("isSystem", isSystem)
                    put("isReactNative", isReactNative)
                }
                appList.put(item)
            }
            promise.resolve(appList.toString())
        } catch (e: Exception) {
            promise.reject("GET_APPS_ERROR", e.message, e)
        }
    }

    /**
     * React Native detection compliant with LibChecker-Rules-Bundle (Absinthe/LibChecker-Rules-Bundle)
     */
    private fun isReactNativeApp(app: android.content.pm.ApplicationInfo): Boolean {
        // 1. Check native library directory against LibChecker RN library rules
        val nativeLibDir = app.nativeLibraryDir
        if (nativeLibDir != null) {
            val libDir = java.io.File(nativeLibDir)
            if (libDir.exists() && libDir.isDirectory) {
                val files = libDir.list()
                if (files != null) {
                    for (file in files) {
                        val fn = file.lowercase()
                        if (isLibCheckerRnNativeLib(fn)) {
                            return true
                        }
                    }
                }
            }
        }

        // 2. Check APK Zip entries against LibChecker RN asset rules (index.android.bundle, etc.)
        val apkPath = app.sourceDir
        if (apkPath != null) {
            try {
                java.util.zip.ZipFile(java.io.File(apkPath)).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entryName = entries.nextElement().name.lowercase()
                        // LibChecker Asset bundle rules
                        if (entryName == "assets/index.android.bundle" ||
                            entryName == "assets/index.bundle" ||
                            entryName == "assets/index.mobile.bundle" ||
                            entryName.contains("libreactnative") ||
                            entryName.contains("libhermes")) {
                            return true
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        return false
    }

    private fun isLibCheckerRnNativeLib(fileName: String): Boolean {
        // Official LibChecker native library rule tokens for React Native framework
        val rnTokens = arrayOf(
            "libreactnative", "libreact_native", "libreactnativejni", "libreactnativeblob",
            "libreactnativeorig", "libhermes", "libhermes-executor", "libhermes_executor",
            "libjsc", "libjscexecutor", "libyoga", "libjsi", "libfabricjni",
            "libturbomodulejsijni", "libreactnativeutils", "libreactnativejsi", "libfolly_json"
        )
        for (token in rnTokens) {
            if (fileName.contains(token)) return true
        }
        return false
    }

    @ReactMethod
    fun isModuleActive(promise: Promise) {
        try {
            // 1. Primary: Vector / libxposed / Xposed self-scope hook verification
            if (ModuleStatus.isSelfHooked()) {
                promise.resolve(true)
                return
            }

            // 2. Fallback: System level detection (LSPosed, Zygisk, LSPlant, LSPosed Manager)
            if (isLSPosedEnvironmentDetected()) {
                promise.resolve(true)
                return
            }

            // 3. Fallback: Persistent activation flag from ContentProvider / LSPatch registration
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            if (prefs.getBoolean("module_active", false)) {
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
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val lsPatchPrefs = reactApplicationContext.getSharedPreferences("com.xhermes_module_status", Context.MODE_PRIVATE)
            if (prefs.getBoolean("module_active", false) || lsPatchPrefs.getBoolean("module_active", false)) {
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
        try {
            val safeName = java.io.File(fileName).name
            if (safeName.isEmpty() || safeName.contains("..")) {
                promise.reject("INVALID_NAME", "Invalid library filename")
                return
            }
            val libsDir = java.io.File(reactApplicationContext.filesDir, "xhermes_libs")
            if (!libsDir.exists()) libsDir.mkdirs()

            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            val outFile = java.io.File(libsDir, safeName)
            outFile.writeBytes(bytes)

            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val sha256 = digest.joinToString("") { "%02x".format(it) }

            val res = org.json.JSONObject().apply {
                put("fileName", safeName)
                put("sizeBytes", bytes.size)
                put("sha256", sha256)
                put("path", outFile.absolutePath)
            }
            promise.resolve(res.toString())
        } catch (e: Exception) {
            promise.reject("SAVE_LIB_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun importDynamicLibraryFromPath(sourcePath: String, fileName: String, promise: Promise) {
        try {
            val src = java.io.File(sourcePath.trim())
            if (!src.exists() || !src.isFile) {
                promise.reject("NOT_FOUND", "Kaynak .so dosyası bulunamadı: $sourcePath")
                return
            }
            val safeName = java.io.File(fileName.ifBlank { src.name }).name
            val libsDir = java.io.File(reactApplicationContext.filesDir, "xhermes_libs")
            if (!libsDir.exists()) libsDir.mkdirs()

            val bytes = src.readBytes()
            val outFile = java.io.File(libsDir, safeName)
            outFile.writeBytes(bytes)

            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val sha256 = digest.joinToString("") { "%02x".format(it) }

            val res = org.json.JSONObject().apply {
                put("fileName", safeName)
                put("sizeBytes", bytes.size)
                put("sha256", sha256)
                put("path", outFile.absolutePath)
            }
            promise.resolve(res.toString())
        } catch (e: Exception) {
            promise.reject("IMPORT_LIB_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun pickAndImportDynamicLibrary(customName: String, promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Aktif pencere bulunamadı.")
            return
        }
        if (pendingPickPromise != null) {
            promise.reject("PICK_IN_PROGRESS", "Zaten bir dosya seçimi açık.")
            return
        }
        try {
            pendingPickPromise = promise
            pendingPickCustomName = customName
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_SO)
        } catch (e: Exception) {
            pendingPickPromise = null
            pendingPickCustomName = ""
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun listLibrarySymbols(fileName: String, promise: Promise) {
        try {
            val relPath = fileName.replace('\\', '/').trimStart('/')
            if (relPath.isEmpty() || relPath.contains("..")) {
                promise.reject("INVALID_PATH", "Geçersiz kütüphane yolu: $fileName")
                return
            }
            val libsRoot = java.io.File(reactApplicationContext.filesDir, "xhermes_libs").canonicalFile
            val libFile = java.io.File(libsRoot, relPath).canonicalFile
            if (!libFile.path.startsWith(libsRoot.path + java.io.File.separator) || !libFile.exists()) {
                promise.reject("NOT_FOUND", "Kütüphane dosyası bulunamadı: $relPath")
                return
            }
            val parsed = ElfSymbolParser.parseExportedSymbols(libFile)
            val res = org.json.JSONObject().apply {
                put("functions", org.json.JSONArray(parsed.functions))
                put("objects", org.json.JSONArray(parsed.objects))
                put("other", org.json.JSONArray(parsed.other))
                put("total", parsed.functions.size + parsed.objects.size + parsed.other.size)
            }
            promise.resolve(res.toString())
        } catch (e: Exception) {
            promise.reject("SYMBOL_PARSE_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun pickAndInstallBundle(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Aktif pencere bulunamadı.")
            return
        }
        if (pendingBundlePromise != null) {
            promise.reject("PICK_IN_PROGRESS", "Zaten bir paket seçimi açık.")
            return
        }
        try {
            pendingBundlePromise = promise
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_BUNDLE)
        } catch (e: Exception) {
            pendingBundlePromise = null
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun installBundleFromBase64(base64Data: String, promise: Promise) {
        try {
            val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
            val installed = BundlePackageManager.installFromBytes(reactApplicationContext, bytes)
            promise.resolve(installed.toString())
        } catch (e: BundleValidationException) {
            promise.reject("INVALID_BUNDLE", e.message, e)
        } catch (e: Exception) {
            promise.reject("BUNDLE_INSTALL_ERROR", e.message, e)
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
            val safeName = java.io.File(fileName).name
            val libsDir = java.io.File(reactApplicationContext.filesDir, "xhermes_libs")
            val target = java.io.File(libsDir, safeName)
            if (target.exists()) target.delete()
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DELETE_LIB_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun getHookedPackages(promise: Promise) {
        try {
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val packagesSet = prefs.getStringSet("hooked_packages", emptySet()) ?: emptySet()
            val now = System.currentTimeMillis()
            val result = org.json.JSONArray()
            for (pkg in packagesSet) {
                val ts = prefs.getLong("ts_$pkg", 0L)
                // Only return packages active in the last 24 hours
                if (now - ts < 24 * 60 * 60 * 1000L) {
                    result.put(pkg)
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
            val prefs = reactApplicationContext.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val wasActive = prefs.getBoolean("module_active", false)
            val isEnvActive = isLSPosedEnvironmentDetected() || wasActive

            // Remove hooked_packages set and individual timestamps, but preserve module_active state
            val editor = prefs.edit()
            editor.remove("hooked_packages")
            for (key in prefs.all.keys) {
                if (key.startsWith("ts_")) {
                    editor.remove(key)
                }
            }
            editor.putBoolean("module_active", isEnvActive)
            editor.commit()
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("CLEAR_ERROR", e.message, e)
        }
    }

    private fun isLSPosedEnvironmentDetected(): Boolean {
        try {
            // 1. Check common system properties set by LSPosed / Magisk / Zygisk / EdXposed
            val keys = arrayOf(
                "ro.lsposed.version", "persist.sys.lsposed.version", "lsp.version",
                "ro.zygisk.version", "persist.sys.zygisk.version",
                "vxp", "xposed.version"
            )
            for (k in keys) {
                if (!getSystemProperty(k).isNullOrEmpty()) return true
            }

            // 2. Check /proc/self/maps for loaded hook framework libraries
            val mapsFile = java.io.File("/proc/self/maps")
            if (mapsFile.exists()) {
                val lines = mapsFile.readLines()
                for (line in lines) {
                    val l = line.lowercase()
                    if (l.contains("liblsplant") || l.contains("liblspd") ||
                        l.contains("libzygisk") || l.contains("libriru") ||
                        l.contains("lsposed") || l.contains("edxposed") ||
                        l.contains("sandhook") || l.contains("pine")) {
                        return true
                    }
                }
            }

            // 3. Check LSPosed manager app presence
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
        try {
            XHermesDaemonService.start(reactApplicationContext)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_START_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun stopDaemonService(promise: Promise) {
        try {
            XHermesDaemonService.stop(reactApplicationContext)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("DAEMON_STOP_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun isDaemonRunning(promise: Promise) {
        promise.resolve(XHermesDaemonService.isRunning)
    }

    @ReactMethod
    fun getShizukuStatus(promise: Promise) {
        try {
            promise.resolve(shizukuManager.getStatusJson().toString())
        } catch (e: Exception) {
            promise.reject("SHIZUKU_STATUS_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun requestShizukuPermission(promise: Promise) {
        try {
            if (!shizukuManager.isAvailable()) {
                promise.reject("SHIZUKU_UNAVAILABLE", "Shizuku veya Sui servisi çalışmıyor.")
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
            promise.reject("INVALID_PACKAGE", "Geçersiz paket adı: $pkg")
            return
        }
        if (!shizukuManager.isPermissionGranted()) {
            promise.reject(
                "SHIZUKU_PERMISSION_REQUIRED",
                "Hedef uygulamayı yeniden başlatmak için Shizuku / Sui izni gerekli."
            )
            return
        }

        Thread {
            try {
                val svc = shizukuManager.ensureServiceBound(4000L)
                if (svc == null) {
                    promise.reject("SHIZUKU_BIND_FAILED", "Shizuku / Sui servisine bağlanılamadı.")
                    return@Thread
                }

                val stopped = try {
                    svc.forceStopPackage(pkg)
                } catch (_: Throwable) {
                    false
                }

                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {}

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
            } catch (e: Exception) {
                promise.reject("RESTART_ERROR", e.message, e)
            }
        }.start()
    }

    @ReactMethod
    fun pickBackupJson(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Aktif ekran bulunamadı.")
            return
        }
        if (pendingBackupPickPromise != null) {
            pendingBackupPickPromise?.reject("PICK_REPLACED", "Yeni dosya seçimi başlatıldı.")
            pendingBackupPickPromise = null
        }
        try {
            pendingBackupPickPromise = promise
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            activity.startActivityForResult(intent, REQUEST_PICK_BACKUP)
        } catch (e: Exception) {
            pendingBackupPickPromise = null
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun startLogStream(packageFilter: String?, promise: Promise) {
        if (!shizukuManager.isPermissionGranted()) {
            promise.reject(
                "SHIZUKU_PERMISSION_REQUIRED",
                "Canlı log akışı için Shizuku / Sui izni gerekli."
            )
            return
        }
        if (logStreamRunning.get()) {
            promise.resolve(true)
            return
        }

        val filterLower = (packageFilter ?: "").trim().lowercase()
        Thread {
            try {
                val svc = shizukuManager.ensureServiceBound(4000L)
                if (svc == null) {
                    promise.reject("SHIZUKU_BIND_FAILED", "Shizuku / Sui servisine bağlanılamadı.")
                    return@Thread
                }

                val callback = object : IShizukuLogCallback.Stub() {
                    override fun onLogLine(line: String?) {
                        if (!logStreamRunning.get() || line.isNullOrBlank() || line.startsWith("---------")) {
                            return
                        }
                        val entry = parseLogcatLine(line) ?: return
                        if (filterLower.isNotEmpty()) {
                            val combined = "${entry.optString("tag")} ${entry.optString("message")}".lowercase()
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

                logStreamRunning.set(true)
                val started = svc.startLogcat(callback)
                if (!started) {
                    logStreamRunning.set(false)
                    promise.reject("LOG_START_ERROR", "Shizuku logcat başlatılamadı.")
                } else {
                    val uid = try { svc.uid } catch (_: Throwable) { -1 }
                    val initEntry = org.json.JSONObject().apply {
                        put("timestamp", java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date()))
                        put("ts", System.currentTimeMillis())
                        put("pid", android.os.Process.myPid())
                        put("level", "info")
                        put("tag", "XHermes")
                        put("category", "xhermes")
                        put("message", "Canlı logcat akışı başlatıldı (Shizuku/Sui UID=$uid)")
                    }
                    synchronized(logBufferLock) {
                        if (recentLogs.size >= MAX_RECENT_LOGS) recentLogs.removeFirst()
                        recentLogs.addLast(initEntry)
                    }
                    emitLogEntry(initEntry)
                    promise.resolve(true)
                }
            } catch (e: Exception) {
                logStreamRunning.set(false)
                promise.reject("LOG_START_ERROR", e.message, e)
            }
        }.start()
    }

    @ReactMethod
    fun stopLogStream(promise: Promise) {
        stopLogStreamInternal()
        promise.resolve(true)
    }

    @ReactMethod
    fun getRecentLogs(limit: Int, promise: Promise) {
        try {
            val safeLimit = if (limit <= 0) 100 else limit.coerceAtMost(MAX_RECENT_LOGS)
            val arr = org.json.JSONArray()
            synchronized(logBufferLock) {
                val list = recentLogs.toList()
                val start = (list.size - safeLimit).coerceAtLeast(0)
                for (i in start until list.size) {
                    arr.put(list[i])
                }
            }
            promise.resolve(arr.toString())
        } catch (e: Exception) {
            promise.resolve("[]")
        }
    }

    @ReactMethod
    fun clearRecentLogs(promise: Promise) {
        synchronized(logBufferLock) {
            recentLogs.clear()
        }
        promise.resolve(true)
    }

    override fun invalidate() {
        stopLogStreamInternal()
        try {
            shizukuManager.destroy()
        } catch (_: Throwable) {}
        super.invalidate()
    }

    private fun stopLogStreamInternal() {
        logStreamRunning.set(false)
        try {
            shizukuManager.ensureServiceBound(300L)?.stopLogcat()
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

    private fun parseLogcatLine(line: String): org.json.JSONObject? {
        val m = LOGCAT_LINE_REGEX.matchEntire(line)
        val ts: String
        val pid: Int
        val lvlChar: String
        val tag: String
        val msg: String
        if (m != null) {
            ts = m.groupValues[1]
            pid = m.groupValues[2].toIntOrNull() ?: 0
            lvlChar = m.groupValues[4]
            tag = m.groupValues[5].trim()
            msg = m.groupValues[6]
        } else {
            ts = ""
            pid = 0
            lvlChar = "I"
            tag = "XHermes"
            msg = line
        }

        val level = when (lvlChar) {
            "E", "F", "A" -> "error"
            "W" -> "warn"
            "D", "V" -> "debug"
            else -> "info"
        }
        val tagLower = tag.lowercase()
        val msgLower = msg.lowercase()
        val category = when {
            tagLower.contains("ffi") || msgLower.contains("[xhermesffi]") -> "ffi"
            tagLower.contains("reactnativejs") -> "js"
            msgLower.contains("frida") -> "frida"
            tagLower.contains("xhermes") -> "xhermes"
            else -> "system"
        }

        return org.json.JSONObject().apply {
            put("timestamp", ts)
            put("ts", System.currentTimeMillis())
            put("pid", pid)
            put("level", level)
            put("tag", tag)
            put("category", category)
            put("message", msg)
        }
    }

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
        Thread {
            try {
                val cleanVer = version.trim().removePrefix("v")
                if (!cleanVer.matches(Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([a-zA-Z0-9._-]*)?$"))) {
                    promise.reject("INVALID_VERSION", "Geçersiz Frida sürümü: $version")
                    return@Thread
                }
                val normAbi = abi.trim().lowercase().ifEmpty { "arm64-v8a" }
                val fridaArch = when (normAbi) {
                    "arm64-v8a", "arm64" -> "android-arm64"
                    "armeabi-v7a", "arm" -> "android-arm"
                    "x86_64" -> "android-x86_64"
                    "x86" -> "android-x86"
                    else -> {
                        promise.reject("UNSUPPORTED_ABI", "Desteklenmeyen ABI: $normAbi")
                        return@Thread
                    }
                }

                val targetUrl = customUrl?.trim().takeUnless { it.isNullOrEmpty() }
                    ?: "https://github.com/frida/frida/releases/download/$cleanVer/frida-gadget-$cleanVer-$fridaArch.so.xz"

                val libsDir = java.io.File(reactApplicationContext.filesDir, "xhermes_libs")
                if (!libsDir.exists()) libsDir.mkdirs()

                val fileName = "frida-gadget-$cleanVer-$normAbi.so"
                val outFile = java.io.File(libsDir, fileName)
                val tmpFile = java.io.File(libsDir, "$fileName.tmp")

                // Follow redirects manually (HTTP -> HTTPS or GitHub -> CDN)
                var currentUrl = targetUrl
                var conn: java.net.HttpURLConnection? = null
                var redirects = 0
                while (redirects < 8) {
                    val c = (java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 20000
                        readTimeout = 60000
                        setRequestProperty("User-Agent", "XHermes-Android")
                        setRequestProperty("Accept", "application/octet-stream")
                    }
                    val code = c.responseCode
                    if (code in 300..399) {
                        val loc = c.getHeaderField("Location")
                        c.disconnect()
                        if (loc.isNullOrBlank()) throw Exception("Redirect konumu boş (HTTP $code)")
                        currentUrl = java.net.URL(java.net.URL(currentUrl), loc).toString()
                        redirects++
                        continue
                    }
                    if (code != 200) {
                        c.disconnect()
                        throw Exception("Frida Gadget indirilemedi (HTTP $code): $targetUrl")
                    }
                    conn = c
                    break
                }
                val activeConn = conn ?: throw Exception("Çok fazla yönlendirme (redirect)")

                val digest = java.security.MessageDigest.getInstance("SHA-256")
                var totalBytes = 0L
                val magic = ByteArray(4)
                var magicRead = 0

                try {
                    activeConn.inputStream.use { rawIn ->
                        val decompressedIn: java.io.InputStream = if (targetUrl.endsWith(".xz", ignoreCase = true)) {
                            org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(rawIn, 32768))
                        } else {
                            java.io.BufferedInputStream(rawIn, 32768)
                        }
                        decompressedIn.use { xzIn ->
                            tmpFile.outputStream().use { out ->
                                val buf = ByteArray(32768)
                                while (true) {
                                    val n = xzIn.read(buf)
                                    if (n <= 0) break
                                    if (magicRead < 4) {
                                        val take = minOf(4 - magicRead, n)
                                        System.arraycopy(buf, 0, magic, magicRead, take)
                                        magicRead += take
                                    }
                                    digest.update(buf, 0, n)
                                    out.write(buf, 0, n)
                                    totalBytes += n
                                }
                            }
                        }
                    }
                } finally {
                    activeConn.disconnect()
                }

                if (magicRead < 4 || magic[0] != 0x7F.toByte() || magic[1] != 'E'.code.toByte() ||
                    magic[2] != 'L'.code.toByte() || magic[3] != 'F'.code.toByte()
                ) {
                    tmpFile.delete()
                    throw Exception("İndirilen dosya geçerli bir ELF (.so) ikilisi değil.")
                }

                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
                outFile.setReadable(true, true)

                val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                val res = org.json.JSONObject().apply {
                    put("name", "Frida Gadget v$cleanVer ($normAbi)")
                    put("fileName", fileName)
                    put("version", cleanVer)
                    put("abi", normAbi)
                    put("sizeBytes", totalBytes)
                    put("sha256", sha256)
                    put("path", outFile.absolutePath)
                }
                promise.resolve(res.toString())
            } catch (e: Exception) {
                promise.reject("FRIDA_DOWNLOAD_ERROR", e.message ?: "Frida Gadget indirilemedi", e)
            }
        }.start()
    }

    @ReactMethod
    fun evalInTargetApp(packageName: String, code: String, timeoutMs: Int, promise: Promise) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            promise.reject("INVALID_PACKAGE", "Hedef paket adı boş olamaz.")
            return
        }
        Thread {
            val started = System.currentTimeMillis()
            try {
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
            } catch (e: Exception) {
                promise.reject("REPL_ERROR", e.message, e)
            }
        }.start()
    }

    @ReactMethod
    fun scanQrCode(promise: Promise) {
        val activity = reactApplicationContext.currentActivity
        if (activity == null) {
            promise.reject("NO_ACTIVITY", "Aktif ekran bulunamadı.")
            return
        }
        try {
            pendingQrPromise = promise
            val options = com.journeyapps.barcodescanner.ScanOptions().apply {
                setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                setPrompt("XHermes Web Studio QR kodunu okutun")
                setBeepEnabled(false)
                setOrientationLocked(false)
            }
            val intent = options.createScanIntent(activity)
            activity.startActivityForResult(intent, REQUEST_SCAN_QR)
        } catch (e: Exception) {
            pendingQrPromise = null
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
