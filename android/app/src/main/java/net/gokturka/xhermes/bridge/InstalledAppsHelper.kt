package net.gokturka.xhermes.bridge

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * Enumerates installed Android applications and detects React Native apps
 * using official LibChecker-Rules v5 React Native signatures (UUID D91D8716-4843-4BEE-B4A6-6BB0E7D2FB2D):
 *   1. Strict RN-only native libraries (.so) — excludes generic shared libs like libyoga.so,
 *      libfolly_json.so, standalone libjsc.so, standalone libhermes.so, and libglog_init.so
 *      that cause false positives on non-RN apps (Twitter/X, Xiaomi Home, Binance, etc.).
 *   2. Exact RN bundle assets inside APK (assets/index.android.bundle, etc.).
 *   3. Official LibChecker Android component signatures (DevSettingsActivity, RNCWebViewFileProvider).
 *
 * Uses O(1) ZipFile.getEntry lookups, parallel scanning, and a lastModified-keyed in-memory cache.
 */
object InstalledAppsHelper {
    private const val RULE_VERSION = "rn-v2"

    /**
     * Exact .so filenames exclusive to React Native (from LibChecker-Rules v5).
     * Deliberately excludes generic libraries (libyoga.so, libfolly_*.so, libglog_*.so,
     * standalone libjsc.so / libhermes.so / libjsi.so) to prevent false positives.
     */
    private val EXACT_RN_SO_NAMES = setOf(
        "libreactnative.so",
        "libreactnativejni.so",
        "libreactnativejnifb.so",
        "libreactnativeblob.so",
        "libreactnativeutilsjni.so",
        "libreact_nativemodule_core.so",
        "libreact_cxxreactpackage.so",
        "libreact_devsupportjni.so",
        "libreact_featureflags.so",
        "libreact_featureflagsjni.so",
        "libreact_newarchdefaults.so",
        "libreact_config.so",
        "libreactconfig.so",
        "libreact_debug.so",
        "libreact_utils.so",
        "libreact_utilities.so",
        "libreact-package-registry.so",
        "libreactperfloggerjni.so",
        "libreactjscexecutor.so",
        "libreactjsexecutor.so",
        "libjscexecutor.so",
        "libjscinstance.so",
        "libhermes_executor.so",
        "libhermes-executor-release.so",
        "libhermes-executor-debug.so",
        "libhermes-executor-common-release.so",
        "libhermes-executor-common-debug.so",
        "libhermesinstancejni.so",
        "libhermestooling.so",
        "libfabricjni.so",
        "libturbomodulejsijni.so",
        "libuimanagerjni.so",
        "librninstance.so",
        "libmapbufferjni.so",
        "libjsijniprofiler.so",
        "libjsinspector.so",
        "libappmodules.so",
        "libruntimeexecutor.so",
        "libjserrorhandler.so"
    )

    /**
     * Strict .so filename prefixes exclusive to React Native (LibChecker-Rules v5 regex matchers).
     */
    private val RN_SO_PREFIXES = arrayOf(
        "libreactnative",
        "libreact_codegen_",
        "libreact_render_",
        "libreact_nativemodule_",
        "libreact_featureflags",
        "librrc_",
        "libhermes-executor",
        "libhermes_executor"
    )

    private val BUNDLE_ASSET_ENTRIES = arrayOf(
        "assets/index.android.bundle",
        "assets/index.bundle",
        "assets/index.mobile.bundle",
        "assets/main.jsbundle"
    )

    private val COMMON_ABIS = arrayOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private val FAST_CHECK_SO_NAMES = arrayOf(
        "libreactnative.so",
        "libreactnativejni.so",
        "libreactnativejnifb.so",
        "libreactnativeblob.so",
        "libreact_nativemodule_core.so",
        "libfabricjni.so",
        "libturbomodulejsijni.so",
        "libhermes_executor.so",
        "libhermes-executor-release.so",
        "libhermesinstancejni.so",
        "libjscexecutor.so",
        "libreactjscexecutor.so",
        "libappmodules.so",
        "librninstance.so"
    )

    private val RN_ACTIVITY_MARKERS = setOf(
        "com.facebook.react.devsupport.DevSettingsActivity",
        "com.facebook.react.ReactActivity"
    )

    private val RN_PROVIDER_MARKERS = setOf(
        "com.reactnativecommunity.webview.RNCWebViewFileProvider"
    )

    private val LANG_SPLIT_REGEX = Regex("^(?:split_)?config\\.([a-z]{2,3})(?:_[a-z0-9]{2,4})?\\.apk$")

    private data class CachedAppEntry(
        val fingerprint: String,
        val label: String,
        val isSystem: Boolean,
        val isReactNative: Boolean
    )

    private val appCache = ConcurrentHashMap<String, CachedAppEntry>()

    private val scanExecutor by lazy {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        Executors.newFixedThreadPool(threads) { r ->
            Thread(r, "XHermes-AppScan").apply { isDaemon = true }
        }
    }

    fun listInstalledAppsJson(context: Context): String {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(0)
        if (apps.isEmpty()) return "[]"

        val activePackages = HashSet<String>(apps.size * 2)
        for (app in apps) {
            activePackages.add(app.packageName)
        }
        appCache.keys.retainAll(activePackages)

        val tasks = apps.map { app ->
            Callable {
                val pkgName = app.packageName
                val sourceDir = app.sourceDir ?: ""
                val sourceMtime = if (sourceDir.isNotEmpty()) File(sourceDir).lastModified() else 0L
                val splitCount = app.splitSourceDirs?.size ?: 0
                val fingerprint = "$RULE_VERSION|$sourceDir|$sourceMtime|$splitCount"

                val cached = appCache[pkgName]
                val entry = if (cached != null && cached.fingerprint == fingerprint) {
                    cached
                } else {
                    val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val label = try {
                        pm.getApplicationLabel(app).toString()
                    } catch (_: Throwable) {
                        pkgName
                    }
                    val isReactNative = isReactNativeApp(pm, app)
                    CachedAppEntry(fingerprint, label, isSystem, isReactNative).also {
                        appCache[pkgName] = it
                    }
                }

                JSONObject().apply {
                    put("label", entry.label)
                    put("packageName", pkgName)
                    put("isSystem", entry.isSystem)
                    put("isSystemApp", entry.isSystem)
                    put("isReactNative", entry.isReactNative)
                }
            }
        }

        val appList = JSONArray()
        try {
            val futures = scanExecutor.invokeAll(tasks)
            for (future in futures) {
                try {
                    appList.put(future.get())
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            for (task in tasks) {
                try {
                    appList.put(task.call())
                } catch (_: Throwable) {}
            }
        }
        return appList.toString()
    }

    fun isReactNativeApp(pm: PackageManager, app: ApplicationInfo): Boolean {
        // 1. Fast directory listing on extracted native libs (<0.1ms)
        val nativeLibDir = app.nativeLibraryDir
        if (nativeLibDir != null) {
            val libDir = File(nativeLibDir)
            if (libDir.exists() && libDir.isDirectory) {
                val files = libDir.list()
                if (files != null) {
                    for (file in files) {
                        if (isStrictRnNativeLib(file.lowercase(Locale.ROOT))) {
                            return true
                        }
                    }
                }
            }
        }

        val isPureSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

        // 2. Check base APK (O(1) asset & common RN .so lookups, plus lib/ directory header scan for user apps)
        val basePath = app.sourceDir
        if (!basePath.isNullOrEmpty()) {
            if (checkApk(basePath, checkNativeEntries = !isPureSystem, scanLibEntries = !isPureSystem)) {
                return true
            }
        }

        if (isPureSystem) return false

        // 3. Check split APKs (skip pure density/language splits like config.xxhdpi / config.tr)
        val splits = app.splitSourceDirs
        if (splits != null) {
            for (split in splits) {
                if (split.isNullOrEmpty()) continue
                val lowerName = File(split).name.lowercase(Locale.ROOT)
                if (isNonCodeConfigSplit(lowerName)) continue
                if (checkApk(split, checkNativeEntries = true, scanLibEntries = true)) {
                    return true
                }
            }
        }

        // 4. LibChecker official component fallback (DevSettingsActivity / RNCWebViewFileProvider)
        //    Fast in-memory PackageManager lookup catches RN apps with custom bundle paths or unusual splits (e.g. Steam).
        if (hasReactNativeManifestComponents(pm, app.packageName)) {
            return true
        }

        return false
    }

    private fun isNonCodeConfigSplit(lowerFileName: String): Boolean {
        if (lowerFileName.contains("arm") || lowerFileName.contains("x86") || lowerFileName.contains("abi")) {
            return false
        }
        if (lowerFileName.contains("dpi") ||
            lowerFileName.contains("tvdpi") ||
            lowerFileName.contains("hdpi") ||
            lowerFileName.contains("mdpi") ||
            lowerFileName.contains("ldpi")
        ) {
            return true
        }
        // Play Store language splits look like "split_config.en.apk", "split_config.tr.apk", "split_config.zh.apk"
        return LANG_SPLIT_REGEX.matches(lowerFileName)
    }

    private fun checkApk(
        apkPath: String,
        checkNativeEntries: Boolean,
        scanLibEntries: Boolean
    ): Boolean {
        val file = File(apkPath)
        if (!file.exists() || !file.canRead()) return false
        return try {
            ZipFile(file).use { zip ->
                // O(1) hash lookups for standard RN JS/Hermes bundle assets
                for (asset in BUNDLE_ASSET_ENTRIES) {
                    if (zip.getEntry(asset) != null) return true
                }
                if (checkNativeEntries) {
                    // O(1) hash lookups for common RN native libraries across ABIs
                    for (abi in COMMON_ABIS) {
                        for (so in FAST_CHECK_SO_NAMES) {
                            if (zip.getEntry("lib/$abi/$so") != null) return true
                        }
                    }
                    // Lightweight ZIP central-directory header scan (no decompression) for any lib/*.so
                    // Catches RN codegen/render/rrc split libraries in both base.apk and ABI splits
                    if (scanLibEntries) {
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            val name = entries.nextElement().name
                            if (name.startsWith("lib/") && name.endsWith(".so")) {
                                val base = name.substringAfterLast('/').lowercase(Locale.ROOT)
                                if (isStrictRnNativeLib(base)) return true
                            }
                        }
                    }
                }
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasReactNativeManifestComponents(pm: PackageManager, packageName: String): Boolean {
        return try {
            val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_PROVIDERS
            @Suppress("DEPRECATION")
            val pkgInfo = pm.getPackageInfo(packageName, flags)
            val activities = pkgInfo.activities
            if (activities != null) {
                for (act in activities) {
                    val name = act.name ?: continue
                    if (RN_ACTIVITY_MARKERS.contains(name) || name.startsWith("com.facebook.react.")) {
                        return true
                    }
                }
            }
            val providers = pkgInfo.providers
            if (providers != null) {
                for (prov in providers) {
                    val name = prov.name ?: continue
                    if (RN_PROVIDER_MARKERS.contains(name) || name.startsWith("com.facebook.react.")) {
                        return true
                    }
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isStrictRnNativeLib(lowerFileName: String): Boolean {
        if (!lowerFileName.endsWith(".so")) return false
        if (EXACT_RN_SO_NAMES.contains(lowerFileName)) return true
        for (prefix in RN_SO_PREFIXES) {
            if (lowerFileName.startsWith(prefix)) return true
        }
        return false
    }
}
