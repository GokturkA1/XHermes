package net.gokturka.xhermes.bridge

import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process

/**
 * Calls an exported ContentProvider's `call()` method from a privileged non-app process
 * (such as Shizuku / Sui / Nightzuku `app_process` UserService) where
 * `Context.getContentResolver().call(...)` fails with:
 * `Unable to find app for caller ... when getting content provider`.
 *
 * Uses `IActivityManager.getContentProviderExternal(...)` — the exact same AOSP mechanism
 * used by `adb shell content call` — so AMS starts the provider's lightweight process on
 * demand if closed, without requiring the daemon PID to be an AMS-managed App ProcessRecord.
 */
object ExternalProviderClient {
    fun call(
        authority: String,
        method: String,
        arg: String?,
        extras: Bundle?,
        userId: Int = 0,
    ): Bundle? {
        val am = getActivityManager()
            ?: throw IllegalStateException("IActivityManager unavailable")

        val token: IBinder = Binder()
        val holder = acquireExternalProvider(am, authority, userId, token)
            ?: throw IllegalStateException("ContentProvider '$authority' unavailable (holder=null)")

        try {
            val provider = holder.javaClass.getField("provider").get(holder)
                ?: throw IllegalStateException("ContentProvider '$authority' binder is null")
            return invokeProviderCall(provider, authority, method, arg, extras)
        } finally {
            releaseExternalProvider(am, authority, token, userId)
        }
    }

    private fun getActivityManager(): Any? {
        return try {
            val amClass = Class.forName("android.app.ActivityManager")
            amClass.getMethod("getService").invoke(null)
        } catch (_: Throwable) {
            try {
                val amnClass = Class.forName("android.app.ActivityManagerNative")
                amnClass.getMethod("getDefault").invoke(null)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun acquireExternalProvider(am: Any, authority: String, userId: Int, token: IBinder): Any? {
        val cls = am.javaClass
        // API 29+ (Android 10-16): getContentProviderExternal(String name, int userId, IBinder token, String tag)
        try {
            val m = cls.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java,
            )
            return m.invoke(am, authority, userId, token, "xhermes_daemon")
        } catch (_: NoSuchMethodException) {
            // Fall through to legacy signature
        }

        // API 21-28 (Android 5-9): getContentProviderExternal(String name, int userId, IBinder token)
        val mLegacy = cls.getMethod(
            "getContentProviderExternal",
            String::class.java,
            Int::class.javaPrimitiveType,
            IBinder::class.java,
        )
        return mLegacy.invoke(am, authority, userId, token)
    }

    private fun releaseExternalProvider(am: Any, authority: String, token: IBinder, userId: Int) {
        val cls = am.javaClass
        try {
            val m = cls.getMethod(
                "removeContentProviderExternalAsUser",
                String::class.java,
                IBinder::class.java,
                Int::class.javaPrimitiveType,
            )
            m.invoke(am, authority, token, userId)
            return
        } catch (_: Throwable) {}

        try {
            val m = cls.getMethod(
                "removeContentProviderExternal",
                String::class.java,
                IBinder::class.java,
            )
            m.invoke(am, authority, token)
        } catch (_: Throwable) {}
    }

    private fun invokeProviderCall(
        provider: Any,
        authority: String,
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        val cls = provider.javaClass
        val appId = Process.myUid() % 100_000
        val callingPkg = when (appId) {
            0 -> "root"
            2000 -> "com.android.shell"
            else -> "net.gokturka.xhermes"
        }

        // API 31+ (Android 12-16): call(AttributionSource, String authority, String method, String arg, Bundle extras)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val attrSource = AttributionSource.Builder(Process.myUid())
                    .setPackageName(callingPkg)
                    .build()
                val m = cls.getMethod(
                    "call",
                    AttributionSource::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                return m.invoke(provider, attrSource, authority, method, arg, extras) as? Bundle
            } catch (_: NoSuchMethodException) {
                // Fall through
            }
        }

        // API 30 (Android 11): call(String callingPkg, String attributionTag, String authority, String method, String arg, Bundle extras)
        try {
            val m = cls.getMethod(
                "call",
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                Bundle::class.java,
            )
            return m.invoke(provider, callingPkg, null, authority, method, arg, extras) as? Bundle
        } catch (_: NoSuchMethodException) {
            // Fall through
        }

        // API 29 (Android 10): call(String callingPkg, String authority, String method, String arg, Bundle extras)
        try {
            val m = cls.getMethod(
                "call",
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                Bundle::class.java,
            )
            return m.invoke(provider, callingPkg, authority, method, arg, extras) as? Bundle
        } catch (_: NoSuchMethodException) {
            // Fall through
        }

        // API 21-28: call(String callingPkg, String method, String arg, Bundle extras)
        val mLegacy = cls.getMethod(
            "call",
            String::class.java,
            String::class.java,
            String::class.java,
            Bundle::class.java,
        )
        return mLegacy.invoke(provider, callingPkg, method, arg, extras) as? Bundle
    }
}
