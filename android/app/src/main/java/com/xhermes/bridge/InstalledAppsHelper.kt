package com.xhermes.bridge

import android.content.Context
import android.content.pm.ApplicationInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Enumerates installed Android applications and detects React Native apps
 * using LibChecker-Rules-Bundle native library & APK asset signatures
 * (supporting both monolithic APKs and Play Store split APKs).
 */
object InstalledAppsHelper {
    private val RN_NATIVE_TOKENS = arrayOf(
        "libreactnative", "libreact_native", "libreactnativejni", "libreactnativeblob",
        "libreactnativeorig", "libhermes", "libhermes-executor", "libhermes_executor",
        "libjsc", "libjscexecutor", "libyoga", "libjsi", "libfabricjni",
        "libturbomodulejsijni", "libreactnativeutils", "libreactnativejsi", "libfolly_json"
    )

    fun listInstalledAppsJson(context: Context): String {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(0)
        val appList = JSONArray()

        for (app in apps) {
            val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = pm.getApplicationLabel(app).toString()
            val pkgName = app.packageName
            val isReactNative = isReactNativeApp(app)

            appList.put(
                JSONObject().apply {
                    put("label", label)
                    put("packageName", pkgName)
                    put("isSystem", isSystem)
                    put("isReactNative", isReactNative)
                }
            )
        }
        return appList.toString()
    }

    fun isReactNativeApp(app: ApplicationInfo): Boolean {
        val nativeLibDir = app.nativeLibraryDir
        if (nativeLibDir != null) {
            val libDir = File(nativeLibDir)
            if (libDir.exists() && libDir.isDirectory) {
                val files = libDir.list()
                if (files != null) {
                    for (file in files) {
                        if (isLibCheckerRnNativeLib(file.lowercase(Locale.ROOT))) {
                            return true
                        }
                    }
                }
            }
        }

        val apkPaths = ArrayList<String>()
        app.sourceDir?.let { apkPaths.add(it) }
        app.splitSourceDirs?.forEach { split ->
            if (!split.isNullOrEmpty()) apkPaths.add(split)
        }

        for (apkPath in apkPaths) {
            if (zipContainsRnSignature(apkPath)) {
                return true
            }
        }

        return false
    }

    private fun zipContainsRnSignature(apkPath: String): Boolean {
        return try {
            ZipFile(File(apkPath)).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entryName = entries.nextElement().name.lowercase(Locale.ROOT)
                    if (entryName == "assets/index.android.bundle" ||
                        entryName == "assets/index.bundle" ||
                        entryName == "assets/index.mobile.bundle" ||
                        entryName.contains("libreactnative") ||
                        entryName.contains("libhermes")
                    ) {
                        return true
                    }
                }
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isLibCheckerRnNativeLib(fileName: String): Boolean {
        for (token in RN_NATIVE_TOKENS) {
            if (fileName.contains(token)) return true
        }
        return false
    }
}
