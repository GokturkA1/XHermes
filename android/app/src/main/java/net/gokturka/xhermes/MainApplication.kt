package net.gokturka.xhermes

import android.app.Application
import com.facebook.react.PackageList
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import net.gokturka.xhermes.util.XposedRemoteStore
import rikka.sui.Sui

class MainApplication : Application(), ReactApplication {

  override val reactHost: ReactHost by lazy {
    getDefaultReactHost(
      context = applicationContext,
      packageList =
        PackageList(this).packages.apply {
          // Packages that cannot be autolinked yet can be added manually here, for example:
          add(XHermesPackage())
        },
    )
  }

  override fun onCreate() {
    super.onCreate()
    // Initialize Sui / Shizuku binder eagerly at process start (0ms delay before React Native boots)
    try {
      Sui.init(packageName)
    } catch (_: Throwable) {}
    XposedRemoteStore.init(this)
    loadReactNative(this)
  }
}
