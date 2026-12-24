package net.gokturka.xhermes.module

import android.content.Context
import android.content.res.AssetManager
import net.gokturka.xhermes.util.AtomicFileUtil
import java.io.File
import java.io.InputStream
import java.lang.reflect.Method
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared runtime helpers used by [ModuleEntry] (LibXposed API 101/102 — Vector / LSPosed / NPatch).
 */
object HookSharedHelpers {
    fun isWebViewIsolationActive(): Boolean {
        return ConfigManager.injectWebView && (ConfigManager.blockOriginalBundle || ConfigManager.hollowProcess)
    }

    fun safeDefaultForReturnType(returnType: Class<*>): Any? {
        return when (returnType) {
            java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
            java.lang.Byte.TYPE, java.lang.Byte::class.java -> 0.toByte()
            java.lang.Short.TYPE, java.lang.Short::class.java -> 0.toShort()
            java.lang.Character.TYPE, java.lang.Character::class.java -> '\u0000'
            java.lang.Integer.TYPE, java.lang.Integer::class.java -> 0
            java.lang.Long.TYPE, java.lang.Long::class.java -> 0L
            java.lang.Float.TYPE, java.lang.Float::class.java -> 0f
            java.lang.Double.TYPE, java.lang.Double::class.java -> 0.0
            else -> null
        }
    }

    /**
     * Creates a completed Bolts Task<Void> for blocking ReactHost.start() in Bridgeless RN
     * without returning null (which would NPE callers chaining .continueWith).
     */
    fun createCompletedBoltsTask(classLoader: ClassLoader): Any? {
        val candidates = arrayOf(
            "com.facebook.react.runtime.internal.bolts.Task",
            "bolts.Task",
        )
        for (clsName in candidates) {
            try {
                val taskCls = classLoader.loadClass(clsName)
                val forResult = taskCls.getMethod("forResult", Any::class.java)
                return forResult.invoke(null, null)
            } catch (_: Throwable) {}
        }
        return null
    }

    fun markActivitySuperCalled(activity: Any?) {
        if (activity !is android.app.Activity) return
        try {
            val field = android.app.Activity::class.java.getDeclaredField("mCalled")
            field.isAccessible = true
            field.setBoolean(activity, true)
        } catch (_: Throwable) {}
    }

    fun createOptimizedWebView(activity: android.app.Activity): android.webkit.WebView {
        if (ConfigManager.enableWebViewDebugging) {
            android.webkit.WebView.setWebContentsDebuggingEnabled(true)
            XLog.i("XHermes: WebView debugging enabled.")
        }
        return android.webkit.WebView(activity).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: android.webkit.WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean = false
            }
            webChromeClient = android.webkit.WebChromeClient()

            try {
                android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            } catch (_: Throwable) {}

            setOnTouchListener { _, event -> event.pointerCount > 1 }

            val url = ConfigManager.webViewUrl.trim()
            if (url.isNotEmpty()) {
                XLog.i("XHermes: Loading WebView URL: $url")
                loadUrl(url)
            } else {
                val fallbackHtml = """
                    <html>
                    <body style='background:#1C1B1F;color:#E6E1E5;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;font-family:sans-serif;'>
                        <h2 style='color:#D0BCFF;'>XHermes WebView</h2>
                        <p style='color:#CAC4D0;'>No target WebView URL configured.</p>
                    </body>
                    </html>
                """.trimIndent()
                loadDataWithBaseURL("file:///android_asset/", fallbackHtml, "text/html", "UTF-8", null)
            }
        }
    }

    fun isViewGroupManager(obj: Any?): Boolean {
        var cls: Class<*>? = obj?.javaClass
        while (cls != null) {
            if (cls.name == "com.facebook.react.uimanager.ViewGroupManager") return true
            cls = cls.superclass
        }
        return false
    }

    private fun findAccessibleMethod(clazz: Class<*>, name: String, vararg params: Class<*>): Method {
        var cur: Class<*>? = clazz
        while (cur != null) {
            try {
                val m = cur.getDeclaredMethod(name, *params)
                m.isAccessible = true
                return m
            } catch (_: NoSuchMethodException) {
                cur = cur.superclass
            }
        }
        val m = clazz.getMethod(name, *params)
        m.isAccessible = true
        return m
    }

    private fun writeStreamAtomically(targetFile: File, input: InputStream) {
        AtomicFileUtil.writeStream(targetFile, input, prefix = "xh_asset_")
    }

    fun autoExtractRawAssetIfNeeded(appCtx: Context?, targetFile: File) {
        if (appCtx == null) return
        // Fast string filter BEFORE touching disk (avoids stat() syscall on every FileInputStream in process)
        val pathStr = targetFile.path
        if (!pathStr.contains("/files/raw/")) return
        if (targetFile.exists()) return

        try {
            val fileName = targetFile.name
            val resName = fileName.substringBeforeLast('.').lowercase(Locale.ROOT)

            val rawResId = appCtx.resources.getIdentifier(resName, "raw", appCtx.packageName)
            val targetResId = if (rawResId != 0) rawResId else appCtx.resources.getIdentifier(resName, "drawable", appCtx.packageName)

            if (targetResId != 0) {
                try {
                    appCtx.resources.openRawResource(targetResId).use { input ->
                        writeStreamAtomically(targetFile, input)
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
                        writeStreamAtomically(targetFile, input)
                        XLog.i("Auto-extracted raw asset '$fileName' from APK assets/$path to ${targetFile.absolutePath}")
                        return
                    }
                } catch (_: Exception) {}
            }

            val foundPath = findAssetRecursively(assets, "", fileName)
            if (foundPath != null) {
                assets.open(foundPath).use { input ->
                    writeStreamAtomically(targetFile, input)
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
        NativeFfiBridge.resetJsiState()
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
                    val ctxMethod = findAccessibleMethod(rnHost.javaClass, "getJavaScriptContext")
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

            // Never touch Hermes jsi::Runtime off the JS thread — skip JSI safely if queue is unknown
            if (jsQueueThread == null) {
                XLog.i("XHermes JSI: JSQueueThread unavailable on this RN host; keeping loopback fallback active.")
                return
            }

            val isOnThread = try {
                jsQueueThread.javaClass.getMethod("isOnThread").invoke(jsQueueThread) as? Boolean ?: false
            } catch (_: Throwable) {
                false
            }
            if (isOnThread) {
                NativeFfiBridge.installJsiOnRuntime(runtimePtr)
            } else {
                val latch = CountDownLatch(1)
                val cancelled = AtomicBoolean(false)
                val runOnQueue = jsQueueThread.javaClass.getMethod("runOnQueue", Runnable::class.java)
                runOnQueue.invoke(jsQueueThread, Runnable {
                    if (cancelled.get()) {
                        latch.countDown()
                        return@Runnable
                    }
                    try {
                        NativeFfiBridge.installJsiOnRuntime(runtimePtr)
                    } finally {
                        latch.countDown()
                    }
                })
                val completed = try {
                    latch.await(1500, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                if (!completed) {
                    cancelled.set(true)
                    XLog.w("XHermes JSI install timed out on JS queue; cancelled to avoid stale runtimePtr UAF.")
                }
            }
        } catch (t: Throwable) {
            XLog.w("XHermes JSI install skipped (loopback fallback active): ${t.message}")
        }
    }

    private fun findSourceUrlField(target: Any): java.lang.reflect.Field? {
        var cur: Class<*>? = target.javaClass
        while (cur != null && cur != Any::class.java) {
            for (name in arrayOf("mSourceURL", "sourceURL")) {
                try {
                    val f = cur.getDeclaredField(name)
                    if (f.type == String::class.java) {
                        f.isAccessible = true
                        return f
                    }
                } catch (_: NoSuchFieldException) {}
            }
            cur = cur.superclass
        }
        return null
    }

    fun readSourceUrl(rnHost: Any): String? {
        try {
            val getter = rnHost.javaClass.getMethod("getSourceURL")
            val v = getter.invoke(rnHost) as? String
            if (!v.isNullOrBlank()) return v
        } catch (_: Throwable) {}
        try {
            val v = findSourceUrlField(rnHost)?.get(rnHost) as? String
            if (!v.isNullOrBlank()) return v
        } catch (_: Throwable) {}
        return null
    }

    fun restoreSourceUrl(rnHost: Any, originalSourceUrl: String?): Boolean {
        if (originalSourceUrl.isNullOrBlank()) return false
        var restored = false
        try {
            val field = findSourceUrlField(rnHost)
            if (field != null) {
                field.set(rnHost, originalSourceUrl)
                restored = true
            }
        } catch (_: Throwable) {}
        // Also restore cached mSourceURL on BridgelessReactContext / ReactContext if referenced
        try {
            var cur: Class<*>? = rnHost.javaClass
            while (cur != null && cur != Any::class.java) {
                for (ctxFieldName in arrayOf("mBridgelessReactContext", "mReactContext")) {
                    try {
                        val cf = cur.getDeclaredField(ctxFieldName)
                        cf.isAccessible = true
                        val ctxObj = cf.get(rnHost)
                        if (ctxObj != null) {
                            findSourceUrlField(ctxObj)?.set(ctxObj, originalSourceUrl)
                        }
                    } catch (_: Throwable) {}
                }
                cur = cur.superclass
            }
        } catch (_: Throwable) {}
        return restored || readSourceUrl(rnHost) == originalSourceUrl
    }

    private fun invokeLoadScriptFromFile(
        catalystInstance: Any,
        path: String,
        loadSynchronously: Boolean,
        originalSourceUrl: String? = null,
    ) {
        val fileLoadMethod = findAccessibleMethod(
            catalystInstance.javaClass,
            "loadScriptFromFile",
            String::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType!!
        )
        // Preserve readable script path in stack traces when we can restore mSourceURL afterwards;
        // if mSourceURL is obfuscated/unlocatable, pass originalSourceUrl directly so local assets never break.
        val canRestoreField = originalSourceUrl != null && findSourceUrlField(catalystInstance) != null
        val sourceUrlArg = if (canRestoreField) path else (originalSourceUrl ?: path)
        try {
            fileLoadMethod.invoke(catalystInstance, path, sourceUrlArg, loadSynchronously)
        } finally {
            if (originalSourceUrl != null) {
                restoreSourceUrl(catalystInstance, originalSourceUrl)
            }
        }
    }

    private fun invokeBridgelessFileLoad(
        reactInstance: Any,
        jsBundleLoaderClass: Class<*>,
        path: String,
        originalSourceUrl: String? = null,
    ) {
        val createFileLoaderMethod = findAccessibleMethod(
            jsBundleLoaderClass,
            "createFileLoader",
            String::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType!!
        )
        val canRestoreField = originalSourceUrl != null && findSourceUrlField(reactInstance) != null
        val sourceUrlArg = if (canRestoreField) path else (originalSourceUrl ?: path)
        val loader = createFileLoaderMethod.invoke(null, path, sourceUrlArg, false)
        val loadMethod = findAccessibleMethod(reactInstance.javaClass, "loadJSBundle", jsBundleLoaderClass)
        try {
            loadMethod.invoke(reactInstance, loader)
        } finally {
            if (originalSourceUrl != null) {
                restoreSourceUrl(reactInstance, originalSourceUrl)
            }
        }
    }

    fun doPreInjection(
        appCtx: Context?,
        catalystInstance: Any,
        loadSynchronously: Boolean,
        originalSourceUrl: String? = null,
    ) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(catalystInstance)
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null) {
                invokeLoadScriptFromFile(catalystInstance, preludePath, loadSynchronously, originalSourceUrl)
                XLog.i("XHermes: (Legacy) Injected Hermes runtime prelude (__XHermes).")
            }
        } catch (t: Throwable) {
            XLog.e("Legacy prelude / before_bundle library injection failed", t)
        }

        val prePath = ConfigManager.preScriptPath
        if (ConfigManager.preScriptEnabled && prePath != null) {
            try {
                XLog.i("XHermes: (Legacy) Loading pre-injection JS payload: $prePath")
                invokeLoadScriptFromFile(catalystInstance, prePath, loadSynchronously, originalSourceUrl)
            } catch (t: Throwable) {
                XLog.e("Legacy pre-injection failed", t)
            }
        }
    }

    fun doPostInjection(
        appCtx: Context?,
        catalystInstance: Any,
        loadSynchronously: Boolean,
        originalSourceUrl: String? = null,
    ) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            // Always run lightweight post-bootstrap so REPL & pre-script onEvent pollers start after InitializeCore
            val bootstrapPath = appCtx?.let { ConfigManager.writePostBootstrapFile(it) }
            if (bootstrapPath != null) {
                invokeLoadScriptFromFile(catalystInstance, bootstrapPath, loadSynchronously, originalSourceUrl)
            }
        } catch (t: Throwable) {
            XLog.e("Legacy post-bootstrap / after_bundle library injection failed", t)
        }

        val postPath = ConfigManager.postScriptPath
        if (ConfigManager.postScriptEnabled && postPath != null) {
            try {
                XLog.i("XHermes: (Legacy) Loading post-injection JS payload: $postPath")
                invokeLoadScriptFromFile(catalystInstance, postPath, loadSynchronously, originalSourceUrl)
            } catch (t: Throwable) {
                XLog.e("Legacy post-injection failed", t)
            }
        }
    }

    fun doPreInjectionBridgeless(
        appCtx: Context?,
        reactInstance: Any,
        jsBundleLoaderClass: Class<*>,
        originalSourceUrl: String? = null,
    ) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(reactInstance)
            val preludePath = appCtx?.let { ConfigManager.writeHermesPreludeFile(it) }
            if (preludePath != null) {
                invokeBridgelessFileLoad(reactInstance, jsBundleLoaderClass, preludePath, originalSourceUrl)
                XLog.i("XHermes: (Bridgeless) Injected Hermes runtime prelude (__XHermes).")
            }
        } catch (t: Throwable) {
            XLog.e("Bridgeless prelude / before_bundle library injection failed", t)
        }

        val prePath = ConfigManager.preScriptPath
        if (ConfigManager.preScriptEnabled && prePath != null) {
            try {
                XLog.i("XHermes: (Bridgeless) Loading pre-injection JS payload: $prePath")
                invokeBridgelessFileLoad(reactInstance, jsBundleLoaderClass, prePath, originalSourceUrl)
            } catch (t: Throwable) {
                XLog.e("Bridgeless pre-injection failed", t)
            }
        }
    }

    fun doPostInjectionBridgeless(
        appCtx: Context?,
        reactInstance: Any,
        jsBundleLoaderClass: Class<*>,
        originalSourceUrl: String? = null,
    ) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            // Always run lightweight post-bootstrap so REPL & pre-script onEvent pollers start after InitializeCore
            val bootstrapPath = appCtx?.let { ConfigManager.writePostBootstrapFile(it) }
            if (bootstrapPath != null) {
                invokeBridgelessFileLoad(reactInstance, jsBundleLoaderClass, bootstrapPath, originalSourceUrl)
            }
        } catch (t: Throwable) {
            XLog.e("Bridgeless post-bootstrap / after_bundle library injection failed", t)
        }

        val postPath = ConfigManager.postScriptPath
        if (ConfigManager.postScriptEnabled && postPath != null) {
            try {
                XLog.i("XHermes: (Bridgeless) Loading post-injection JS payload: $postPath")
                invokeBridgelessFileLoad(reactInstance, jsBundleLoaderClass, postPath, originalSourceUrl)
            } catch (t: Throwable) {
                XLog.e("Bridgeless post-injection failed", t)
            }
        }
    }
}
