package com.xhermes.module

import android.app.Activity
import android.app.Application
import android.content.Context
import android.webkit.WebView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object LSPatchHookGuard {
    // Re-entrancy depth counter kept elevated across beforeHookedMethod -> original -> afterHookedMethod
    val depth: ThreadLocal<Int> = ThreadLocal.withInitial { 0 }
}

class LSPatchEntry : IXposedHookLoadPackage {
    @Volatile
    private var applicationAttachHookInstalled = false
    @Volatile
    private var applicationContextReady = false
    @Volatile
    private var packageName: String? = null
    @Volatile
    private var savedAppContext: Context? = null

    private val rnHooksInstalled = AtomicBoolean(false)
    private val soLoaderHookInstalled = AtomicBoolean(false)
    private val hookedActivityClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())
    private val hookedProviderClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    private val webViewsLock = Any()
    private val activityWebViews = WeakHashMap<Activity, WebView>()

    private fun getWebViewFor(obj: Any?): WebView? {
        val activity = (obj as? Activity) ?: try {
            obj?.javaClass?.getMethod("getActivity")?.invoke(obj) as? Activity
        } catch (_: Throwable) { null }
        synchronized(webViewsLock) {
            if (activity != null) return activityWebViews[activity]
            return activityWebViews.values.firstOrNull()
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam?) {
        if (lpparam == null || !lpparam.isFirstApplication) return
        val pkg = lpparam.packageName

        // Never hook System Server
        if (pkg == "android") return

        // 1. If loading our own app, hook ModuleStatus self-scope probe AND mark SharedPreferences
        if (pkg == "com.xhermes") {
            try {
                XposedHelpers.findAndHookMethod(
                    "com.xhermes.ModuleStatus",
                    lpparam.classLoader,
                    "isSelfHooked",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = true
                        }
                    }
                )
                XposedHelpers.findAndHookMethod(
                    "com.xhermes.ModuleStatus",
                    lpparam.classLoader,
                    "getFrameworkInfo",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = "Xposed / LSPatch (API 82)"
                        }
                    }
                )
                XLog.i("Self-scope ModuleStatus hook installed for com.xhermes (LSPatch).")
            } catch (t: Throwable) {
                XLog.e("Failed to hook ModuleStatus (LSPatch)", t)
            }
            try {
                XposedHelpers.findAndHookMethod(
                    Application::class.java,
                    "attach",
                    Context::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            try {
                                val ctx = (param.thisObject as? Context)
                                    ?: (param.args.getOrNull(0) as? Context)
                                ctx?.let {
                                    val appCtx = it.applicationContext ?: it
                                    val prefs = appCtx.getSharedPreferences("com.xhermes_module_status", Context.MODE_PRIVATE)
                                    prefs.edit().putBoolean("module_active", true).putLong("last_active_ts", System.currentTimeMillis()).apply()
                                    XLog.i("Module active flag written to SharedPreferences (LSPatch).")
                                }
                            } catch (t: Throwable) {
                                XLog.e("Failed to write module active flag (LSPatch)", t)
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                XLog.e("Failed to install self-activation hook (LSPatch)", t)
            }
            return
        }

        packageName = pkg
        installApplicationAttachHook()
    }

    @Synchronized
    private fun installApplicationAttachHook() {
        if (applicationAttachHookInstalled) return
        applicationAttachHookInstalled = true
        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "attach",
                Context::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            var ctx: Context? = null
                            if (param.thisObject is Context) {
                                ctx = param.thisObject as Context
                            } else if (param.args != null && param.args.isNotEmpty() && param.args[0] is Context) {
                                ctx = param.args[0] as Context
                            }
                            ctx?.let { onApplicationContextReady(it) }
                        } catch (t: Throwable) {
                            XLog.e("Application.attach post-hook failed (LSPatch)", t)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XLog.e("Could not hook Application.attach (LSPatch)", t)
        }
    }

    @Synchronized
    private fun onApplicationContextReady(context: Context) {
        if (applicationContextReady) return
        applicationContextReady = true
        val appContext = context.applicationContext ?: context
        savedAppContext = appContext
        val classLoader = appContext.classLoader
        val resolvedPkg = appContext.packageName?.takeIf { it.isNotBlank() } ?: (packageName ?: "")
        packageName = resolvedPkg

        val enabled = ConfigManager.loadConfig(appContext, resolvedPkg, null)

        // Register this package as hooked asynchronously so Application.attach never stalls
        Thread({
            try {
                val uri = android.net.Uri.parse("content://com.xhermes.provider/register_hook")
                val values = android.content.ContentValues().apply {
                    put("package_name", resolvedPkg)
                }
                appContext.contentResolver.insert(uri, values)
                XLog.i("Registered hooked package '$resolvedPkg' via ContentProvider (LSPatch).")
            } catch (t: Throwable) {
                XLog.w("Could not register hook via ContentProvider in LSPatch", t)
            }
        }, "XHermesRegisterHookLSPatch").apply { isDaemon = true }.start()

        if (!enabled) {
            XLog.i("XHermes", "Target app is not enabled in settings. Skipping hooks (LSPatch).")
            return
        }

        try {
            allowLoopbackCleartextForFfi(classLoader)
            ConfigManager.loadLibrariesForStage("early")
        } catch (t: Throwable) {
            XLog.e("XHermes", "Early dynamic library loading failed (LSPatch)", t)
        }

        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("XHermes", "Hollow Process enabled - Installing pre-instantiation & ContentProvider hooks (LSPatch)...")
                setupActivityInstantiateHook(classLoader)
                hookContentProvidersForHollowing(classLoader)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Failed to setup Hollow Process hooks (LSPatch)", t)
            }
        }

        try {
            XLog.i("XHermes", "Initializing React Native hooks (LSPatch)...")
            val hooked = hookReactNative(classLoader)
            if (!hooked) {
                XLog.i("XHermes", "Direct React Native hooks did not match yet (LSPatch). Listening for SoLoader...")
                setupSoLoaderHook(classLoader)
            }
        } catch (t: Throwable) {
            XLog.e("XHermes", "Direct React Native hooks failed (LSPatch). Listening for SoLoader...", t)
            setupSoLoaderHook(classLoader)
        }

        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("XHermes", "Initializing Application onCreate hooks for Hollow Process (LSPatch)...")
                val targetAppClass = appContext.applicationInfo?.className ?: "android.app.Application"
                hookApplicationOnCreate(classLoader, targetAppClass)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Application onCreate hook failed (LSPatch)", t)
            }
        }

        try {
            XLog.i("XHermes", "Initializing Activity WebView hooks (LSPatch)...")
            hookActivityForWebView(classLoader)
        } catch (t: Throwable) {
            XLog.e("XHermes", "Activity WebView hook failed (LSPatch)", t)
        }
    }

    private fun allowLoopbackCleartextForFfi(classLoader: ClassLoader) {
        val policyClassNames = arrayOf(
            "android.security.NetworkSecurityPolicy",
            "libcore.net.NetworkSecurityPolicy",
        )
        for (clsName in policyClassNames) {
            try {
                XposedHelpers.findAndHookMethod(
                    clsName,
                    classLoader,
                    "isCleartextTrafficPermitted",
                    String::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val host = param.args.getOrNull(0) as? String
                            if (host == "127.0.0.1" || host == "localhost") {
                                param.result = true
                            }
                        }
                    }
                )
                XLog.i("Loopback cleartext permission hook installed on $clsName (LSPatch).")
            } catch (_: Throwable) {}
        }
    }

    private fun setupActivityInstantiateHook(classLoader: ClassLoader) {
        try {
            val instrumentationClass = XposedHelpers.findClass("android.app.Instrumentation", classLoader)
            for (method in instrumentationClass.declaredMethods) {
                if (method.name == "newActivity") {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val args = param.args
                                if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                    hookActivityHierarchyMethods(args[0] as ClassLoader, args[1] as String)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (t: Throwable) {
            XLog.w("XHermes", "Failed to hook Instrumentation.newActivity (LSPatch): " + t.message)
        }

        try {
            val appComponentFactoryClass = XposedHelpers.findClass("android.app.AppComponentFactory", classLoader)
            for (method in appComponentFactoryClass.declaredMethods) {
                if (method.name == "instantiateActivity") {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val args = param.args
                                if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                    hookActivityHierarchyMethods(args[0] as ClassLoader, args[1] as String)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (t: Throwable) {
            XLog.w("XHermes", "Failed to hook AppComponentFactory.instantiateActivity (LSPatch): " + t.message)
        }
    }

    private fun hookActivityHierarchyMethods(classLoader: ClassLoader, className: String) {
        try {
            var currentClass: Class<*>? = XposedHelpers.findClass(className, classLoader)
            while (currentClass != null && currentClass != Any::class.java && currentClass != Activity::class.java) {
                val cls = currentClass
                currentClass = cls.superclass
                val clsName = cls.name
                if (clsName.startsWith("android.") || clsName.startsWith("androidx.")) continue
                if (!hookedActivityClasses.add(cls)) continue

                try {
                    for (m in cls.declaredMethods) {
                        val mName = m.name
                        if (Modifier.isStatic(m.modifiers) || Modifier.isAbstract(m.modifiers) ||
                            mName == "<init>" || mName == "<clinit>"
                        ) {
                            continue
                        }
                        if (mName == "createReactActivityDelegate" || mName == "getActivityDelegate" || mName == "getMainComponentName") {
                            try {
                                XposedBridge.hookMethod(m, object : XC_MethodHook() {
                                    override fun beforeHookedMethod(param: MethodHookParam) {
                                        if (ConfigManager.hollowProcess) {
                                            XLog.i("XHermes", "Bypassed $clsName.$mName (LSPatch - Hollow Shell).")
                                            param.result = handleDelegateBypass(m, param.args, param.thisObject)
                                        }
                                    }
                                })
                            } catch (_: Throwable) {}
                        } else {
                            try {
                                XposedBridge.hookMethod(m, object : XC_MethodHook() {
                                    override fun afterHookedMethod(param: MethodHookParam) {
                                        if (ConfigManager.hollowProcess && param.hasThrowable()) {
                                            XLog.w("XHermes", "Suppressed $clsName.$mName exception in Hollow Mode (LSPatch): " + param.throwable?.message)
                                            if (mName == "onCreate") {
                                                HookSharedHelpers.markActivitySuperCalled(param.thisObject)
                                            }
                                            param.throwable = null
                                            param.result = handleDelegateBypass(m, param.args, param.thisObject)
                                        }
                                    }
                                })
                            } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun hookContentProvidersForHollowing(classLoader: ClassLoader) {
        try {
            val cpClass = XposedHelpers.findClass("android.content.ContentProvider", classLoader)
            val providerInfoClass = XposedHelpers.findClass("android.content.pm.ProviderInfo", classLoader)
            XposedHelpers.findAndHookMethod(
                cpClass,
                "attachInfo",
                Context::class.java,
                providerInfoClass,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (ConfigManager.hollowProcess) {
                            val concreteClass = param.thisObject?.javaClass
                            val pkg = concreteClass?.`package`?.name ?: ""
                            val isSystemOrWebView = pkg.startsWith("com.xhermes") ||
                                pkg.startsWith("android.") ||
                                pkg.startsWith("androidx.") ||
                                pkg.contains("webview", ignoreCase = true)
                            if (!isSystemOrWebView && concreteClass != null && hookedProviderClasses.add(concreteClass)) {
                                var cur: Class<*>? = concreteClass
                                while (cur != null && cur != cpClass && cur != Any::class.java) {
                                    try {
                                        val onCreateMethod = cur.getDeclaredMethod("onCreate")
                                        if (!Modifier.isAbstract(onCreateMethod.modifiers)) {
                                            val ownerName = concreteClass.name
                                            XposedBridge.hookMethod(onCreateMethod, object : XC_MethodHook() {
                                                override fun beforeHookedMethod(innerParam: MethodHookParam) {
                                                    XLog.i("Aggressive Hollowing - Bypassed ContentProvider.onCreate ($ownerName - LSPatch)")
                                                    innerParam.result = true
                                                }
                                            })
                                            break
                                        }
                                    } catch (_: NoSuchMethodException) {
                                        cur = cur.superclass
                                    } catch (_: Throwable) {
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            )
            XLog.i("ContentProvider hollowing hook installed successfully via attachInfo (LSPatch).")
        } catch (t: Throwable) {
            XLog.e("Failed to hook ContentProvider.attachInfo for hollowing (LSPatch)", t)
        }
    }

    private fun handleDelegateBypass(method: Method, args: Array<out Any?>?, thisObj: Any?): Any? {
        val methodName = method.name
        val returnType = method.returnType

        if ((methodName == "onKeyDown" || methodName == "onKeyUp") && args != null && args.isNotEmpty()) {
            val keyCode = args[0] as? Int ?: 0
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                if (methodName == "onKeyDown") {
                    val webView = getWebViewFor(thisObj)
                    if (webView != null && webView.canGoBack()) {
                        webView.post { webView.goBack() }
                    } else {
                        val activity = (thisObj as? Activity)
                            ?: try {
                                thisObj?.javaClass?.getMethod("getActivity")?.invoke(thisObj) as? Activity
                            } catch (_: Throwable) { null }
                        activity?.finish()
                    }
                }
                return if (returnType == java.lang.Boolean.TYPE || returnType == java.lang.Boolean::class.java) true else null
            }
        }

        if (methodName == "onBackPressed") {
            val webView = getWebViewFor(thisObj)
            if (webView != null && webView.canGoBack()) {
                webView.post { webView.goBack() }
                return if (returnType == java.lang.Boolean.TYPE || returnType == java.lang.Boolean::class.java) true else null
            }
            val activity = (thisObj as? Activity)
                ?: try {
                    thisObj?.javaClass?.getMethod("getActivity")?.invoke(thisObj) as? Activity
                } catch (_: Throwable) { null }
            activity?.finish()
            return if (returnType == java.lang.Boolean.TYPE || returnType == java.lang.Boolean::class.java) true else null
        }

        return HookSharedHelpers.safeDefaultForReturnType(returnType)
    }

    private fun hookReactNative(classLoader: ClassLoader): Boolean {
        if (rnHooksInstalled.get()) return true

        try {
            val reactActivityClass = XposedHelpers.findClass("com.facebook.react.ReactActivity", classLoader)
            for (method in reactActivityClass.declaredMethods) {
                if (method.name == "createReactActivityDelegate" || method.name == "getMainComponentName") {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (ConfigManager.hollowProcess) {
                                    XLog.i("Bypassing ReactActivity.${method.name} (LSPatch - Hollow Shell).")
                                    param.result = handleDelegateBypass(method, param.args, param.thisObject)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        val delegateClasses = listOf(
            "com.facebook.react.ReactActivityDelegate",
            "com.facebook.react.ReactDelegate",
            "expo.modules.ReactActivityDelegateWrapper",
        )
        for (clsName in delegateClasses) {
            try {
                val delegateClass = XposedHelpers.findClass(clsName, classLoader)
                for (method in delegateClass.declaredMethods) {
                    if (Modifier.isAbstract(method.modifiers) || Modifier.isStatic(method.modifiers)) continue
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (isWebViewIsolationActive()) {
                                    param.result = handleDelegateBypass(method, param.args, param.thisObject)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
                XLog.i("Guarded $clsName methods for WebView isolation (LSPatch).")
            } catch (_: Throwable) {}
        }

        // Block ReactInstanceManager.createReactContextInBackground ONLY when WebView isolation is active
        try {
            XposedHelpers.findAndHookMethod(
                "com.facebook.react.ReactInstanceManager",
                classLoader,
                "createReactContextInBackground",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isWebViewIsolationActive()) {
                            XLog.i("Blocking ReactInstanceManager.createReactContextInBackground (LSPatch - WebView isolation).")
                            param.result = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {}

        // Block ReactHost.start (Bridgeless) ONLY when WebView isolation is active, returning a completed Task
        try {
            XposedHelpers.findAndHookMethod(
                "com.facebook.react.runtime.ReactHost",
                classLoader,
                "start",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isWebViewIsolationActive()) {
                            XLog.i("Blocking ReactHost.start (LSPatch - WebView isolation).")
                            param.result = HookSharedHelpers.createCompletedBoltsTask(classLoader)
                        }
                    }
                }
            )
        } catch (_: Throwable) {}

        var hookedAny = false

        // 1. Hook CatalystInstanceImpl.loadScriptFromAssets (Legacy)
        try {
            XposedHelpers.findAndHookMethod(
                "com.facebook.react.bridge.CatalystInstanceImpl",
                classLoader,
                "loadScriptFromAssets",
                android.content.res.AssetManager::class.java,
                String::class.java,
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val curDepth = LSPatchHookGuard.depth.get() ?: 0
                        if (curDepth > 0) return
                        LSPatchHookGuard.depth.set(curDepth + 1)
                        param.setObjectExtra("xh_entered", true)
                        try {
                            val thisObj = param.thisObject ?: return
                            val loadSynchronously = (param.args.getOrNull(2) as? Boolean) ?: false
                            XLog.i("CatalystInstanceImpl.loadScriptFromAssets called. Executing pre-injection (LSPatch)...")
                            doPreInjection(thisObj, loadSynchronously)
                            if (ConfigManager.blockOriginalBundle) {
                                XLog.i("Blocking original bundle load (LSPatch).")
                                param.result = null
                            }
                        } catch (t: Throwable) {
                            XLog.e("Legacy pre-injection wrapper failed (LSPatch)", t)
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.getObjectExtra("xh_entered") != true) return
                        try {
                            val thisObj = param.thisObject ?: return
                            val loadSynchronously = (param.args.getOrNull(2) as? Boolean) ?: false
                            XLog.i("CatalystInstanceImpl.loadScriptFromAssets completed. Executing post-injection (LSPatch)...")
                            doPostInjection(thisObj, loadSynchronously)
                        } finally {
                            val curDepth = LSPatchHookGuard.depth.get() ?: 1
                            LSPatchHookGuard.depth.set((curDepth - 1).coerceAtLeast(0))
                        }
                    }
                }
            )
            XLog.i("Legacy API (CatalystInstanceImpl.loadScriptFromAssets) hooked successfully (LSPatch).")
            hookedAny = true
        } catch (t: Throwable) {
            XLog.i("CatalystInstanceImpl.loadScriptFromAssets hook failed (LSPatch): " + t.message)
        }

        // 2. Hook ReactInstance.loadJSBundle (Bridgeless)
        try {
            val jsBundleLoaderClass = XposedHelpers.findClass("com.facebook.react.bridge.JSBundleLoader", classLoader)
            XposedHelpers.findAndHookMethod(
                "com.facebook.react.runtime.ReactInstance",
                classLoader,
                "loadJSBundle",
                jsBundleLoaderClass,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val curDepth = LSPatchHookGuard.depth.get() ?: 0
                        if (curDepth > 0) return
                        LSPatchHookGuard.depth.set(curDepth + 1)
                        param.setObjectExtra("xh_entered", true)
                        try {
                            val thisObj = param.thisObject ?: return
                            XLog.i("ReactInstance.loadJSBundle called. Executing pre-injection (LSPatch)...")
                            doPreInjectionBridgeless(thisObj, jsBundleLoaderClass)
                            if (ConfigManager.blockOriginalBundle) {
                                XLog.i("Blocking original bundle load (Bridgeless-LSPatch).")
                                param.result = null
                            }
                        } catch (t: Throwable) {
                            XLog.e("Bridgeless pre-injection wrapper failed (LSPatch)", t)
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.getObjectExtra("xh_entered") != true) return
                        try {
                            val thisObj = param.thisObject ?: return
                            XLog.i("ReactInstance.loadJSBundle completed. Executing post-injection (LSPatch)...")
                            doPostInjectionBridgeless(thisObj, jsBundleLoaderClass)
                        } finally {
                            val curDepth = LSPatchHookGuard.depth.get() ?: 1
                            LSPatchHookGuard.depth.set((curDepth - 1).coerceAtLeast(0))
                        }
                    }
                }
            )
            XLog.i("Bridgeless API (ReactInstance.loadJSBundle) hooked successfully (LSPatch).")
            hookedAny = true
        } catch (t: Throwable) {
            XLog.i("ReactInstance.loadJSBundle hook failed (LSPatch): " + t.message)
        }

        if (hookedAny && rnHooksInstalled.compareAndSet(false, true)) {
            setupUniversalAssetAndUIProtection(classLoader)
        } else if (!hookedAny) {
            XLog.w("Warning - No React Native loading APIs could be hooked yet (LSPatch).")
        }
        return hookedAny
    }

    private fun setupUniversalAssetAndUIProtection(classLoader: ClassLoader) {
        // 1. Universal Lottie In-Memory Asset Streamer (URI/URL only)
        try {
            val lottieManagerClasses = listOf(
                "com.airbnb.android.react.lottie.LottieAnimationViewManagerImpl",
                "com.airbnb.android.react.lottie.LottieAnimationViewManager"
            )
            for (className in lottieManagerClasses) {
                try {
                    val lottieClass = XposedHelpers.findClass(className, classLoader)
                    for (method in lottieClass.declaredMethods) {
                        if (method.name == "setSourceDotLottieURI" || method.name == "setSourceUrl") {
                            try {
                                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                                    override fun beforeHookedMethod(param: MethodHookParam) {
                                        val view = param.args.getOrNull(0) as? android.view.View
                                        val uriStr = param.args.getOrNull(1) as? String
                                        val appCtx = savedAppContext

                                        if (view != null && !uriStr.isNullOrEmpty() && uriStr.length < 512 && appCtx != null) {
                                            val fileName = uriStr.substringAfterLast('/')
                                            val stream = findAssetStreamInMemory(appCtx.assets, fileName)
                                            if (stream != null) {
                                                try {
                                                    val setAnimMethod = view.javaClass.getMethod(
                                                        "setAnimation",
                                                        java.io.InputStream::class.java,
                                                        String::class.java
                                                    )
                                                    setAnimMethod.invoke(view, stream, fileName)
                                                    XLog.i("In-Memory Lottie streaming successful for '$fileName' (LSPatch)")
                                                    param.result = null
                                                } catch (_: Throwable) {
                                                    try { stream.close() } catch (_: Throwable) {}
                                                }
                                            }
                                        }
                                    }

                                    override fun afterHookedMethod(param: MethodHookParam) {
                                        if (param.hasThrowable()) {
                                            XLog.w("Suppressed Lottie ${method.name} exception (LSPatch): " + param.throwable?.message)
                                            param.throwable = null
                                            param.result = null
                                        }
                                    }
                                })
                            } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        // 2. Universal RN ViewManager Exception Guard
        try {
            val viewManagerClass = XposedHelpers.findClass("com.facebook.react.uimanager.ViewManager", classLoader)
            for (method in viewManagerClass.declaredMethods) {
                if (method.name == "createView" || method.name == "createViewInstance" || method.name == "updateProperties") {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (param.hasThrowable()) {
                                    XLog.w("Suppressed RN ViewManager.${method.name} exception (LSPatch): " + param.throwable?.message)
                                    param.throwable = null
                                    if (method.name == "createView" || method.name == "createViewInstance") {
                                        val ctx = param.args.firstOrNull { it is Context } as? Context
                                        ctx?.let {
                                            param.result = if (HookSharedHelpers.isViewGroupManager(param.thisObject)) {
                                                android.widget.FrameLayout(it)
                                            } else {
                                                android.view.View(it)
                                            }
                                        }
                                    } else {
                                        param.result = null
                                    }
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        // 3. Universal Lottie PropertyManager & commitChanges Auto-Recovery Guard
        try {
            val lottiePropManager = XposedHelpers.findClass("com.airbnb.android.react.lottie.LottieAnimationViewPropertyManager", classLoader)
            for (method in lottiePropManager.declaredMethods) {
                if (method.name == "commitChanges") {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                try {
                                    val thiz = param.thisObject
                                    if (thiz != null) {
                                        for (f in thiz.javaClass.declaredFields) {
                                            if (f.type == String::class.java || f.type == File::class.java) {
                                                f.isAccessible = true
                                                val valObj = f.get(thiz)
                                                val path = if (valObj is File) valObj.absolutePath else valObj as? String
                                                if (!path.isNullOrEmpty() && path.contains("/files/raw/")) {
                                                    autoExtractRawAssetIfNeeded(File(path))
                                                }
                                            }
                                        }
                                    }
                                } catch (_: Throwable) {}
                            }

                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (param.hasThrowable()) {
                                    XLog.w("Suppressed Lottie PropertyManager.commitChanges exception (LSPatch): " + param.throwable?.message)
                                    param.throwable = null
                                    param.result = null
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        // 4. Universal FileInputStream Auto-Recovery for missing raw asset files (null-safe)
        try {
            val fileInputClass = java.io.FileInputStream::class.java
            for (ctor in fileInputClass.constructors) {
                val params = ctor.parameterTypes
                if (params.size == 1 && (params[0] == File::class.java || params[0] == String::class.java)) {
                    try {
                        XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val arg0 = param.args.getOrNull(0)
                                val targetFile = when (arg0) {
                                    is File -> arg0
                                    is String -> if (arg0.contains("/files/raw/")) File(arg0) else null
                                    else -> null
                                }
                                if (targetFile != null) {
                                    autoExtractRawAssetIfNeeded(targetFile)
                                }
                            }
                        })
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    private fun autoExtractRawAssetIfNeeded(targetFile: File) =
        HookSharedHelpers.autoExtractRawAssetIfNeeded(savedAppContext, targetFile)

    private fun findAssetStreamInMemory(assets: android.content.res.AssetManager, fileName: String): java.io.InputStream? =
        HookSharedHelpers.findAssetStreamInMemory(assets, fileName)

    private fun doPreInjection(catalystInstance: Any, loadSynchronously: Boolean) =
        HookSharedHelpers.doPreInjection(savedAppContext, catalystInstance, loadSynchronously)

    private fun doPostInjection(catalystInstance: Any, loadSynchronously: Boolean) =
        HookSharedHelpers.doPostInjection(savedAppContext, catalystInstance, loadSynchronously)

    private fun doPreInjectionBridgeless(reactInstance: Any, jsBundleLoaderClass: Class<*>) =
        HookSharedHelpers.doPreInjectionBridgeless(savedAppContext, reactInstance, jsBundleLoaderClass)

    private fun doPostInjectionBridgeless(reactInstance: Any, jsBundleLoaderClass: Class<*>) =
        HookSharedHelpers.doPostInjectionBridgeless(savedAppContext, reactInstance, jsBundleLoaderClass)

    private fun setupSoLoaderHook(classLoader: ClassLoader) {
        if (!soLoaderHookInstalled.compareAndSet(false, true)) return
        try {
            val soLoaderClass = XposedHelpers.findClass("com.facebook.soloader.SoLoader", classLoader)
            var hooked = false
            for (method in soLoaderClass.declaredMethods) {
                if (method.name == "init" && method.parameterTypes.isNotEmpty() && method.parameterTypes[0] == Context::class.java) {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!rnHooksInstalled.get()) {
                                XLog.i("SoLoader.init called. Attempting to hook React Native (LSPatch)...")
                                hookReactNative(classLoader)
                            }
                        }
                    })
                    hooked = true
                }
            }
            if (hooked) {
                XLog.i("SoLoader init hooks registered successfully (LSPatch).")
            }
        } catch (t: Throwable) {
            XLog.e("SoLoader init hook setup failed (LSPatch)", t)
        }
    }

    private fun isWebViewIsolationActive(): Boolean = HookSharedHelpers.isWebViewIsolationActive()

    private fun hookActivityForWebView(classLoader: ClassLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Activity",
                classLoader,
                "attachBaseContext",
                Context::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() && (ConfigManager.hollowProcess || isWebViewIsolationActive())) {
                            XLog.w("Suppressed Activity.attachBaseContext exception (LSPatch): " + param.throwable?.message)
                            param.throwable = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Activity",
                classLoader,
                "onCreate",
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val isWebViewMode = isWebViewIsolationActive()
                        val isHollow = ConfigManager.hollowProcess || isWebViewMode
                        if (param.hasThrowable() && isHollow) {
                            XLog.w("Suppressed Activity.onCreate exception (LSPatch): " + param.throwable?.message)
                            HookSharedHelpers.markActivitySuperCalled(param.thisObject)
                            param.throwable = null
                        }
                        val activity = param.thisObject as? Activity ?: return
                        if (isWebViewMode) {
                            try {
                                XLog.i("Injecting optimized WebView layout (LSPatch) into ${activity.javaClass.name}...")
                                val webView = HookSharedHelpers.createOptimizedWebView(activity)
                                synchronized(webViewsLock) {
                                    activityWebViews[activity] = webView
                                }
                                activity.setContentView(webView)
                                XLog.i("Layout successfully overridden with optimized WebView (LSPatch).")
                            } catch (t: Throwable) {
                                XLog.e("Error putting WebView on screen (LSPatch)", t)
                            }
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XLog.e("Failed to hook Activity onCreate (LSPatch)", t)
        }

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", classLoader, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                        param.throwable = null
                    }
                    if (isWebViewIsolationActive()) {
                        try {
                            val activity = param.thisObject as? Activity
                            val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                            wv?.onResume()
                            wv?.resumeTimers()
                        } catch (_: Throwable) {}
                    }
                }
            })
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", classLoader, "onPause", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (isWebViewIsolationActive()) {
                        try {
                            val activity = param.thisObject as? Activity
                            val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                            wv?.onPause()
                        } catch (_: Throwable) {}
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                        param.throwable = null
                    }
                }
            })
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", classLoader, "onDestroy", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (isWebViewIsolationActive()) {
                        try {
                            val activity = param.thisObject as? Activity
                            val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews.remove(activity) } else null
                            if (wv != null) {
                                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                                wv.stopLoading()
                                wv.destroy()
                            }
                        } catch (_: Throwable) {}
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                        param.throwable = null
                    }
                }
            })
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", classLoader, "onBackPressed", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (isWebViewIsolationActive()) {
                        val activity = param.thisObject as? Activity
                        val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                        if (wv != null && wv.canGoBack()) {
                            wv.goBack()
                            param.result = null
                            return
                        }
                        try { activity?.finish() } catch (_: Throwable) {}
                        param.result = null
                    }
                }
            })
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Activity", classLoader, "onWindowFocusChanged", Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                            param.throwable = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Activity", classLoader, "onNewIntent", android.content.Intent::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                            param.throwable = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {}

        try {
            XposedHelpers.findAndHookMethod(
                "android.app.Activity", classLoader, "onConfigurationChanged", android.content.res.Configuration::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable() && (isWebViewIsolationActive() || ConfigManager.hollowProcess)) {
                            param.throwable = null
                        }
                    }
                }
            )
        } catch (_: Throwable) {}
    }

    private fun hookApplicationOnCreate(classLoader: ClassLoader, targetAppClass: String) {
        try {
            XLog.i("Hooking target custom application class (LSPatch): $targetAppClass")
            XposedHelpers.findAndHookMethod(
                targetAppClass,
                classLoader,
                "onCreate",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (ConfigManager.hollowProcess) {
                            XLog.i("Custom Application.onCreate ($targetAppClass) bypassed (Hollow Shell - LSPatch).")
                            param.result = null
                        }
                    }
                }
            )
            XLog.i("Custom Application onCreate hooked successfully (LSPatch).")
        } catch (t: Throwable) {
            XLog.e("Failed to hook custom Application onCreate. Bypassing on base class (LSPatch)...", t)
            try {
                XposedHelpers.findAndHookMethod(
                    "android.app.Application",
                    classLoader,
                    "onCreate",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (ConfigManager.hollowProcess) {
                                XLog.i("Base Application.onCreate called and bypassed (LSPatch).")
                                param.result = null
                            }
                        }
                    }
                )
            } catch (ex: Throwable) {
                XLog.e("Base Application onCreate hook failed too (LSPatch)", ex)
            }
        }
    }
}
