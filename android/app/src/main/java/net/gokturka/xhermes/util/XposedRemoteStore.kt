package net.gokturka.xhermes.util

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import net.gokturka.xhermes.BuildConfig
import net.gokturka.xhermes.SettingsProvider
import net.gokturka.xhermes.bridge.ReplLoopbackServer
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Mirrors sanitized per-package configs and native binaries (FFI bridge, dynamic `.so` libs,
 * Frida Gadget) into LibXposed API 102 `XposedService` (`getRemotePreferences` + `openRemoteFile`).
 *
 * This guarantees hooked target apps can always load their configuration and native libraries
 * on Android 11+ even when `AppsFilter` package visibility or Hide My Applist (HMA) blocks
 * direct `ContentProvider` IPC to `net.gokturka.xhermes.provider`.
 */
object XposedRemoteStore {
    private const val TAG = "XHermesRemoteStore"
    private val KNOWN_ABIS = arrayOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "XHermesRemoteSync").apply { isDaemon = true }
    }

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeService: XposedService? = null

    @Volatile
    private var bindLatch: CountDownLatch = CountDownLatch(1)

    @Volatile
    private var ffiSyncedInProcess = false

    private val syncedLibStamps = ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
        if (initialized) return
        initialized = true
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        try {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    activeService = service
                    bindLatch.countDown()
                    Log.i(TAG, "Bound to XposedService: ${service.frameworkName} ${service.frameworkVersion} (API ${service.apiVersion})")
                    val ctx = appContext ?: return
                    // Publish loopback REPL endpoint FIRST (<2ms) before heavy config/.so sync
                    publishReplEndpointNow(ctx, service)
                    syncExecutor.execute {
                        syncAllLocked(ctx, service, null)
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    if (activeService === service) {
                        activeService = null
                        bindLatch = CountDownLatch(1)
                    }
                    Log.w(TAG, "XposedService died")
                }
            })
        } catch (t: Throwable) {
            Log.w(TAG, "XposedServiceHelper registration skipped: ${t.message}")
        }
    }

    /**
     * Ensures the 127.0.0.1 loopback REPL broker is running and its port/token are published
     * to LibXposed RemotePreferences (waits briefly on cold provider wake-up if service is binding).
     */
    fun ensureReplReady(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        if (!initialized) init(appCtx)
        ReplLoopbackServer.ensureStarted(appCtx)
        var svc = activeService
        if (svc == null) {
            try {
                bindLatch.await(2000L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            svc = activeService
        }
        if (svc != null) {
            publishReplEndpointNow(appCtx, svc)
        } else {
            Log.w(TAG, "ensureReplReady: XposedService not bound yet; loopback REPL endpoint could not be published.")
        }
    }

    private fun publishReplEndpointNow(context: Context, service: XposedService) {
        try {
            if ((service.frameworkProperties and XposedService.PROP_CAP_REMOTE) == 0L) {
                Log.w(TAG, "publishReplEndpointNow: framework lacks PROP_CAP_REMOTE; skipping RemotePreferences publish.")
                return
            }
            val endpoint = ReplLoopbackServer.ensureStarted(context) ?: return
            val replPrefs = service.getRemotePreferences(RemoteIpcNames.REMOTE_REPL_GROUP)
            val curPort = try { replPrefs.getInt(RemoteIpcNames.KEY_REPL_PORT, 0) } catch (_: Throwable) { 0 }
            val curTok = try { replPrefs.getString(RemoteIpcNames.KEY_REPL_TOKEN, "") } catch (_: Throwable) { "" }
            if (curPort != endpoint.first || curTok != endpoint.second) {
                replPrefs.edit()
                    .putInt(RemoteIpcNames.KEY_REPL_PORT, endpoint.first)
                    .putString(RemoteIpcNames.KEY_REPL_TOKEN, endpoint.second)
                    .commit()
                Log.i(TAG, "Published loopback REPL endpoint (127.0.0.1:${endpoint.first}) to LibXposed RemotePreferences.")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to publish loopback REPL endpoint: ${t.message}")
        }
    }

    fun isServiceBound(): Boolean = activeService != null

    /**
     * Waits briefly for XposedService to bind on cold provider start (0ms no-op when already bound).
     */
    fun awaitBoundBriefly(context: Context, timeoutMs: Long = 300L): Boolean {
        if (activeService != null) return true
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        if (!initialized) init(appCtx)
        if (activeService != null) return true
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        try {
            bindLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return activeService != null
    }

    fun getFrameworkLabel(): String? {
        val svc = activeService ?: return null
        return try {
            "${svc.frameworkName} ${svc.frameworkVersion} (API ${svc.apiVersion})"
        } catch (_: Throwable) {
            null
        }
    }

    fun getModuleScopePackages(): Set<String> {
        val svc = activeService ?: return emptySet()
        return try {
            val out = LinkedHashSet<String>()
            for (pkg in svc.scope) {
                val clean = pkg.trim()
                if (clean.isNotEmpty() && clean != "net.gokturka.xhermes") {
                    out.add(clean)
                }
            }
            out
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun getRunningHookedPackages(): Set<String> {
        val svc = activeService ?: return emptySet()
        return try {
            val targets = svc.javaClass.getMethod("getRunningTargets").invoke(svc) as? List<*> ?: return emptySet()
            val out = LinkedHashSet<String>()
            for (t in targets) {
                if (t == null) continue
                val proc = t.javaClass.getMethod("getProcessName").invoke(t) as? String ?: continue
                val basePkg = proc.substringBefore(':').trim()
                if (basePkg.isNotEmpty() && basePkg != "net.gokturka.xhermes") {
                    out.add(basePkg)
                }
            }
            out
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun syncConfigsAsync(context: Context, configsJson: String) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        val svc = activeService ?: return
        syncExecutor.execute {
            syncAllLocked(appCtx, svc, configsJson)
        }
    }

    private fun syncAllLocked(context: Context, service: XposedService, overrideConfigsJson: String?) {
        try {
            if ((service.frameworkProperties and XposedService.PROP_CAP_REMOTE) == 0L) {
                Log.w(TAG, "Xposed framework does not advertise PROP_CAP_REMOTE; skipping remote sync.")
                return
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query XposedService properties: ${t.message}")
            return
        }

        val rawJson = overrideConfigsJson ?: synchronized(SettingsProvider.CONFIGS_LOCK) {
            context.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
                .getString("configs_json", "[]") ?: "[]"
        }

        // 0. Always ensure loopback REPL endpoint is published immediately
        publishReplEndpointNow(context, service)

        // 1. Sync sanitized per-package configs into RemotePreferences (never leak remote tokens/metadata)
        val referencedLibPaths = LinkedHashSet<String>()
        try {
            val arr = JSONArray(rawJson)
            val perPkg = LinkedHashMap<String, String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val targetPkg = obj.optString("targetPackage", "").trim()
                if (targetPkg.isEmpty() || targetPkg == "__xhermes_metadata__" || obj.optString("id") == "__metadata__") {
                    continue
                }
                val key = RemoteIpcNames.configKeyForPackage(targetPkg)
                perPkg[key] = obj.toString()

                if (obj.optBoolean("enabled", false) && obj.optBoolean("dynamicLibrariesEnabled", false)) {
                    val fg = obj.optJSONObject("fridaGadget")
                    if (fg != null && fg.optBoolean("enabled", false)) {
                        val fn = fg.optString("fileName", "").trim()
                        if (fn.isNotEmpty()) referencedLibPaths.add(fn)
                    }
                    val libs = obj.optJSONArray("dynamicLibraries")
                    if (libs != null) {
                        for (j in 0 until libs.length()) {
                            val lib = libs.optJSONObject(j) ?: continue
                            if (!lib.optBoolean("enabled", true)) continue
                            val fn = lib.optString("fileName", "").trim()
                            if (fn.isNotEmpty()) referencedLibPaths.add(fn)
                        }
                    }
                }
            }

            val remotePrefs = service.getRemotePreferences(RemoteIpcNames.REMOTE_PREFS_GROUP)
            val editor = remotePrefs.edit()
            val existingKeys = try { remotePrefs.all.keys.toSet() } catch (_: Throwable) { emptySet() }
            for (oldKey in existingKeys) {
                if (!perPkg.containsKey(oldKey)) {
                    editor.remove(oldKey)
                }
            }
            for ((k, v) in perPkg) {
                editor.putString(k, v)
            }
            editor.apply()
            Log.i(TAG, "Synced ${perPkg.size} package config(s) to LibXposed RemotePreferences.")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to sync RemotePreferences: ${t.message}")
        }

        // 2. Mirror built-in libxhermes_ffi.so for available ABIs into RemoteFiles (cached per APK version)
        syncFfiBinariesIfNeeded(context, service)

        // 3. Mirror referenced user .so libraries / Frida Gadget into RemoteFiles (skip unchanged)
        syncReferencedLibraries(context, service, referencedLibPaths)
    }

    private fun syncFfiBinariesIfNeeded(context: Context, service: XposedService) {
        if (ffiSyncedInProcess) return
        val verStamp = "${BuildConfig.VERSION_NAME}:${BuildConfig.VERSION_CODE}"
        val metaPrefs = context.getSharedPreferences("net.gokturka.xhermes_remote_meta", Context.MODE_PRIVATE)
        if (metaPrefs.getString("ffi_synced_ver", null) == verStamp) {
            val remoteFiles = try { service.listRemoteFiles().toSet() } catch (_: Throwable) { emptySet() }
            if (remoteFiles.any { it.startsWith("ffi_") && it.endsWith(".so") }) {
                ffiSyncedInProcess = true
                return
            }
        }
        val apkPath = context.applicationInfo?.sourceDir
        if (!apkPath.isNullOrEmpty() && File(apkPath).isFile) {
            try {
                ZipFile(apkPath).use { zip ->
                    for (abi in KNOWN_ABIS) {
                        val entry = zip.getEntry("lib/$abi/libxhermes_ffi.so") ?: continue
                        val remoteName = RemoteIpcNames.remoteFfiFileName(abi)
                        zip.getInputStream(entry).use { input ->
                            writeRemoteFile(service, remoteName, input)
                        }
                    }
                }
                ffiSyncedInProcess = true
                metaPrefs.edit().putString("ffi_synced_ver", verStamp).apply()
                return
            } catch (t: Throwable) {
                Log.w(TAG, "APK FFI remote sync fallback: ${t.message}")
            }
        }
        // Fallback: nativeLibraryDir (when extractNativeLibs=true)
        try {
            val nativeDir = context.applicationInfo?.nativeLibraryDir
            if (!nativeDir.isNullOrEmpty()) {
                val ffiFile = File(nativeDir, "libxhermes_ffi.so")
                if (ffiFile.isFile) {
                    val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
                    FileInputStream(ffiFile).use { input ->
                        writeRemoteFile(service, RemoteIpcNames.remoteFfiFileName(abi), input)
                    }
                    ffiSyncedInProcess = true
                    metaPrefs.edit().putString("ffi_synced_ver", verStamp).apply()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to sync nativeLibraryDir FFI binary: ${t.message}")
        }
    }

    private fun syncReferencedLibraries(context: Context, service: XposedService, relPaths: Set<String>) {
        val activeRemoteNames = HashSet<String>()
        for (relPath in relPaths) {
            try {
                val localFile = LibraryStorageUtil.resolveSafeLibFile(context, relPath)
                if (!localFile.isFile) continue
                val remoteName = RemoteIpcNames.remoteLibFileName(relPath)
                activeRemoteNames.add(remoteName)
                val stamp = "${localFile.length()}:${localFile.lastModified()}"
                if (syncedLibStamps[remoteName] == stamp) continue
                FileInputStream(localFile).use { input ->
                    writeRemoteFile(service, remoteName, input)
                }
                syncedLibStamps[remoteName] = stamp
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to sync remote library '$relPath': ${t.message}")
            }
        }
        // Prune orphaned user library RemoteFiles (never touch built-in ffi_*.so)
        try {
            for (existing in service.listRemoteFiles()) {
                if (existing.startsWith("lib_") && !activeRemoteNames.contains(existing)) {
                    service.deleteRemoteFile(existing)
                    syncedLibStamps.remove(existing)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun writeRemoteFile(service: XposedService, remoteName: String, input: InputStream) {
        val pfd: ParcelFileDescriptor = service.openRemoteFile(remoteName)
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                try {
                    out.channel.truncate(0)
                    out.channel.position(0)
                } catch (_: Throwable) {}
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        }
    }
}
