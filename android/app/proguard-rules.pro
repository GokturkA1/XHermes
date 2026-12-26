# Add project specific ProGuard/R8 rules here.
# By default, the flags in this file are appended to flags specified
# in proguard-android-optimize.txt.

# General JNI & Metadata
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class androidx.annotation.Keep
-keep @androidx.annotation.Keep class * { *; }

# LibXposed API 102 rules
-dontwarn io.github.libxposed.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# XHermes module entry, hooks & self-scope probe
-keep class net.gokturka.xhermes.ModuleStatus { *; }
-keep class net.gokturka.xhermes.module.ModuleEntry {
    public <init>();
    *;
}
-keep class net.gokturka.xhermes.module.** { *; }
-keep class io.github.libxposed.service.** { *; }

# Shizuku / Sui / AIDL UserService (loaded via reflection in separate process)
-keep class net.gokturka.xhermes.XHermesShizukuService { *; }
-keep class net.gokturka.xhermes.I* { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# React Native bridge (@ReactMethod & Package)
-keep class net.gokturka.xhermes.XHermesModule { *; }
-keep class net.gokturka.xhermes.XHermesPackage { *; }
-keepclassmembers class * extends com.facebook.react.bridge.ReactContextBaseJavaModule {
    @com.facebook.react.bridge.ReactMethod <methods>;
}
-dontwarn com.facebook.react.**

# Third-party libraries (ZXing, OkHttp, XZ)
-dontwarn com.google.zxing.**
-dontwarn com.journeyapps.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.tukaani.xz.**
