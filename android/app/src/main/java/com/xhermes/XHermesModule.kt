package com.xhermes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.Promise

class XHermesModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    private var pendingPickPromise: Promise? = null
    private var pendingPickCustomName: String = ""
    private var pendingBundlePromise: Promise? = null

    companion object {
        private const val REQUEST_PICK_SO = 9481
        private const val REQUEST_PICK_BUNDLE = 9482
    }

    init {
        reactContext.addActivityEventListener(object : BaseActivityEventListener() {
            override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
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
            val safeName = java.io.File(fileName).name
            val libFile = java.io.File(java.io.File(reactApplicationContext.filesDir, "xhermes_libs"), safeName)
            if (!libFile.exists()) {
                promise.reject("NOT_FOUND", "Kütüphane dosyası bulunamadı: $safeName")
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
