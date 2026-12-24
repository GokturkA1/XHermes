package net.gokturka.xhermes.module

import android.content.Context
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Installs React Native bundle interception hooks (Legacy `CatalystInstanceImpl` &
 * Bridgeless `ReactInstance`), `SoLoader.init` fallback listener, delegate isolation,
 * and universal Lottie/ViewManager asset recovery guards.
 */
internal class ReactNativeHooks(
    private val safeHookMethod: (Method) -> XposedInterface.HookBuilder,
    private val safeHookCtor: (Constructor<*>) -> XposedInterface.HookBuilder,
    private val appContextProvider: () -> Context?,
    private val handleDelegateBypass: (Method, List<Any?>?, Any?) -> Any?,
) {
    private val rnHooksInstalled = AtomicBoolean(false)
    private val soLoaderHookInstalled = AtomicBoolean(false)

    fun hookReactNative(classLoader: ClassLoader): Boolean {
        if (rnHooksInstalled.get()) return true

        // Hook ReactActivity delegate creation for Hollow mode
        try {
            val reactActivityClass = classLoader.loadClass("com.facebook.react.ReactActivity")
            for (method in reactActivityClass.declaredMethods) {
                if (method.name == "createReactActivityDelegate" || method.name == "getMainComponentName") {
                    try {
                        safeHookMethod(method).intercept { chain ->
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

        // Unified bypass hook for ReactActivityDelegate, ReactDelegate, and Expo wrapper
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
                        safeHookMethod(method).intercept { chain ->
                            if (HookSharedHelpers.isWebViewIsolationActive()) {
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

        // Block ReactInstanceManager.createReactContextInBackground when WebView isolation is active
        try {
            val reactInstanceManagerClass = classLoader.loadClass("com.facebook.react.ReactInstanceManager")
            val createMethod = reactInstanceManagerClass.getDeclaredMethod("createReactContextInBackground")
            safeHookMethod(createMethod).intercept { chain ->
                if (HookSharedHelpers.isWebViewIsolationActive()) {
                    XLog.i("XHermes: Blocking ReactInstanceManager.createReactContextInBackground (WebView isolation).")
                    null
                } else {
                    chain.proceed()
                }
            }
        } catch (_: Throwable) {}

        // Block ReactHost.start (Bridgeless) when WebView isolation is active
        try {
            val reactHostClass = classLoader.loadClass("com.facebook.react.runtime.ReactHost")
            val startMethod = reactHostClass.getDeclaredMethod("start")
            safeHookMethod(startMethod).intercept { chain ->
                if (HookSharedHelpers.isWebViewIsolationActive()) {
                    XLog.i("XHermes: Blocking ReactHost.start (WebView isolation).")
                    HookSharedHelpers.createCompletedBoltsTask(classLoader)
                } else {
                    chain.proceed()
                }
            }
        } catch (_: Throwable) {}

        var legacyHooked = false
        var bridgelessHooked = false

        // 1. Legacy: CatalystInstanceImpl.loadScriptFromAssets
        try {
            val catalystClass = classLoader.loadClass("com.facebook.react.bridge.CatalystInstanceImpl")
            val loadMethod = catalystClass.getDeclaredMethod(
                "loadScriptFromAssets",
                android.content.res.AssetManager::class.java,
                String::class.java,
                Boolean::class.javaPrimitiveType,
            )
            safeHookMethod(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get() == true) return@intercept chain.proceed()
                val thisObj = chain.thisObject ?: return@intercept chain.proceed()
                val originalAssetUrl = (chain.args.getOrNull(1) as? String)?.takeIf { it.isNotBlank() }
                val loadSynchronously = (chain.args.getOrNull(2) as? Boolean) ?: false
                var resolvedSourceUrl: String? = originalAssetUrl
                try {
                    HookGuard.isInHook.set(true)
                    XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets called. Executing pre-injection...")
                    HookSharedHelpers.doPreInjection(appContextProvider(), thisObj, loadSynchronously, originalAssetUrl)
                    val result = if (ConfigManager.blockOriginalBundle) {
                        XLog.i("XHermes: Blocking original bundle load.")
                        null
                    } else {
                        chain.proceed()
                    }
                    resolvedSourceUrl = HookSharedHelpers.readSourceUrl(thisObj) ?: originalAssetUrl
                    XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets completed. Executing post-injection...")
                    HookSharedHelpers.doPostInjection(appContextProvider(), thisObj, loadSynchronously, resolvedSourceUrl)
                    result
                } finally {
                    if (resolvedSourceUrl != null) {
                        HookSharedHelpers.restoreSourceUrl(thisObj, resolvedSourceUrl)
                    }
                    HookGuard.isInHook.set(false)
                }
            }
            XLog.i("XHermes: Legacy API (CatalystInstanceImpl.loadScriptFromAssets) hooked successfully.")
            legacyHooked = true
        } catch (t: Throwable) {
            if (t is ClassNotFoundException) {
                XLog.d("XHermes: Legacy CatalystInstanceImpl not present in this app.")
            } else {
                XLog.i("XHermes: CatalystInstanceImpl.loadScriptFromAssets hook skipped: ${t.message}")
            }
        }

        // 2. Bridgeless: ReactInstance.loadJSBundle
        try {
            val reactInstanceClass = classLoader.loadClass("com.facebook.react.runtime.ReactInstance")
            val jsBundleLoaderClass = classLoader.loadClass("com.facebook.react.bridge.JSBundleLoader")
            val loadMethod = reactInstanceClass.getDeclaredMethod("loadJSBundle", jsBundleLoaderClass)
            safeHookMethod(loadMethod).intercept { chain ->
                if (HookGuard.isInHook.get() == true) return@intercept chain.proceed()
                val thisObj = chain.thisObject ?: return@intercept chain.proceed()
                val preSourceUrl = HookSharedHelpers.readSourceUrl(thisObj)
                var resolvedSourceUrl: String? = preSourceUrl
                try {
                    HookGuard.isInHook.set(true)
                    XLog.i("XHermes: ReactInstance.loadJSBundle called. Executing pre-injection...")
                    HookSharedHelpers.doPreInjectionBridgeless(appContextProvider(), thisObj, jsBundleLoaderClass, preSourceUrl)
                    val result = if (ConfigManager.blockOriginalBundle) {
                        XLog.i("XHermes: Blocking original bundle load (Bridgeless).")
                        null
                    } else {
                        chain.proceed()
                    }
                    resolvedSourceUrl = (result as? String)?.takeIf { it.isNotBlank() }
                        ?: HookSharedHelpers.readSourceUrl(thisObj)
                        ?: preSourceUrl
                    XLog.i("XHermes: ReactInstance.loadJSBundle completed. Executing post-injection...")
                    HookSharedHelpers.doPostInjectionBridgeless(appContextProvider(), thisObj, jsBundleLoaderClass, resolvedSourceUrl)
                    result
                } finally {
                    if (resolvedSourceUrl != null) {
                        HookSharedHelpers.restoreSourceUrl(thisObj, resolvedSourceUrl)
                    }
                    HookGuard.isInHook.set(false)
                }
            }
            XLog.i("XHermes: Bridgeless API (ReactInstance.loadJSBundle) hooked successfully.")
            bridgelessHooked = true
        } catch (t: Throwable) {
            if (legacyHooked && t is ClassNotFoundException) {
                XLog.d("XHermes: Bridgeless ReactInstance not present (Legacy RN active).")
            } else if (t is ClassNotFoundException) {
                XLog.d("XHermes: Bridgeless ReactInstance not present in this app.")
            } else {
                XLog.i("XHermes: ReactInstance.loadJSBundle hook skipped: ${t.message}")
            }
        }

        val hookedAny = legacyHooked || bridgelessHooked

        if (hookedAny && rnHooksInstalled.compareAndSet(false, true)) {
            setupUniversalAssetAndUIProtection(classLoader)
        } else if (!hookedAny) {
            XLog.w("Warning - No React Native loading APIs could be hooked yet.")
        }
        return hookedAny
    }

    fun setupSoLoaderHook(classLoader: ClassLoader) {
        if (!soLoaderHookInstalled.compareAndSet(false, true)) return
        try {
            val soLoaderClass = classLoader.loadClass("com.facebook.soloader.SoLoader")
            var hooked = false
            for (method in soLoaderClass.declaredMethods) {
                if (method.name == "init" && method.parameterTypes.isNotEmpty() && method.parameterTypes[0] == Context::class.java) {
                    safeHookMethod(method).intercept { chain ->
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

    private fun setupUniversalAssetAndUIProtection(classLoader: ClassLoader) {
        // 1. Universal Lottie In-Memory Asset Streamer
        try {
            val lottieManagerClasses = listOf(
                "com.airbnb.android.react.lottie.LottieAnimationViewManagerImpl",
                "com.airbnb.android.react.lottie.LottieAnimationViewManager",
            )
            for (className in lottieManagerClasses) {
                try {
                    val lottieClass = classLoader.loadClass(className)
                    for (method in lottieClass.declaredMethods) {
                        if (method.name == "setSourceDotLottieURI" || method.name == "setSourceUrl") {
                            try {
                                safeHookMethod(method).intercept { chain ->
                                    val view = chain.args.getOrNull(0) as? android.view.View
                                    val uriStr = chain.args.getOrNull(1) as? String
                                    val appCtx = appContextProvider()

                                    if (view != null && !uriStr.isNullOrEmpty() && uriStr.length < 512 && appCtx != null) {
                                        val fileName = uriStr.substringAfterLast('/')
                                        val stream = HookSharedHelpers.findAssetStreamInMemory(appCtx.assets, fileName)
                                        if (stream != null) {
                                            try {
                                                val setAnimMethod = view.javaClass.getMethod(
                                                    "setAnimation",
                                                    java.io.InputStream::class.java,
                                                    String::class.java,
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

        // 2. Universal RN ViewManager Exception Guard
        try {
            val viewManagerClass = classLoader.loadClass("com.facebook.react.uimanager.ViewManager")
            for (method in viewManagerClass.declaredMethods) {
                if (method.name == "createView" || method.name == "createViewInstance" || method.name == "updateProperties") {
                    try {
                        safeHookMethod(method).intercept { chain ->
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

        // 3. Universal Lottie PropertyManager commitChanges Auto-Recovery Guard
        try {
            val lottiePropManager = classLoader.loadClass("com.airbnb.android.react.lottie.LottieAnimationViewPropertyManager")
            for (method in lottiePropManager.declaredMethods) {
                if (method.name == "commitChanges") {
                    try {
                        safeHookMethod(method).intercept { chain ->
                            try {
                                val thiz = chain.thisObject
                                if (thiz != null) {
                                    for (f in thiz.javaClass.declaredFields) {
                                        if (f.type == String::class.java || f.type == File::class.java) {
                                            f.isAccessible = true
                                            val valObj = f.get(thiz)
                                            val path = if (valObj is File) valObj.absolutePath else valObj as? String
                                            if (!path.isNullOrEmpty() && path.contains("/files/raw/")) {
                                                HookSharedHelpers.autoExtractRawAssetIfNeeded(appContextProvider(), File(path))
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

        // 4. Universal FileInputStream Auto-Recovery for missing raw asset files
        try {
            val fileInputClass = java.io.FileInputStream::class.java
            for (ctor in fileInputClass.constructors) {
                val params = ctor.parameterTypes
                if (params.size == 1 && (params[0] == File::class.java || params[0] == String::class.java)) {
                    try {
                        safeHookCtor(ctor).intercept { chain ->
                            val arg0 = chain.args.getOrNull(0)
                            val targetFile = when (arg0) {
                                is File -> arg0
                                is String -> if (arg0.contains("/files/raw/")) File(arg0) else null
                                else -> null
                            }
                            if (targetFile != null) {
                                HookSharedHelpers.autoExtractRawAssetIfNeeded(appContextProvider(), targetFile)
                            }
                            chain.proceed()
                        }
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }
}
