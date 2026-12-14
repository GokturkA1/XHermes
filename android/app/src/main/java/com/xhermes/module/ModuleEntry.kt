package com.xhermes.module

import android.app.Application
import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import java.lang.reflect.Modifier
object HookGuard {
    val isInHook = ThreadLocal.withInitial { false }
}

class ModuleEntry : XposedModule() {
    private var packageName: String? = null
    private var applicationAttachHookInstalled = false
    private var applicationContextReady = false
    private var savedAppContext: Context? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        XLog.i("Loaded in process=" + param.processName)
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        val pkg = param.packageName

        // Never hook System Server
        if (pkg == "android") {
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
                val api = this.javaClass.getMethod("getApiVersion").invoke(this)?.toString() ?: "101"
                "$name $ver (API $api)".trim()
            } catch (_: Throwable) {
                "Vector / libxposed (API 101)"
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

        // Load config from provider using module application info to bypass NameNotFoundException
        val enabled = ConfigManager.loadConfig(appContext, packageName ?: "", getModuleApplicationInfo())

        // Register this package as hooked via XHermes ContentProvider
        try {
            val uri = android.net.Uri.parse("content://com.xhermes.provider/register_hook")
            val values = android.content.ContentValues().apply {
                put("package_name", packageName ?: "")
            }
            appContext.contentResolver.insert(uri, values)
            XLog.i("Registered hooked package '${packageName}' via ContentProvider.")
        } catch (t: Throwable) {
            XLog.w("XHermes", "Could not register hook via ContentProvider (XHermes app may not be installed)", t)
        }

        if (!enabled) {
            XLog.i("Target app is not enabled in settings. Skipping hooks.")
            return
        }

        // Load early-stage dynamic native libraries (.so) before Application.onCreate / SoLoader
        try {
            // Always allow 127.0.0.1 cleartext for NativeFfiBridge + Live Hermes REPL loopback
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

        // Initialize React Native hooks
        try {
            XLog.i("Initializing React Native hooks...")
            hookReactNative(classLoader)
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

        // Initialize Activity WebView & ReactActivityDelegate isolation hooks
        try {
            if (ConfigManager.injectWebView && (ConfigManager.blockOriginalBundle || ConfigManager.hollowProcess)) {
                hookReactActivityDelegateForWebView(classLoader)
            }
            XLog.i("Initializing Activity WebView hooks...")
            hookActivityForWebView(classLoader)
        } catch (t: Throwable) {
            XLog.e("XHermes", "Activity WebView hook failed", t)
        }
    }

    private fun allowLoopbackCleartextForFfi(classLoader: ClassLoader) {
        try {
            val policyClass = classLoader.loadClass("android.security.NetworkSecurityPolicy")
            val method = policyClass.getDeclaredMethod("isCleartextTrafficPermitted", String::class.java)
            hook(method).intercept { chain ->
                val host = chain.args.getOrNull(0) as? String
                if (host == "127.0.0.1" || host == "localhost") {
                    true
                } else {
                    chain.proceed()
                }
            }
            XLog.i("Loopback cleartext permission hook installed for NativeFfiBridge.")
        } catch (t: Throwable) {
            XLog.w("Could not hook NetworkSecurityPolicy.isCleartextTrafficPermitted: ${t.message}")
        }
    }

    private fun setupActivityInstantiateHook(classLoader: ClassLoader) {
        try {
            val instrumentationClass = classLoader.loadClass("android.app.Instrumentation")
            for (method in instrumentationClass.declaredMethods) {
                if (method.name == "newActivity") {
                    try {
                        hook(method).intercept { chain ->
                            val args = chain.args
                            if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                val cl = args[0] as ClassLoader
                                val targetClassName = args[1] as String
                                hookActivityHierarchyMethods(cl, targetClassName)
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
                        hook(method).intercept { chain ->
                            val args = chain.args
                            if (args.size >= 2 && args[0] is ClassLoader && args[1] is String) {
                                val cl = args[0] as ClassLoader
                                val targetClassName = args[1] as String
                                hookActivityHierarchyMethods(cl, targetClassName)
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
            while (currentClass != null && currentClass != Any::class.java && currentClass != android.app.Activity::class.java) {
                try {
                    for (m in currentClass.declaredMethods) {
                        val mName = m.name
                        if (Modifier.isStatic(m.modifiers) || mName == "<init>" || mName == "<clinit>") {
                            continue
                        }
                        if (mName == "createReactActivityDelegate" || mName == "getActivityDelegate" || mName == "getMainComponentName") {
                            try {
                                hook(m).intercept { chain ->
                                    if (ConfigManager.hollowProcess) {
                                        XLog.i("Bypassed ${currentClass?.name}.${mName} (Hollow Shell).")
                                        handleDelegateBypass(m, chain.args, chain.thisObject)
                                    } else {
                                        chain.proceed()
                                    }
                                }
                            } catch (_: Throwable) {}
                        } else {
                            try {
                                hook(m).intercept { chain ->
                                    try {
                                        chain.proceed()
                                    } catch (t: Throwable) {
                                        if (ConfigManager.hollowProcess) {
                                            XLog.w("XHermes", "Suppressed ${currentClass?.name}.${mName} exception in Hollow Mode: " + t.message)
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
                currentClass = currentClass.superclass
            }
        } catch (_: Throwable) {}
    }

    private fun hookContentProvidersForHollowing(classLoader: ClassLoader) {
        try {
            val cpClass = classLoader.loadClass("android.content.ContentProvider")
            val providerInfoClass = classLoader.loadClass("android.content.pm.ProviderInfo")
            val attachInfoMethod = cpClass.getDeclaredMethod("attachInfo", Context::class.java, providerInfoClass)
            hook(attachInfoMethod).intercept { chain ->
                if (ConfigManager.hollowProcess) {
                    val cpObj = chain.thisObject
                    val concreteClass = cpObj?.javaClass
                    val pkg = concreteClass?.`package`?.name ?: ""
                    if (!pkg.startsWith("com.xhermes") && concreteClass != null) {
                        try {
                            val onCreateMethod = concreteClass.getDeclaredMethod("onCreate")
                            hook(onCreateMethod).intercept { _ ->
                                XLog.i("XHermes: Aggressive Hollowing - Bypassed ContentProvider.onCreate (${concreteClass.name})")
                                true
                            }
                        } catch (_: Throwable) {}
                    }
                }
                chain.proceed()
            }
            XLog.i("XHermes: ContentProvider hollowing hook installed successfully via attachInfo.")
        } catch (t: Throwable) {
            XLog.e("Failed to hook ContentProvider.attachInfo for hollowing", t)
        }
    }

    private var activeWebViewRef: java.lang.ref.WeakReference<android.webkit.WebView>? = null

    private fun handleDelegateBypass(method: java.lang.reflect.Method, argsList: List<Any?>?, thisObj: Any?): Any? {
        val methodName = method.name
        val returnType = method.returnType

        // Handle Back button key events for WebView navigation
        if ((methodName == "onKeyDown" || methodName == "onKeyUp") && !argsList.isNullOrEmpty()) {
            val keyCode = argsList[0] as? Int ?: 0
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                if (methodName == "onKeyDown") {
                    val webView = activeWebViewRef?.get()
                    if (webView != null && webView.canGoBack()) {
                        webView.post { webView.goBack() }
                    } else {
                        val activity = (thisObj as? android.app.Activity)
                            ?: try {
                                thisObj?.javaClass?.getMethod("getActivity")?.invoke(thisObj) as? android.app.Activity
                            } catch (_: Throwable) { null }
                        activity?.finish()
                    }
                }
                return true
            }
        }

        if (methodName == "onBackPressed") {
            val webView = activeWebViewRef?.get()
            if (webView != null && webView.canGoBack()) {
                webView.post { webView.goBack() }
            } else {
                val activity = (thisObj as? android.app.Activity)
                    ?: try {
                        thisObj?.javaClass?.getMethod("getActivity")?.invoke(thisObj) as? android.app.Activity
                    } catch (_: Throwable) { null }
                activity?.finish()
            }
            return true
        }

        // Return primitive defaults for primitive types to avoid NullPointerException on unboxing
        if (returnType == java.lang.Boolean.TYPE || returnType == java.lang.Boolean::class.java) {
            return false
        }
        if (returnType == java.lang.Integer.TYPE || returnType == java.lang.Integer::class.java) {
            return 0
        }
        if (returnType == java.lang.Long.TYPE || returnType == java.lang.Long::class.java) {
            return 0L
        }
        if (returnType == java.lang.Float.TYPE || returnType == java.lang.Float::class.java) {
            return 0.0f
        }
        if (returnType == java.lang.Double.TYPE || returnType == java.lang.Double::class.java) {
            return 0.0
        }

        return null
    }

    private fun hookReactNative(classLoader: ClassLoader) {
        // Hook com.facebook.react.ReactActivity.createReactActivityDelegate to prevent custom delegate and TTI logger instantiation during Activity.<init>
        try {
            val reactActivityClass = classLoader.loadClass("com.facebook.react.ReactActivity")
            val methods = reactActivityClass.declaredMethods
            for (method in methods) {
                if (method.name == "createReactActivityDelegate" || method.name == "getMainComponentName") {
                    try {
                        hook(method).intercept { chain ->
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
            XLog.i("XHermes: ReactActivity delegate creation hooks installed successfully.")
        } catch (t: Throwable) {
            XLog.w("Failed to hook ReactActivity class", t)
        }

        // Hook all methods of ReactActivityDelegate to bypass React Native engine entirely when WebView injection is active
        try {
            val delegateClass = classLoader.loadClass("com.facebook.react.ReactActivityDelegate")
            val methods = delegateClass.declaredMethods
            for (method in methods) {
                if (Modifier.isAbstract(method.modifiers)) continue
                try {
                    hook(method).intercept { chain ->
                        if (ConfigManager.blockOriginalBundle && ConfigManager.injectWebView) {
                            XLog.i("XHermes: Bypassing ReactActivityDelegate.${method.name} to prevent React Native initialization.")
                            handleDelegateBypass(method, chain.args, chain.thisObject)
                        } else {
                            chain.proceed()
                        }
                    }
                } catch (t: Throwable) {
                    XLog.w("Failed to hook ReactActivityDelegate method: ${method.name}", t)
                }
            }
            XLog.i("XHermes: All ReactActivityDelegate methods hooked successfully.")
        } catch (t: Throwable) {
            XLog.e("Failed to hook ReactActivityDelegate class", t)
        }

        // Hook expo.modules.ReactActivityDelegateWrapper for Expo-based apps
        try {
            val expoDelegateClass = classLoader.loadClass("expo.modules.ReactActivityDelegateWrapper")
            val methods = expoDelegateClass.declaredMethods
            for (method in methods) {
                if (Modifier.isAbstract(method.modifiers)) continue
                try {
                    hook(method).intercept { chain ->
                        if (ConfigManager.blockOriginalBundle && ConfigManager.injectWebView) {
                            XLog.i("XHermes: Bypassing ReactActivityDelegateWrapper.${method.name} to prevent React Native/Expo initialization.")
                            handleDelegateBypass(method, chain.args, chain.thisObject)
                        } else {
                            chain.proceed()
                        }
                    }
                } catch (t: Throwable) {
                    XLog.w("Failed to hook ReactActivityDelegateWrapper method: ${method.name}", t)
                }
            }
            XLog.i("XHermes: All ReactActivityDelegateWrapper methods hooked successfully.")
        } catch (t: Throwable) {
            XLog.w("Failed to hook ReactActivityDelegateWrapper class (Not an Expo app)")
        }

        // Hook ReactInstanceManager.createReactContextInBackground to prevent engine initialization if blocking is enabled
        try {
            val reactInstanceManagerClass = classLoader.loadClass("com.facebook.react.ReactInstanceManager")
            val createMethod = reactInstanceManagerClass.getDeclaredMethod("createReactContextInBackground")
            hook(createMethod).intercept { chain ->
                if (ConfigManager.blockOriginalBundle) {
                    XLog.i("XHermes: Blocking ReactInstanceManager.createReactContextInBackground initialization to prevent C++ crash.")
                    null
                } else {
                    chain.proceed()
                }
            }
            XLog.i("XHermes: ReactInstanceManager.createReactContextInBackground hooked successfully.")
        } catch (t: Throwable) {
            XLog.w("ReactInstanceManager hook failed: " + t.message)
        }

        // Hook ReactHost.start (Bridgeless)
        try {
            val reactHostClass = classLoader.loadClass("com.facebook.react.runtime.ReactHost")
            val startMethod = reactHostClass.getDeclaredMethod("start")
            hook(startMethod).intercept { chain ->
                if (ConfigManager.blockOriginalBundle) {
                    XLog.i("XHermes: Blocking ReactHost.start initialization to prevent C++ crash.")
                    null
                } else {
                    chain.proceed()
                }
            }
            XLog.i("XHermes: ReactHost.start hooked successfully.")
        } catch (t: Throwable) {
            XLog.w("ReactHost hook failed: " + t.message)
        }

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
            
            hook(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get()) {
                    return@intercept chain.proceed()
                }
                try {
                    HookGuard.isInHook.set(true)
                    val thisObj = chain.thisObject!!
                    val loadSynchronously = chain.args[2] as Boolean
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
            
            hook(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get()) {
                    return@intercept chain.proceed()
                }
                try {
                    HookGuard.isInHook.set(true)
                    val thisObj = chain.thisObject!!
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

        if (!hookedAny) {
            XLog.w("Warning - No React Native loading APIs could be hooked.")
        }

        // Install Universal RN ViewManager & Lottie PropertyManager Exception Guards and Asset Auto-Recovery
        setupUniversalAssetAndUIProtection(classLoader)
    }

    private fun setupUniversalAssetAndUIProtection(classLoader: ClassLoader) {
        // 1. Universal Lottie In-Memory Asset Streamer (0 Disk Writes, Split-APK Compatible)
        try {
            val lottieManagerClasses = listOf(
                "com.airbnb.android.react.lottie.LottieAnimationViewManagerImpl",
                "com.airbnb.android.react.lottie.LottieAnimationViewManager"
            )
            for (className in lottieManagerClasses) {
                try {
                    val lottieClass = classLoader.loadClass(className)
                    for (method in lottieClass.declaredMethods) {
                        if (method.name == "setSourceDotLottieURI" || method.name == "setSourceUrl" || method.name == "setSourceJson") {
                            try {
                                hook(method).intercept { chain ->
                                    val view = chain.args.getOrNull(0) as? android.view.View
                                    val uriStr = chain.args.getOrNull(1) as? String
                                    val appCtx = savedAppContext

                                    if (view != null && !uriStr.isNullOrEmpty() && appCtx != null) {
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
                                                XLog.i("In-Memory Lottie streaming successful for '$fileName' (0 disk writes)")
                                                return@intercept null // Bypass disk FileInputStream completely
                                            } catch (_: Throwable) {
                                                stream.close()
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
            XLog.i("Universal Lottie In-Memory Asset Streamer installed (0 disk writes).")
        } catch (_: Throwable) {}

        // 2. Universal RN ViewManager & PropertyManager Exception Guard
        try {
            val viewManagerClass = classLoader.loadClass("com.facebook.react.uimanager.ViewManager")
            for (method in viewManagerClass.declaredMethods) {
                if (method.name == "createView" || method.name == "createViewInstance" || method.name == "updateProperties") {
                    try {
                        hook(method).intercept { chain ->
                            try {
                                chain.proceed()
                            } catch (t: Throwable) {
                                XLog.w("Suppressed RN ViewManager.${method.name} exception: " + t.message)
                                if (method.name == "createView" || method.name == "createViewInstance") {
                                    val ctx = chain.args.firstOrNull { it is Context } as? Context
                                    ctx?.let { android.view.View(it) }
                                } else {
                                    null
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
            XLog.i("Universal RN ViewManager exception guard installed.")
        } catch (_: Throwable) {}

        // 2. Universal Lottie PropertyManager & commitChanges Auto-Recovery Guard
        try {
            val lottiePropManager = classLoader.loadClass("com.airbnb.android.react.lottie.LottieAnimationViewPropertyManager")
            for (method in lottiePropManager.declaredMethods) {
                if (method.name == "commitChanges") {
                    try {
                        hook(method).intercept { chain ->
                            try {
                                val thiz = chain.thisObject
                                if (thiz != null) {
                                    for (f in thiz.javaClass.declaredFields) {
                                        if (f.type == String::class.java || f.type == java.io.File::class.java) {
                                            f.isAccessible = true
                                            val valObj = f.get(thiz)
                                            val path = if (valObj is java.io.File) valObj.absolutePath else valObj as? String
                                            if (!path.isNullOrEmpty() && path.contains("/files/raw/")) {
                                                autoExtractRawAssetIfNeeded(java.io.File(path))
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
            XLog.i("Universal Lottie PropertyManager crash guard & auto-extract installed.")
        } catch (_: Throwable) {}

        // 3. Universal FileInputStream Auto-Recovery for missing raw asset files
        try {
            val fileInputClass = java.io.FileInputStream::class.java
            for (ctor in fileInputClass.constructors) {
                val params = ctor.parameterTypes
                if (params.size == 1 && (params[0] == java.io.File::class.java || params[0] == String::class.java)) {
                    try {
                        hook(ctor).intercept { chain ->
                            val targetFile = if (chain.args[0] is java.io.File) {
                                chain.args[0] as java.io.File
                            } else {
                                java.io.File(chain.args[0] as String)
                            }
                            autoExtractRawAssetIfNeeded(targetFile)
                            chain.proceed()
                        }
                    } catch (_: Throwable) {}
                }
            }
            XLog.i("Universal FileInputStream asset recovery hook installed.")
        } catch (_: Throwable) {}
    }

    private fun autoExtractRawAssetIfNeeded(targetFile: java.io.File) {
        val appCtx = savedAppContext ?: return
        if (targetFile.exists()) return
        val pathStr = targetFile.absolutePath
        if (!pathStr.contains("/files/raw/")) return

        try {
            val fileName = targetFile.name
            val resName = fileName.substringBeforeLast('.').lowercase()

            // 1. Try Android Resources (res/raw/ & res/drawable/) - Primary React Native Asset Location
            val rawResId = appCtx.resources.getIdentifier(resName, "raw", appCtx.packageName)
            val targetResId = if (rawResId != 0) rawResId else appCtx.resources.getIdentifier(resName, "drawable", appCtx.packageName)

            if (targetResId != 0) {
                try {
                    appCtx.resources.openRawResource(targetResId).use { input ->
                        targetFile.parentFile?.mkdirs()
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                        try { targetFile.deleteOnExit() } catch (_: Throwable) {}
                        XLog.i("Auto-extracted raw asset '$fileName' from Android res/raw (ID: $targetResId) to ${targetFile.absolutePath}")
                        return
                    }
                } catch (e: Exception) {
                    XLog.w("Failed opening raw resource $targetResId: " + e.message)
                }
            }

            // 2. Try APK Assets (assets/)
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
                val parts = fileName.split("_")
                val baseName = parts.last()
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
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                        XLog.i("Auto-extracted raw asset '$fileName' from APK assets/$path to ${targetFile.absolutePath}")
                        return
                    }
                } catch (_: Exception) {}
            }

            val foundPath = findAssetRecursively(assets, "", fileName)
            if (foundPath != null) {
                assets.open(foundPath).use { input ->
                    targetFile.parentFile?.mkdirs()
                    targetFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                    XLog.i("Recursively auto-extracted raw asset '$fileName' from APK assets/$foundPath to ${targetFile.absolutePath}")
                }
            }
        } catch (t: Throwable) {
            XLog.w("Failed auto-extracting asset ${targetFile.name}: " + t.message)
        }
    }

    private fun findAssetStreamInMemory(assets: android.content.res.AssetManager, fileName: String): java.io.InputStream? {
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

    private fun findAssetRecursively(assets: android.content.res.AssetManager, dir: String, targetName: String): String? {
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

    private fun tryInstallJsiBridge(rnHost: Any) {
        if (!NativeFfiBridge.isNativeLoaded) return
        try {
            var runtimePtr = 0L
            // 1. Standard getJavaScriptContextHolder().get() (Legacy CatalystInstanceImpl & Bridgeless ReactInstance)
            try {
                val holderMethod = rnHost.javaClass.getMethod("getJavaScriptContextHolder")
                val holder = holderMethod.invoke(rnHost)
                if (holder != null) {
                    val getMethod = holder.javaClass.getMethod("get")
                    val ptr = getMethod.invoke(holder) as? Long ?: 0L
                    if (ptr != 0L) runtimePtr = ptr
                }
            } catch (_: Throwable) {}

            // 2. Fallback: declared getJavaScriptContext() on ReactInstance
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

            // Must install HostFunctions on the Hermes JS queue thread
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
                    val latch = java.util.concurrent.CountDownLatch(1)
                    val runOnQueue = jsQueueThread.javaClass.getMethod("runOnQueue", Runnable::class.java)
                    runOnQueue.invoke(jsQueueThread, Runnable {
                        try {
                            NativeFfiBridge.installJsiOnRuntime(runtimePtr)
                        } finally {
                            latch.countDown()
                        }
                    })
                    latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } else {
                NativeFfiBridge.installJsiOnRuntime(runtimePtr)
            }
        } catch (t: Throwable) {
            XLog.w("XHermes JSI install skipped (loopback fallback active): ${t.message}")
        }
    }

    private fun doPreInjection(catalystInstance: Any, loadSynchronously: Boolean) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(catalystInstance)
            val preludePath = savedAppContext?.let { ConfigManager.writeHermesPreludeFile(it) }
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

    private fun doPostInjection(catalystInstance: Any, loadSynchronously: Boolean) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            val preludePath = savedAppContext?.let { ConfigManager.writeHermesPreludeFile(it) }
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

    private fun doPreInjectionBridgeless(reactInstance: Any, jsBundleLoaderClass: Class<*>) {
        try {
            ConfigManager.loadLibrariesForStage("before_bundle")
            tryInstallJsiBridge(reactInstance)
            val preludePath = savedAppContext?.let { ConfigManager.writeHermesPreludeFile(it) }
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

    private fun doPostInjectionBridgeless(reactInstance: Any, jsBundleLoaderClass: Class<*>) {
        try {
            ConfigManager.loadLibrariesForStage("after_bundle")
            val preludePath = savedAppContext?.let { ConfigManager.writeHermesPreludeFile(it) }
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

    private fun setupSoLoaderHook(classLoader: ClassLoader) {
        try {
            val soLoaderClass = classLoader.loadClass("com.facebook.soloader.SoLoader")
            val methods = soLoaderClass.declaredMethods
            var hooked = false
            for (method in methods) {
                if (method.name == "init" && method.parameterTypes.isNotEmpty() && method.parameterTypes[0] == Context::class.java) {
                    XLog.i("XHermes: Found SoLoader.init, hooking...")
                    hook(method).intercept { chain ->
                        val result = chain.proceed()
                        XLog.i("XHermes: SoLoader.init called. Attempting to hook React Native...")
                        hookReactNative(classLoader)
                        result
                    }
                    hooked = true
                }
            }
            if (hooked) {
                XLog.i("XHermes: SoLoader init hooks registered successfully.")
            } else {
                XLog.i("XHermes: SoLoader init methods not found in declaredMethods.")
            }
        } catch (t: Throwable) {
            XLog.e("SoLoader init hook setup failed", t)
        }
    }

    private fun isWebViewIsolationActive(): Boolean {
        return ConfigManager.injectWebView && (ConfigManager.blockOriginalBundle || ConfigManager.hollowProcess)
    }

    private fun safeDefaultForReturnType(returnType: Class<*>): Any? {
        return when (returnType) {
            java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
            java.lang.Integer.TYPE, java.lang.Integer::class.java -> 0
            java.lang.Long.TYPE, java.lang.Long::class.java -> 0L
            java.lang.Float.TYPE, java.lang.Float::class.java -> 0f
            java.lang.Double.TYPE, java.lang.Double::class.java -> 0.0
            else -> null
        }
    }

    private fun hookReactActivityDelegateForWebView(classLoader: ClassLoader) {
        val delegateClassNames = listOf(
            "com.facebook.react.ReactActivityDelegate",
            "com.facebook.react.ReactDelegate",
        )
        val guardedMethods = setOf(
            "onCreate",
            "loadApp",
            "onResume",
            "onPause",
            "onDestroy",
            "onBackPressed",
            "onNewIntent",
            "onActivityResult",
            "onWindowFocusChanged",
            "onConfigurationChanged",
            "onKeyDown",
            "onKeyUp",
            "onKeyLongPress",
            "onUserLeaveHint",
            "onRequestPermissionsResult",
        )
        var hookedCount = 0
        for (clsName in delegateClassNames) {
            try {
                val cls = classLoader.loadClass(clsName)
                for (m in cls.declaredMethods) {
                    if (Modifier.isStatic(m.modifiers) || !guardedMethods.contains(m.name)) continue
                    try {
                        hook(m).intercept { chain ->
                            if (isWebViewIsolationActive()) {
                                if (m.name == "onBackPressed") {
                                    val wv = activeWebViewRef?.get()
                                    if (wv != null && wv.canGoBack()) {
                                        wv.post { wv.goBack() }
                                        return@intercept true
                                    }
                                    return@intercept false
                                }
                                XLog.i("WebView Isolation: short-circuited ${cls.simpleName}.${m.name}()")
                                return@intercept safeDefaultForReturnType(m.returnType)
                            }
                            chain.proceed()
                        }
                        hookedCount++
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
                // Class may not exist in non-RN or heavily obfuscated apps
            }
        }
        if (hookedCount > 0) {
            XLog.i("WebView Isolation: guarded $hookedCount ReactActivityDelegate/ReactDelegate lifecycle methods.")
        }
    }

    private fun hookActivityForWebView(classLoader: ClassLoader) {
        val activityClass = classLoader.loadClass("android.app.Activity")

        try {
            val attachBaseContextMethod = activityClass.getDeclaredMethod("attachBaseContext", Context::class.java)
            hook(attachBaseContextMethod).intercept { chain ->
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

        hook(onCreateMethod).intercept { chain ->
            val isWebViewMode = isWebViewIsolationActive()
            val isHollow = ConfigManager.hollowProcess || isWebViewMode
            val result = try {
                chain.proceed() // Let original onCreate run (satisfies super.onCreate requirement)
            } catch (t: Throwable) {
                if (isHollow) {
                    XLog.w("Suppressed Activity.onCreate exception in WebView/Hollow mode: " + t.message)
                    null
                } else {
                    throw t
                }
            }
            val activity = chain.thisObject as android.app.Activity

            if (isWebViewMode) {
                try {
                    XLog.i("XHermes: Injecting optimized WebView layout into ${activity.javaClass.name}...")
                    if (ConfigManager.enableWebViewDebugging) {
                        android.webkit.WebView.setWebContentsDebuggingEnabled(true)
                        XLog.i("XHermes: WebView debugging enabled.")
                    }

                    val webView = android.webkit.WebView(activity).apply {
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
                            ): Boolean {
                                return false
                            }
                        }
                        webChromeClient = android.webkit.WebChromeClient()

                        try {
                            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        } catch (_: Throwable) {}

                        setOnTouchListener { _, event ->
                            event.pointerCount > 1
                        }

                        val url = ConfigManager.webViewUrl.trim()
                        if (url.isNotEmpty()) {
                            XLog.i("XHermes: Loading WebView URL: $url")
                            loadUrl(url)
                        } else {
                            val fallbackHtml = """
                                <html>
                                <body style='background:#1C1B1F;color:#E6E1E5;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;font-family:sans-serif;'>
                                    <h2 style='color:#D0BCFF;'>XHermes WebView</h2>
                                    <p style='color:#CAC4D0;'>Yönlendirilecek sayfa ayarlanmadı.</p>
                                </body>
                                </html>
                            """.trimIndent()
                            loadDataWithBaseURL("file:///android_asset/", fallbackHtml, "text/html", "UTF-8", null)
                        }
                    }
                    activeWebViewRef = java.lang.ref.WeakReference(webView)
                    activity.setContentView(webView)
                    XLog.i("Layout successfully overridden with optimized WebView.")
                } catch (e: Exception) {
                    XLog.e("Error putting WebView on screen", e)
                }
            }
            result
        }

        // Forward Activity lifecycle (onResume / onPause / onDestroy / onBackPressed / onWindowFocusChanged) safely to WebView
        try {
            hook(activityClass.getDeclaredMethod("onResume")).intercept { chain ->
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
                        activeWebViewRef?.get()?.let { wv ->
                            wv.onResume()
                            wv.resumeTimers()
                        }
                    } catch (_: Throwable) {}
                }
                res
            }
        } catch (_: Throwable) {}

        try {
            hook(activityClass.getDeclaredMethod("onPause")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    try {
                        activeWebViewRef?.get()?.let { wv ->
                            wv.onPause()
                            wv.pauseTimers()
                        }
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
            hook(activityClass.getDeclaredMethod("onDestroy")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    try {
                        activeWebViewRef?.get()?.let { wv ->
                            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                            wv.stopLoading()
                            wv.destroy()
                        }
                        activeWebViewRef = null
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
            hook(activityClass.getDeclaredMethod("onBackPressed")).intercept { chain ->
                if (isWebViewIsolationActive()) {
                    val wv = activeWebViewRef?.get()
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                        return@intercept null
                    }
                    try {
                        (chain.thisObject as? android.app.Activity)?.finish()
                    } catch (_: Throwable) {}
                    return@intercept null
                }
                chain.proceed()
            }
        } catch (_: Throwable) {}

        try {
            hook(activityClass.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType)).intercept { chain ->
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
            hook(activityClass.getDeclaredMethod("onNewIntent", android.content.Intent::class.java)).intercept { chain ->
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
            hook(activityClass.getDeclaredMethod("onConfigurationChanged", android.content.res.Configuration::class.java)).intercept { chain ->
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
            hook(onCreateMethod).intercept { chain ->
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
                hook(onCreateMethod).intercept { chain ->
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

    private fun writeHookedPackageMarker(pkg: String) {
        try {
            val markerDir = java.io.File("/data/data/com.xhermes/files/hooked_packages")
            if (!markerDir.exists()) markerDir.mkdirs()
            val markerFile = java.io.File(markerDir, pkg)
            if (!markerFile.exists()) {
                markerFile.writeText(System.currentTimeMillis().toString())
                XLog.i("Hooked package marker written for $pkg")
            }
        } catch (t: Throwable) {
            XLog.w("Could not write hooked marker for $pkg", t)
        }
    }
}
