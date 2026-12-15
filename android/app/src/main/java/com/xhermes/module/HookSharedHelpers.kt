package com.xhermes.module

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shared runtime helpers used by both [ModuleEntry] (LibXposed API 102)
 * and [LSPatchEntry] (Legacy Xposed API 82) so hook logic stays 100% identical.
 */
object HookSharedHelpers {
    fun isWebViewIsolationActive(): Boolean {
        return ConfigManager.injectWebView && (ConfigManager.blockOriginalBundle || ConfigManager.hollowProcess)
    }

    fun safeDefaultForReturnType(returnType: Class<*>): Any? {
        return when (returnType) {
            java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
            java.lang.Integer.TYPE, java.lang.Integer::class.java -> 0
            java.lang.Long.TYPE, java.lang.Long::class.java -> 0L
            java.lang.Float.TYPE, java.lang.Float::class.java -> 0f
            java.lang.Double.TYPE, java.lang.Double::class.java -> 0.0
            else -> null
        }
    }

    fun autoExtractRawAssetIfNeeded(appCtx: Context?, targetFile: File) {
        if (appCtx == null || targetFile.exists()) return
        val pathStr = targetFile.absolutePath
        if (!pathStr.contains("/files/raw/")) return

        try {
            val fileName = targetFile.name
            val resName = fileName.substringBeforeLast('.').lowercase()

            val rawResId = appCtx.resources.getIdentifier(resName, "raw", appCtx.packageName)
            val targetResId = if (rawResId != 0) rawResId else appCtx.resources.getIdentifier(resName, "drawable", appCtx.packageName)

            if (targetResId != 0) {
                try {
                    appCtx.resources.openRawResource(targetResId).use { input ->
                        targetFile.parentFile?.mkdirs()
                        targetFile.outputStream().use { output -> input.copyTo(output) }
                        try { targetFile.deleteOnExit() } catch (_: Throwable) {}
                        XLog.i("Auto-extracted raw asset '$fileName' from Android res/raw (ID: $targetResId) to ${targetFile.absolutePath}")
                        return
                    }
                } catch (e: Exception) {
                    XLog.w("Failed opening raw resource $targetResId: " + e.message)
                }
            }

            val assets = appCtx.assets
            val slashConverted = fileName.replace('_', '/')
            val candidatePaths = mutableListOf(
                fileName,
                "raw/$fileName",
                "assets/$fileName",
                slashConverted,
                "assets/$slashConverted",
                "raw/$slashConverted"
            )

            if (fileName.contains("_")) {
                val baseName = fileName.split("_").last()
                candidatePaths.add(baseName)
                candidatePaths.add("raw/$baseName")
                candidatePaths.add("assets/$baseName")
                candidatePaths.add("assets/emojis/$baseName")
                candidatePaths.add("assets/animations/$baseName")
            }

            for (path in candidatePaths.distinct()) {
                try {
                    assets.open(path).use { input ->
                        targetFile.parentFile?.mkdirs()
                        targetFile.outputStream().use { output -> input.copyTo(output) }
                        XLog.i("Auto-extracted raw asset '$fileName' from APK assets/$path to ${targetFile.absolutePath}")
                        return
                    }
                } catch (_: Exception) {}
            }

            val foundPath = findAssetRecursively(assets, "", fileName)
            if (foundPath != null) {
                assets.open(foundPath).use { input ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.outputStream().use { output -> input.copyTo(output) }
                    XLog.i("Recursively auto-extracted raw asset '$fileName' from APK assets/$foundPath to ${targetFile.absolutePath}")
                }
            }
        } catch (t: Throwable) {
            XLog.w("Failed auto-extracting asset ${targetFile.name}: " + t.message)
        }
    }

    fun findAssetStreamInMemory(assets: AssetManager, fileName: String): InputStream? {
        val slashConverted = fileName.replace('_', '/')
        val candidatePaths = mutableListOf(
            fileName,
            "raw/$fileName",
            "assets/$fileName",
            slashConverted,
            "assets/$slashConverted",
            "raw/$slashConverted"
        )

        if (fileName.contains("_")) {
            val baseName = fileName.split("_").last()
            candidatePaths.add(baseName)
            candidatePaths.add("raw/$baseName")
            candidatePaths.add("assets/$baseName")
            candidatePaths.add("assets/animations/$baseName")
        }

        for (path in candidatePaths.distinct()) {
            try {
                return assets.open(path)
            } catch (_: Exception) {}
        }

        val foundPath = findAssetRecursively(assets, "", fileName)
        if (foundPath != null) {
            try {
                return assets.open(foundPath)
            } catch (_: Exception) {}
        }
        return null
    }

    fun findAssetRecursively(assets: AssetManager, dir: String, targetName: String): String? {
        try {
            val list = assets.list(dir) ?: return null
            val baseTarget = targetName.substringAfterLast('_').substringAfterLast('/')
            for (file in list) {
                val subPath = if (dir.isEmpty()) file else "$dir/$file"
                if (file.equals(targetName, ignoreCase = true) || file.equals(baseTarget, ignoreCase = true)) {
                    return subPath
                }
                if (!file.contains(".")) {
                    val res = findAssetRecursively(assets, subPath, targetName)
                    if (res != null) return res
                }
            }
        } catch (_: Exception) {}
        return null
    }

    fun tryInstallJsiBridge(rnHost: Any) {
        if (!NativeFfiBridge.isNativeLoaded) return
        try {
            var runtimePtr = 0L
            try {
                val holder = rnHost.javaClass.getMethod("getJavaScriptContextHolder").invoke(rnHost)
                if (holder != null) {
                    val ptr = holder.javaClass.getMethod("get").invoke(holder) as? Long ?: 0L
                    if (ptr != 0L) runtimePtr = ptr
                }
            } catch (_: Throwable) {}

            if (runtimePtr == 0L) {
                try {
                    val ctxMethod = rnHost.javaClass.getDeclaredMethod("getJavaScriptContext")
                    ctxMethod.isAccessible = true
                    val ptr = ctxMethod.invoke(rnHost) as? Long ?: 0L
                    if (ptr != 0L) runtimePtr = ptr
                } catch (_: Throwable) {}
            }

            if (runtimePtr == 0L) {
                XLog.i("XHermes JSI: JavaScriptContextHolder pointer unavailable; loopback fallback active.")
                return
            }

            var jsQueueThread: Any? = null
            try {
                val qCfg = rnHost.javaClass.getMethod("getReactQueueConfiguration").invoke(rnHost)
                if (qCfg != null) {
                    jsQueueThread = qCfg.javaClass.getMethod("getJSQueueThread").invoke(qCfg)
                }
            } catch (_: Throwable) {}

            if (jsQueueThread != null) {
                val isOnThread = try {
                    jsQueueThread.javaClass.getMethod("isOnThread").invoke(jsQueueThread) as? Boolean ?: false
                } catch (_: Throwable) {
                    false
                }
                if (isOnThread) {
                    NativeFfiBridge.installJsiOnRuntime(runtimePtr)
                } else {
                    val latch = CountDownLatch(1)
                    val runOnQueue = jsQueueThread.javaClass.getMethod("runOnQueue", Runnable::class.java)
                    runOnQueue.invoke(jsQueueThread, Runnable {
                        try {
                            NativeFfiBridge.installJsiOnRuntime(runtimePtr)
                        } finally {
                            latch.countDown()
                        }
                    })
                    latch.await(1500, TimeUnit.MILLISECONDS)
                }
            } else {
                NativeFfiBridge.installJsiOnRuntime(runtimePtr)
            }
        } catch (t: Throwable) {
            XLog.w("XHermes JSI install skipped (loopback fallback active): ${t.message}")
        }
    }

    fun doPreInjection(appCtx: Context?, catalystInstance: Any, loadSynchronously: Boolean) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(catalystInstance)
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null) {
                val fileLoadMethod = catalystInstance.javaClass.getDeclaredMethod(
                    "loadScriptFromFile",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                fileLoadMethod.invoke(catalystInstance, preludePath, preludePath, loadSynchronously)
                XLog.i("XHermes: (Legacy) Injected Hermes runtime prelude (__XHermes).")
            }
        } catch (t: Throwable) {
            XLog.e("Legacy prelude / before_bundle library injection failed", t)
        }

        if (ConfigManager.preScriptEnabled && ConfigManager.preScriptPath != null) {
            try {
                XLog.i("XHermes: (Legacy) Loading pre-injection JS payload: " + ConfigManager.preScriptPath)
                val fileLoadMethod = catalystInstance.javaClass.getDeclaredMethod(
                    "loadScriptFromFile",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                fileLoadMethod.invoke(catalystInstance, ConfigManager.preScriptPath, ConfigManager.preScriptPath, loadSynchronously)
            } catch (t: Throwable) {
                XLog.e("Legacy pre-injection failed", t)
            }
        }
    }

    fun doPostInjection(appCtx: Context?, catalystInstance: Any, loadSynchronously: Boolean) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null && ConfigManager.dynamicLibrariesEnabled && ConfigManager.dynamicLibraries.any { it.loadStage == "after_bundle" }) {
                val fileLoadMethod = catalystInstance.javaClass.getDeclaredMethod(
                    "loadScriptFromFile",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                fileLoadMethod.invoke(catalystInstance, preludePath, preludePath, loadSynchronously)
            }
        } catch (t: Throwable) {
            XLog.e("Legacy after_bundle library injection failed", t)
        }

        if (ConfigManager.postScriptEnabled && ConfigManager.postScriptPath != null) {
            try {
                XLog.i("XHermes: (Legacy) Loading post-injection JS payload: " + ConfigManager.postScriptPath)
                val fileLoadMethod = catalystInstance.javaClass.getDeclaredMethod(
                    "loadScriptFromFile",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                fileLoadMethod.invoke(catalystInstance, ConfigManager.postScriptPath, ConfigManager.postScriptPath, loadSynchronously)
            } catch (t: Throwable) {
                XLog.e("Legacy post-injection failed", t)
            }
        }
    }

    fun doPreInjectionBridgeless(appCtx: Context?, reactInstance: Any, jsBundleLoaderClass: Class<*>) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(reactInstance)
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null) {
                val createFileLoaderMethod = jsBundleLoaderClass.getDeclaredMethod(
                    "createFileLoader",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                val preludeLoader = createFileLoaderMethod.invoke(null, preludePath, preludePath, false)
                val loadMethod = reactInstance.javaClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)
                loadMethod.invoke(reactInstance, preludeLoader)
                XLog.i("XHermes: (Bridgeless) Injected Hermes runtime prelude (__XHermes).")
            }
        } catch (t: Throwable) {
            XLog.e("Bridgeless prelude / before_bundle library injection failed", t)
        }

        if (ConfigManager.preScriptEnabled && ConfigManager.preScriptPath != null) {
            try {
                XLog.i("XHermes: (Bridgeless) Loading pre-injection JS payload: " + ConfigManager.preScriptPath)
                val createFileLoaderMethod = jsBundleLoaderClass.getDeclaredMethod(
                    "createFileLoader",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                val beforeLoader = createFileLoaderMethod.invoke(null, ConfigManager.preScriptPath, ConfigManager.preScriptPath, false)
                val loadMethod = reactInstance.javaClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)
                loadMethod.invoke(reactInstance, beforeLoader)
            } catch (t: Throwable) {
                XLog.e("Bridgeless pre-injection failed", t)
            }
        }
    }

    fun doPostInjectionBridgeless(appCtx: Context?, reactInstance: Any, jsBundleLoaderClass: Class<*>) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null && ConfigManager.dynamicLibrariesEnabled && ConfigManager.dynamicLibraries.any { it.loadStage == "after_bundle" }) {
                val createFileLoaderMethod = jsBundleLoaderClass.getDeclaredMethod(
                    "createFileLoader",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                val preludeLoader = createFileLoaderMethod.invoke(null, preludePath, preludePath, false)
                val loadMethod = reactInstance.javaClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)
                loadMethod.invoke(reactInstance, preludeLoader)
            }
        } catch (t: Throwable) {
            XLog.e("Bridgeless after_bundle library injection failed", t)
        }

        if (ConfigManager.postScriptEnabled && ConfigManager.postScriptPath != null) {
            try {
                XLog.i("XHermes: (Bridgeless) Loading post-injection JS payload: " + ConfigManager.postScriptPath)
                val createFileLoaderMethod = jsBundleLoaderClass.getDeclaredMethod(
                    "createFileLoader",
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType
                )
                val customLoader = createFileLoaderMethod.invoke(null, ConfigManager.postScriptPath, ConfigManager.postScriptPath, false)
                val loadMethod = reactInstance.javaClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)
                loadMethod.invoke(reactInstance, customLoader)
            } catch (t: Throwable) {
                XLog.e("Bridgeless post-injection failed", t)
            }
        }
    }
}
