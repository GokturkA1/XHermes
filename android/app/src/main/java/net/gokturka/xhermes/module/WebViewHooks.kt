package net.gokturka.xhermes.module

import android.app.Activity
import android.content.Context
import android.webkit.WebView
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Installs Activity lifecycle hooks for WebView injection, hardware back navigation,
 * and delegate bypass exception suppression.
 */
internal class WebViewHooks(
    private val safeHookMethod: (Method) -> XposedInterface.HookBuilder,
) {
    private val webViewsLock = Any()
    private val activityWebViews = WeakHashMap<Activity, WebView>()

    fun getWebViewFor(obj: Any?): WebView? {
        val activity = (obj as? Activity) ?: try {
            obj?.javaClass?.getMethod("getActivity")?.invoke(obj) as? Activity
        } catch (_: Throwable) { null }
        synchronized(webViewsLock) {
            if (activity != null) return activityWebViews[activity]
            return activityWebViews.values.firstOrNull()
        }
    }

    fun handleDelegateBypass(method: Method, argsList: List<Any?>?, thisObj: Any?): Any? {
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

    fun installActivityHooks(classLoader: ClassLoader) {
        val activityClass = classLoader.loadClass("android.app.Activity")

        suppressLifecycleExceptions(activityClass, "attachBaseContext", Context::class.java)
        suppressLifecycleExceptions(activityClass, "onWindowFocusChanged", Boolean::class.javaPrimitiveType!!)
        suppressLifecycleExceptions(activityClass, "onNewIntent", android.content.Intent::class.java)
        suppressLifecycleExceptions(activityClass, "onConfigurationChanged", android.content.res.Configuration::class.java)

        val onCreateMethod = activityClass.getDeclaredMethod("onCreate", android.os.Bundle::class.java)
        safeHookMethod(onCreateMethod).intercept { chain ->
            val isWebViewMode = HookSharedHelpers.isWebViewIsolationActive()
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
                    synchronized(webViewsLock) { activityWebViews[activity] = webView }
                    activity.setContentView(webView)
                    XLog.i("Layout successfully overridden with optimized WebView.")
                } catch (t: Throwable) {
                    XLog.e("Error putting WebView on screen", t)
                }
            }
            result
        }

        try {
            safeHookMethod(activityClass.getDeclaredMethod("onResume")).intercept { chain ->
                val res = try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (HookSharedHelpers.isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onResume exception: " + t.message)
                        null
                    } else throw t
                }
                if (HookSharedHelpers.isWebViewIsolationActive()) {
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
            safeHookMethod(activityClass.getDeclaredMethod("onPause")).intercept { chain ->
                if (HookSharedHelpers.isWebViewIsolationActive()) {
                    try {
                        val activity = chain.thisObject as? Activity
                        val wv = if (activity != null) synchronized(webViewsLock) { activityWebViews[activity] } else null
                        wv?.onPause()
                    } catch (_: Throwable) {}
                }
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (HookSharedHelpers.isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onPause exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHookMethod(activityClass.getDeclaredMethod("onDestroy")).intercept { chain ->
                if (HookSharedHelpers.isWebViewIsolationActive()) {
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
                    if (HookSharedHelpers.isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.onDestroy exception: " + t.message)
                        null
                    } else throw t
                }
            }
        } catch (_: Throwable) {}

        try {
            safeHookMethod(activityClass.getDeclaredMethod("onBackPressed")).intercept { chain ->
                if (HookSharedHelpers.isWebViewIsolationActive()) {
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
    }

    private fun suppressLifecycleExceptions(activityClass: Class<*>, name: String, vararg params: Class<*>) {
        try {
            safeHookMethod(activityClass.getDeclaredMethod(name, *params)).intercept { chain ->
                try {
                    chain.proceed()
                } catch (t: Throwable) {
                    if (HookSharedHelpers.isWebViewIsolationActive() || ConfigManager.hollowProcess) {
                        XLog.w("Suppressed Activity.$name exception: " + t.message)
                        null
                    } else {
                        throw t
                    }
                }
            }
        } catch (_: Throwable) {}
    }
}
