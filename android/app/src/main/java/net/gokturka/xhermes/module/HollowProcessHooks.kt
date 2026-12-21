package net.gokturka.xhermes.module

import android.app.Activity
import android.content.Context
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Installs Hollow Process hooks (`Instrumentation.newActivity`, `AppComponentFactory`,
 * `ContentProvider.attachInfo` / `onCreate`, and `Application.onCreate`).
 */
internal class HollowProcessHooks(
    private val safeHookMethod: (Method) -> XposedInterface.HookBuilder,
    private val handleDelegateBypass: (Method, List<Any?>?, Any?) -> Any?,
) {
    private val hookedActivityClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())
    private val hookedProviderClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    fun installPreInstantiationHooks(classLoader: ClassLoader) {
        try {
            val instrumentationClass = classLoader.loadClass("android.app.Instrumentation")
            for (method in instrumentationClass.declaredMethods) {
                if (method.name == "newActivity") {
                    try {
                        safeHookMethod(method).intercept { chain ->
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
                        safeHookMethod(method).intercept { chain ->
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

    fun hookContentProviders(classLoader: ClassLoader) {
        try {
            val cpClass = classLoader.loadClass("android.content.ContentProvider")
            val providerInfoClass = classLoader.loadClass("android.content.pm.ProviderInfo")
            val attachInfoMethod = cpClass.getDeclaredMethod("attachInfo", Context::class.java, providerInfoClass)
            safeHookMethod(attachInfoMethod).intercept { chain ->
                if (ConfigManager.hollowProcess) {
                    val concreteClass = chain.thisObject?.javaClass
                    val pkg = concreteClass?.`package`?.name ?: ""
                    val isSystemOrWebView = pkg.startsWith("net.gokturka.xhermes") ||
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
                                    safeHookMethod(onCreateMethod).intercept { _ ->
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

    fun hookApplicationOnCreate(classLoader: ClassLoader, targetAppClass: String) {
        try {
            XLog.i("Hooking target custom application class: $targetAppClass")
            val appClass = classLoader.loadClass(targetAppClass)
            val onCreateMethod = appClass.getDeclaredMethod("onCreate")
            safeHookMethod(onCreateMethod).intercept { chain ->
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
                safeHookMethod(onCreateMethod).intercept { chain ->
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

    private fun hookActivityHierarchyMethods(classLoader: ClassLoader, className: String) {
        try {
            var currentClass: Class<*>? = classLoader.loadClass(className)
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
                                safeHookMethod(m).intercept { chain ->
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
                                safeHookMethod(m).intercept { chain ->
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
}
