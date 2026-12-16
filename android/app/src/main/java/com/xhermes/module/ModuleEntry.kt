package com.xhermes.module

import android.app.Activity
import android.app.Application
import android.content.Context
import android.webkit.WebView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object HookGuard {
    val isInHook: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }
}

class ModuleEntry : XposedModule() {
    @Volatile
    private var packageName: String? = null
    @Volatile
    private var applicationAttachHookInstalled = false
    @Volatile
    private var applicationContextReady = false
    @Volatile
    private var savedAppContext: Context? = null

    private val rnHooksInstalled = AtomicBoolean(false)
    private val soLoaderHookInstalled = AtomicBoolean(false)
    private val hookedActivityClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())
    private val hookedProviderClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    private val webViewsLock = Any()
    private val activityWebViews = WeakHashMap<Activity, WebView>()

    private fun safeHook(method: Method) =
        hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)

    private fun safeHook(ctor: Constructor<*>) =
        hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)

    private fun getWebViewFor(obj: Any?): WebView? {
        val activity = (obj as? Activity) ?: try {
            obj?.javaClass?.getMethod("getActivity")?.invoke(obj) as? Activity
        } catch (_: Throwable) { null }
        synchronized(webViewsLock) {
            if (activity != null) return activityWebViews[activity]
            return activityWebViews.values.firstOrNull()
        }
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        XLog.i("Loaded in process=" + param.processName)
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (!param.isFirstPackage) return
        val pkg = param.packageName

        // Never hook System Server
        if (pkg == "android") {
            tryDetachModule()
            return
        }

        // Vector / libxposed self-scope activation check: hook our own ModuleStatus probe
        if (pkg == "com.xhermes") {
            installSelfScopeHook(param.defaultClassLoader)
            return
        }

        packageName = pkg
        installApplicationAttachHook()
    }

    private fun installSelfScopeHook(classLoader: ClassLoader) {
        try {
            val statusClass = classLoader.loadClass("com.xhermes.ModuleStatus")
            val isSelfHookedMethod = statusClass.getDeclaredMethod("isSelfHooked")
            hook(isSelfHookedMethod)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { true }

            val getInfoMethod = statusClass.getDeclaredMethod("getFrameworkInfo")
            val fwLabel = try {
                val name = this.javaClass.getMethod("getFrameworkName").invoke(this) as? String ?: "Vector / libxposed"
                val ver = this.javaClass.getMethod("getFrameworkVersion").invoke(this) as? String ?: ""
                val api = this.javaClass.getMethod("getApiVersion").invoke(this)?.toString() ?: "102"
                "$name $ver (API $api)".trim()
            } catch (_: Throwable) {
                "Vector / libxposed (API 102)"
            }
            hook(getInfoMethod)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { fwLabel }

            XLog.i("Self-scope activation hook installed for com.xhermes ($fwLabel).")
        } catch (t: Throwable) {
            XLog.e("Failed to install self-scope activation hook", t)
        }
    }

    private fun tryDetachModule() {
        try {
            val api = (this.javaClass.getMethod("getApiVersion").invoke(this) as? Number)?.toInt() ?: 101
            if (api >= 102) {
                this.javaClass.getMethod("detach").invoke(this)
                XLog.i("Detached module callbacks for non-target/disabled process (libxposed API $api).")
            }
        } catch (_: Throwable) {
            // Framework does not support API 102 detach() or already detached
        }
    }

    @Synchronized
    private fun installApplicationAttachHook() {
        if (applicationAttachHookInstalled) return
        applicationAttachHookInstalled = true
        try {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            attach.isAccessible = true
            hook(attach)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    try {
                        val thiz = chain.thisObject
                        var ctx: Context? = if (thiz is Context) thiz else null
                        if (ctx == null && chain.args.isNotEmpty() && chain.args[0] is Context) {
                            ctx = chain.args[0] as Context
                        }
                        ctx?.let { onApplicationContextReady(it) }
                    } catch (t: Throwable) {
                        XLog.e("XHermes", "Application.attach post-hook failed", t)
                    }
                    result
                }
        } catch (t: Throwable) {
            XLog.e("XHermes", "Could not hook Application.attach", t)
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

        // Register this package as hooked asynchronously so Application.attach never stalls on IPC
        Thread({
            try {
                val uri = android.net.Uri.parse("content://com.xhermes.provider/register_hook")
                val values = android.content.ContentValues().apply {
                    put("package_name", resolvedPkg)
                }
                appContext.contentResolver.insert(uri, values)
                XLog.i("Registered hooked package '$resolvedPkg' via ContentProvider.")
            } catch (t: Throwable) {
                XLog.w("XHermes", "Could not register hook via ContentProvider (XHermes app may not be installed)", t)
            }
        }, "XHermesRegisterHook").apply { isDaemon = true }.start()

        if (!enabled) {
            XLog.i("Target app is not enabled in settings. Skipping hooks.")
            tryDetachModule()
            return
        }

        // Load early-stage dynamic native libraries (.so) before Application.onCreate / SoLoader
        try {
            allowLoopbackCleartextForFfi(classLoader)
            ConfigManager.loadLibrariesForStage("early")
        } catch (t: Throwable) {
            XLog.e("XHermes", "Early dynamic library loading failed", t)
        }

        // Aggressive Hollowing: Setup pre-instantiation & ContentProvider hooks ONLY if hollowProcess is active
        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("Hollow Process enabled - Installing pre-instantiation & ContentProvider hooks...")
                setupActivityInstantiateHook(classLoader)
                hookContentProvidersForHollowing(classLoader)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Failed to setup Hollow Process hooks", t)
            }
        }

        // Initialize React Native hooks; fall back to SoLoader listener if RN classes aren't loaded yet
        try {
            XLog.i("Initializing React Native hooks...")
            val hooked = hookReactNative(classLoader)
            if (!hooked) {
                XLog.i("Direct React Native hooks did not match yet. Listening for SoLoader...")
                setupSoLoaderHook(classLoader)
            }
        } catch (t: Throwable) {
            XLog.e("XHermes", "Direct React Native hooks failed. Listening for SoLoader...", t)
            setupSoLoaderHook(classLoader)
        }

        // Initialize Application onCreate hook (ONLY for Hollow Shell)
        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("Initializing Application onCreate hooks for Hollow Process...")
                val targetAppClass = appContext.applicationInfo?.className ?: "android.app.Application"
                hookApplicationOnCreate(classLoader, targetAppClass)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Application onCreate hook failed", t)
            }
        }

        // Initialize Activity WebView hooks
        try {
            XLog.i("Initializing Activity WebView hooks...")
            hookActivityForWebView(classLoader)
        } catch (t: Throwable) {
            XLog.e("XHermes", "Activity WebView hook failed", t)
        }
    }

    private fun allowLoopbackCleartextForFfi(classLoader: ClassLoader) {
        val policyClassNames = arrayOf(
            "android.security.NetworkSecurityPolicy",
            "libcore.net.NetworkSecurityPolicy",
        )
        for (clsName in policyClassNames) {
            try {
                val policyClass = classLoader.loadClass(clsName)
                val method = policyClass.getDeclaredMethod("isCleartextTrafficPermitted", String::class.java)
                safeHook(method).intercept { chain ->
                    val host = chain.args.getOrNull(0) as? String
                    if (host == "127.0.0.1" || host == "localhost") {
                        true
                    } else {
                        chain.proceed()
                    }
                }
                XLog.i("Loopback cleartext permission hook installed on $clsName.")
            } catch (_: Throwable) {}
        }
    }

    private fun setupActivityInstantiateHook(classLoader: ClassLoader) {
        try {
            val instrumentationClass = classLoader.loadClass("android.app.Instrumentation")
            for (method in instrumentationClass.declaredMethods) {
                if (method.name == "newActivity") {
                    try {
                        safeHook(method).intercept { chain ->
                            val args = chain.args
                            if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                hookActivityHierarchyMethods(args[0] as ClassLoader, args[1] as String)
                            }
                            chain.proceed()
                        }
                    } catch (_: Throwable) {}
                }
            }
            XLog.i("Instrumentation.newActivity pre-instantiation hooks installed.")
        } catch (t: Throwable) {
            XLog.w("XHermes", "Failed to hook Instrumentation.newActivity: " + t.message)
        }

        try {
            val appComponentFactoryClass = classLoader.loadClass("android.app.AppComponentFactory")
            for (method in appComponentFactoryClass.declaredMethods) {
                if (method.name == "instantiateActivity") {
                    try {
                        safeHook(method).intercept { chain ->
                            val args = chain.args
                            if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                hookActivityHierarchyMethods(args[0] as ClassLoader, args[1] as String)
                            }
                            chain.proceed()
                        }
                    } catch (_: Throwable) {}
                }
            }
            XLog.i("AppComponentFactory.instantiateActivity pre-instantiation hooks installed.")
        } catch (t: Throwable) {
            XLog.w("XHermes", "Failed to hook AppComponentFactory.instantiateActivity: " + t.message)
        }
    }

    private fun hookActivityHierarchyMethods(classLoader: ClassLoader, className: String) {
        try {
            var currentClass: Class<*>? = classLoader.loadClass(className)
            while (currentClass != null && currentClass != Any::class.java && currentClass != Activity::class.java) {
                val cls = currentClass
                currentClass = cls.superclass
                val clsName = cls.name
                // Skip Android/AndroidX framework classes & deduplicate already-hooked classes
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
                                safeHook(m).intercept { chain ->
                                    if (ConfigManager.hollowProcess) {
                                        XLog.i("Bypassed $clsName.$mName (Hollow Shell).")
                                        handleDelegateBypass(m, chain.args, chain.thisObject)
                                    } else {
                                        chain.proceed()
                                    }
                                }
                            } catch (_: Throwable) {}
                        } else {
                            try {
                                safeHook(m).intercept { chain ->
                                    try {
                                        chain.proceed()
                                    } catch (t: Throwable) {
                                        if (ConfigManager.hollowProcess) {
                                            XLog.w("XHermes", "Suppressed $clsName.$mName exception in Hollow Mode: " + t.message)
                                            if (mName == "onCreate") {
                                                HookSharedHelpers.markActivitySuperCalled(chain.thisObject)
                                            }
                                            handleDelegateBypass(m, chain.args, chain.thisObject)
                                        } else {
                                            throw t
                                        }
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun hookContentProvidersForHollowing(classLoader: ClassLoader) {
        try {
            val cpClass = classLoader.loadClass("android.content.ContentProvider")
            val providerInfoClass = classLoader.loadClass("android.content.pm.ProviderInfo")
            val attachInfoMethod = cpClass.getDeclaredMethod("attachInfo", Context::class.java, providerInfoClass)
            safeHook(attachInfoMethod).intercept { chain ->
                if (ConfigManager.hollowProcess) {
                    val concreteClass = chain.thisObject?.javaClass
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
                                    safeHook(onCreateMethod).intercept { _ ->
                                        XLog.i("XHermes: Aggressive Hollowing - Bypassed ContentProvider.onCreate ($ownerName)")
                                        true
                                    }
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
                chain.proceed()
            }
            XLog.i("XHermes: ContentProvider hollowing hook installed successfully via attachInfo.")
        } catch (t: Throwable) {
            XLog.e("Failed to hook ContentProvider.attachInfo for hollowing", t)
        }
    }

    private fun handleDelegateBypass(method: Method, argsList: List<Any?>?, thisObj: Any?): Any? {
        val methodName = method.name
        val returnType = method.returnType

        if ((methodName == "onKeyDown" || methodName == "onKeyUp") && !argsList.isNullOrEmpty()) {
            val keyCode = argsList[0] as? Int ?: 0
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

        // Hook com.facebook.react.ReactActivity delegate creation for Hollow mode
        try {
            val reactActivityClass = classLoader.loadClass("com.facebook.react.ReactActivity")
            for (method in reactActivityClass.declaredMethods) {
                if (method.name == "createReactActivityDelegate" || method.name == "getMainComponentName") {
                    try {
                        safeHook(method).intercept { chain ->
                            if (ConfigManager.hollowProcess) {
                                XLog.i("XHermes: Bypassing ReactActivity.${method.name} (Hollow Shell).")
                                handleDelegateBypass(method, chain.args, chain.thisObject)
                            } else {
                                chain.proceed()
                            }
                        }
                    } catch (t: Throwable) {
                        XLog.w("Failed to hook ReactActivity.${method.name}", t)
                    }
                }
            }
        } catch (_: Throwable) {}

        // Single unified bypass hook for ReactActivityDelegate, ReactDelegate, and Expo ReactActivityDelegateWrapper
        val delegateClasses = listOf(
            "com.facebook.react.ReactActivityDelegate",
            "com.facebook.react.ReactDelegate",
            "expo.modules.ReactActivityDelegateWrapper",
        )
        for (clsName in delegateClasses) {
            try {
                val delegateClass = classLoader.loadClass(clsName)
                for (method in delegateClass.declaredMethods) {
                    if (Modifier.isAbstract(method.modifiers) || Modifier.isStatic(method.modifiers)) continue
                    try {
                        safeHook(method).intercept { chain ->
                            if (isWebViewIsolationActive()) {
                                handleDelegateBypass(method, chain.args, chain.thisObject)
                            } else {
                                chain.proceed()
                            }
                        }
                    } catch (_: Throwable) {}
                }
                XLog.i("XHermes: Guarded $clsName methods for WebView isolation.")
            } catch (_: Throwable) {}
        }

        // Block ReactInstanceManager.createReactContextInBackground ONLY when WebView isolation is active
        try {
            val reactInstanceManagerClass = classLoader.loadClass("com.facebook.react.ReactInstanceManager")
            val createMethod = reactInstanceManagerClass.getDeclaredMethod("createReactContextInBackground")
            safeHook(createMethod).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    XLog.i("XHermes: Blocking ReactInstanceManager.createReactContextInBackground (WebView isolation).")
                    null
                } else {
                    chain.proceed()
                }
            }
        } catch (_: Throwable) {}

        // Block ReactHost.start (Bridgeless) ONLY when WebView isolation is active, returning a completed Task
        try {
            val reactHostClass = classLoader.loadClass("com.facebook.react.runtime.ReactHost")
            val startMethod = reactHostClass.getDeclaredMethod("start")
            safeHook(startMethod).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    XLog.i("XHermes: Blocking ReactHost.start (WebView isolation).")
                    HookSharedHelpers.createCompletedBoltsTask(classLoader)
                } else {
                    chain.proceed()
                }
            }
        } catch (_: Throwable) {}

        var hookedAny = false

        // 1. Hook CatalystInstanceImpl.loadScriptFromAssets (Legacy)
        try {
            val catalystClass = classLoader.loadClass("com.facebook.react.bridge.CatalystInstanceImpl")
            val loadMethod = catalystClass.getDeclaredMethod(
                "loadScriptFromAssets",
                android.content.res.AssetManager::class.java,
                String::class.java,
                Boolean::class.javaPrimitiveType
            )

            safeHook(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get() == true) {
                    return@intercept chain.proceed()
                }
                val thisObj = chain.thisObject ?: return@intercept chain.proceed()
                val loadSynchronously = (chain.args.getOrNull(2) as? Boolean) ?: false
                try {
                    HookGuard.isInHook.set(true)
                    XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets called. Executing pre-injection...")
                    doPreInjection(thisObj, loadSynchronously)
                    val result = if (ConfigManager.blockOriginalBundle) {
                        XLog.i("XHermes: Blocking original bundle load.")
                        null
                    } else {
                        chain.proceed()
                    }
                    XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets completed. Executing post-injection...")
                    doPostInjection(thisObj, loadSynchronously)
                    result
                } finally {
                    HookGuard.isInHook.set(false)
                }
            }
            XLog.i("XHermes: Legacy API (CatalystInstanceImpl.loadScriptFromAssets) hooked successfully.")
            hookedAny = true
        } catch (t: Throwable) {
            XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets hook failed: " + t.message)
        }

        // 2. Hook ReactInstance.loadJSBundle (Bridgeless)
        try {
            val reactInstanceClass = classLoader.loadClass("com.facebook.react.runtime.ReactInstance")
            val jsBundleLoaderClass = classLoader.loadClass("com.facebook.react.bridge.JSBundleLoader")
            val loadMethod = reactInstanceClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)

            safeHook(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get() == true) {
                    return@intercept chain.proceed()
                }
                val thisObj = chain.thisObject ?: return@intercept chain.proceed()
                try {
                    HookGuard.isInHook.set(true)
                    XLog.i("XHermes: ReactInstance.loadJSBundle called. Executing pre-injection...")
                    doPreInjectionBridgeless(thisObj, jsBundleLoaderClass)
                    val result = if (ConfigManager.blockOriginalBundle) {
                        XLog.i("XHermes: Blocking original bundle load (Bridgeless).")
                        null
                    } else {
                        chain.proceed()
                    }
                    XLog.i("XHermes: ReactInstance.loadJSBundle completed. Executing post-injection...")
                    doPostInjectionBridgeless(thisObj, jsBundleLoaderClass)
                    result
                } finally {
                    HookGuard.isInHook.set(false)
                }
            }
            XLog.i("XHermes: Bridgeless API (ReactInstance.loadJSBundle) hooked successfully.")
            hookedAny = true
        } catch (t: Throwable) {
            XLog.i("XHermes: ReactInstance.loadJSBundle hook failed: " + t.message)
        }

        if (hookedAny && rnHooksInstalled.compareAndSet(false, true)) {
            setupUniversalAssetAndUIProtection(classLoader)
        } else if (!hookedAny) {
            XLog.w("Warning - No React Native loading APIs could be hooked yet.")
        }
        return hookedAny
    }

    private fun setupUniversalAssetAndUIProtection(classLoader: ClassLoader) {
        // 1. Universal Lottie In-Memory Asset Streamer (URI/URL only — never setSourceJson raw JSON)
        try {
            val lottieManagerClasses = listOf(
                "com.airbnb.android.react.lottie.LottieAnimationViewManagerImpl",
                "com.airbnb.android.react.lottie.LottieAnimationViewManager"
            )
            for (className in lottieManagerClasses) {
                try {
                    val lottieClass = classLoader.loadClass(className)
                    for (method in lottieClass.declaredMethods) {
                        if (method.name == "setSourceDotLottieURI" || method.name == "setSourceUrl") {
                            try {
                                safeHook(method).intercept { chain ->
                                    val view = chain.args.getOrNull(0) as? android.view.View
                                    val uriStr = chain.args.getOrNull(1) as? String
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
                                                XLog.i("In-Memory Lottie streaming successful for '$fileName'")
                                                return@intercept null
                                            } catch (_: Throwable) {
                                                try { stream.close() } catch (_: Throwable) {}
                                            }
                                        }
                                    }
                                    try {
                                        chain.proceed()
                                    } catch (t: Throwable) {
                                        XLog.w("Suppressed Lottie ${method.name} exception: " + t.message)
                                        null
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        // 2. Universal RN ViewManager Exception Guard (returns FrameLayout for ViewGroupManagers)
        try {
            val viewManagerClass = classLoader.loadClass("com.facebook.react.uimanager.ViewManager")
            for (method in viewManagerClass.declaredMethods) {
                if (method.name == "createView" || method.name == "createViewInstance" || method.name == "updateProperties") {
                    try {
                        safeHook(method).intercept { chain ->
                            try {
                                chain.proceed()
                            } catch (t: Throwable) {
                                XLog.w("Suppressed RN ViewManager.${method.name} exception: " + t.message)
                                if (method.name == "createView" || method.name == "createViewInstance") {
                                    val ctx = chain.args.firstOrNull { it is Context } as? Context
                                    ctx?.let {
                                        if (HookSharedHelpers.isViewGroupManager(chain.thisObject)) {
                                            android.widget.FrameLayout(it)
                                        } else {
                                            android.view.View(it)
                                        }
                                    }
                                } else {
                                    null
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        // 3. Universal Lottie PropertyManager & commitChanges Auto-Recovery Guard
        try {
            val lottiePropManager = classLoader.loadClass("com.airbnb.android.react.lottie.LottieAnimationViewPropertyManager")
            for (method in lottiePropManager.declaredMethods) {
                if (method.name == "commitChanges") {
                    try {
                        safeHook(method).intercept { chain ->
                            try {
                                val thiz = chain.thisObject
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

                            try {
                                chain.proceed()
                            } catch (t: Throwable) {
                                XLog.w("Suppressed Lottie PropertyManager.commitChanges exception: " + t.message)
                                null
                            }
                        }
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
                        safeHook(ctor).intercept { chain ->
                            val arg0 = chain.args.getOrNull(0)
                            val targetFile = when (arg0) {
                                is File -> arg0
                                is String -> if (arg0.contains("/files/raw/")) File(arg0) else null
                                else -> null
                            }
                            if (targetFile != null) {
                                autoExtractRawAssetIfNeeded(targetFile)
                            }
                            chain.proceed()
                        }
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
            val soLoaderClass = classLoader.loadClass("com.facebook.soloader.SoLoader")
            var hooked = false
            for (method in soLoaderClass.declaredMethods) {
                if (method.name == "init" && method.parameterTypes.isNotEmpty() && method.parameterTypes[0] == Context::class.java) {
                    safeHook(method).intercept { chain ->
                        val result = chain.proceed()
                        if (!rnHooksInstalled.get()) {
                            XLog.i("XHermes: SoLoader.init called. Attempting to hook React Native...")
                            hookReactNative(classLoader)
                        }
                        result
                    }
                    hooked = true
                }
            }
            if (hooked) {
                XLog.i("XHermes: SoLoader init hooks registered successfully.")
            }
        } catch (t: Throwable) {
            XLog.e("SoLoader init hook setup failed", t)
        }
    }

    private fun isWebViewIsolationActive(): Boolean = HookSharedHelpers.isWebViewIsolationActive()

    private fun hookActivityForWebView(classLoader: ClassLoader) {
        val activityClass = classLoader.loadClass("android.app.Activity")

        try {
            val attachBaseContextMethod = activityClass.getDeclaredMethod("attachBaseContext", Context::class.java)
            safeHook(attachBaseContextMethod).intercept { chain ->
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (ConfigManager.hollowProcess || isWebViewIsolationActive()) {
                        XLog.w("Suppressed Activity.attachBaseContext exception: " + t.message)
                        null
                    } else {
                        throw t
                    }
                }
            }
        } catch (_: Throwable) {}

        val onCreateMethod = activityClass.getDeclaredMethod("onCreate", android.os.Bundle::class.java)
        safeHook(onCreateMethod).intercept { chain ->
            val isWebViewMode = isWebViewIsolationActive()
            val isHollow = ConfigManager.hollowProcess || isWebViewMode
            val result = try {
                chain.proceed()
            } catch (t: Throwable) {
                if (isHollow) {
                    XLog.w("Suppressed Activity.onCreate exception in WebView/Hollow mode: " + t.message)
                    HookSharedHelpers.markActivitySuperCalled(chain.thisObject)
                    null
                } else {
                    throw t
                }
            }
            val activity = chain.thisObject as? Activity ?: return@intercept result

            if (isWebViewMode) {
                try {
                    XLog.i("XHermes: Injecting optimized WebView layout into ${activity.javaClass.name}...")
                    val webView = HookSharedHelpers.createOptimizedWebView(activity)
                    synchronized(webViewsLock) {
                        activityWebViews[activity] = webView
                    }
                    activity.setContentView(webView)
                    XLog.i("Layout successfully overridden with optimized WebView.")
                } catch (t: Throwable) {
                    XLog.e("Error putting WebView on screen", t)
                }
            }
            result
        }

        try {
            safeHook(activityClass.getDeclaredMethod("onResume")).intercept { chain ->
                val res = try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onResume exception: " + t.message)
                        null
                    } else throw t
                }
                if (isWebViewIsolationActive()) {
                    try {
                        val activity = chain.thisObject as? Activity
                        val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                        wv?.onResume()
                        wv?.resumeTimers()
                    } catch (_: Throwable) {}
                }
                res
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onPause")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    try {
                        val activity = chain.thisObject as? Activity
                        val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                        wv?.onPause()
                    } catch (_: Throwable) {}
                }
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onPause exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onDestroy")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    try {
                        val activity = chain.thisObject as? Activity
                        val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews.remove(activity) } else null
                        if (wv != null) {
                            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                            wv.stopLoading()
                            wv.destroy()
                        }
                    } catch (_: Throwable) {}
                }
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onDestroy exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onBackPressed")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    val activity = chain.thisObject as? Activity
                    val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                        return@intercept null
                    }
                    try { activity?.finish() } catch (_: Throwable) {}
                    return@intercept null
                }
                chain.proceed()
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType)).intercept { chain ->
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onWindowFocusChanged exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onNewIntent", android.content.Intent::class.java)).intercept { chain ->
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onNewIntent exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHook(activityClass.getDeclaredMethod("onConfigurationChanged", android.content.res.Configuration::class.java)).intercept { chain ->
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onConfigurationChanged exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}
    }

    private fun hookApplicationOnCreate(classLoader: ClassLoader, targetAppClass: String) {
        try {
            XLog.i("Hooking target custom application class: $targetAppClass")
            val appClass = classLoader.loadClass(targetAppClass)
            val onCreateMethod = appClass.getDeclaredMethod("onCreate")
            safeHook(onCreateMethod).intercept { chain ->
                if (ConfigManager.hollowProcess) {
                    XLog.i("Custom Application.onCreate ($targetAppClass) bypassed (Hollow Shell).")
                    null
                } else {
                    chain.proceed()
                }
            }
            XLog.i("Custom Application onCreate hooked successfully.")
        } catch (t: Throwable) {
            XLog.e("Failed to hook custom Application onCreate. Bypassing on base class...", t)
            try {
                val appClass = classLoader.loadClass("android.app.Application")
                val onCreateMethod = appClass.getDeclaredMethod("onCreate")
                safeHook(onCreateMethod).intercept { chain ->
                    if (ConfigManager.hollowProcess) {
                        XLog.i("Base Application.onCreate called and bypassed.")
                        null
                    } else {
                        chain.proceed()
                    }
                }
            } catch (ex: Throwable) {
                XLog.e("Base Application onCreate hook failed too", ex)
            }
        }
    }
}
