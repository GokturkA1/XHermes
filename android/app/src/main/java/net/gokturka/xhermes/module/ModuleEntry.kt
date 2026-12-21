package net.gokturka.xhermes.module

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.reflect.Constructor
import java.lang.reflect.Method

object HookGuard {
    val isInHook: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }
}

/**
 * LibXposed API 101/102 module entry point (Vector / modern LSPosed / NPatch).
 * Coordinates self-scope detection, configuration loading, and focused hook installers
 * ([HollowProcessHooks], [ReactNativeHooks], [WebViewHooks]).
 */
class ModuleEntry : XposedModule() {
    @Volatile
    private var packageName: String? = null
    @Volatile
    private var applicationAttachHookInstalled = false
    @Volatile
    private var applicationContextReady = false
    @Volatile
    private var savedAppContext: Context? = null

    private fun safeHook(method: Method) =
        hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)

    private fun safeHook(ctor: Constructor<*>) =
        hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)

    private val webViewHooks = WebViewHooks(::safeHook)
    private val hollowProcessHooks = HollowProcessHooks(::safeHook, webViewHooks::handleDelegateBypass)
    private val reactNativeHooks = ReactNativeHooks(
        safeHookMethod = ::safeHook,
        safeHookCtor = ::safeHook,
        appContextProvider = { savedAppContext },
        handleDelegateBypass = webViewHooks::handleDelegateBypass,
    )

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        XLog.i("Loaded in process=" + param.processName)
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (!param.isFirstPackage) return
        val pkg = param.packageName

        if (pkg == "android") {
            tryDetachModule()
            return
        }

        if (pkg == "net.gokturka.xhermes") {
            installSelfScopeHook(param.defaultClassLoader)
            return
        }

        packageName = pkg
        installApplicationAttachHook()
    }

    private fun installSelfScopeHook(classLoader: ClassLoader) {
        try {
            val statusClass = classLoader.loadClass("net.gokturka.xhermes.ModuleStatus")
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

            XLog.i("Self-scope activation hook installed for net.gokturka.xhermes ($fwLabel).")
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
        } catch (_: Throwable) {}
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

        val enabled = ConfigManager.loadConfig(appContext, resolvedPkg, this)

        // Register this package as hooked asynchronously so Application.attach never stalls on IPC
        Thread({
            var registered = false
            try {
                val uri = Uri.parse("content://net.gokturka.xhermes.provider/register_hook")
                val values = ContentValues().apply { put("package_name", resolvedPkg) }
                if (appContext.contentResolver.insert(uri, values) != null) {
                    registered = true
                    XLog.i("Registered hooked package '$resolvedPkg' via ContentProvider.")
                }
            } catch (_: Throwable) {
                // ContentProvider may be filtered by Android 11+ AppsFilter / HMA; try loopback fallback below
            }
            if (!registered) {
                if (NativeFfiBridge.registerHookViaLoopback(resolvedPkg, this)) {
                    XLog.i("Registered hooked package '$resolvedPkg' via loopback fallback.")
                }
            }
        }, "XHermesRegisterHook").apply { isDaemon = true }.start()

        if (!enabled) {
            XLog.i("Target app is not enabled in settings. Skipping hooks.")
            tryDetachModule()
            return
        }

        try {
            allowLoopbackCleartextForFfi(classLoader)
            ConfigManager.loadLibrariesForStage("early")
        } catch (t: Throwable) {
            XLog.e("XHermes", "Early dynamic library loading failed", t)
        }

        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("Hollow Process enabled - Installing pre-instantiation & ContentProvider hooks...")
                hollowProcessHooks.installPreInstantiationHooks(classLoader)
                hollowProcessHooks.hookContentProviders(classLoader)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Failed to setup Hollow Process hooks", t)
            }
        }

        try {
            XLog.i("Initializing React Native hooks...")
            val hooked = reactNativeHooks.hookReactNative(classLoader)
            if (!hooked) {
                XLog.i("Direct React Native hooks did not match yet. Listening for SoLoader...")
                reactNativeHooks.setupSoLoaderHook(classLoader)
            }
        } catch (t: Throwable) {
            XLog.e("XHermes", "Direct React Native hooks failed. Listening for SoLoader...", t)
            reactNativeHooks.setupSoLoaderHook(classLoader)
        }

        if (ConfigManager.hollowProcess) {
            try {
                XLog.i("Initializing Application onCreate hooks for Hollow Process...")
                val targetAppClass = appContext.applicationInfo?.className ?: "android.app.Application"
                hollowProcessHooks.hookApplicationOnCreate(classLoader, targetAppClass)
            } catch (t: Throwable) {
                XLog.e("XHermes", "Application onCreate hook failed", t)
            }
        }

        try {
            XLog.i("Initializing Activity WebView hooks...")
            webViewHooks.installActivityHooks(classLoader)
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
                    if (host == "127.0.0.1" || host == "localhost") true else chain.proceed()
                }
                XLog.i("Loopback cleartext permission hook installed on $clsName.")
            } catch (_: Throwable) {}
        }
    }
}
