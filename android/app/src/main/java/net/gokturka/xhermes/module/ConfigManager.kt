package net.gokturka.xhermes.module

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import io.github.libxposed.api.XposedInterface
import net.gokturka.xhermes.util.AtomicFileUtil
import net.gokturka.xhermes.util.LibraryStorageUtil
import net.gokturka.xhermes.util.RemoteIpcNames
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class DynamicLibRuntimeEntry(
    val id: String,
    val name: String,
    val fileName: String,
    val abi: String,
    val loadStage: String,
    val sourcePath: String,
    val hermesExportHint: String,
    @Volatile var stagedPath: String? = null,
    @Volatile var loaded: Boolean = false,
    @Volatile var error: String? = null,
)

object ConfigManager {
    @Volatile var preScript = ""
    @Volatile var postScript = ""
    @Volatile var preScriptEnabled = false
    @Volatile var postScriptEnabled = false
    @Volatile var blockOriginalBundle = false
    @Volatile var injectWebView = false
    @Volatile var enableWebViewDebugging = false
    @Volatile var webViewUrl = ""
    @Volatile var hollowProcess = false
    @Volatile var preScriptPath: String? = null
    @Volatile var postScriptPath: String? = null
    @Volatile var preludeScriptPath: String? = null

    @Volatile var dynamicLibrariesEnabled = false
    @Volatile var bundleOptionsJson: JSONObject = JSONObject()
    @Volatile var fridaGadgetMeta: JSONObject? = null
    val dynamicLibraries = CopyOnWriteArrayList<DynamicLibRuntimeEntry>()
    private val loadedLibraryIds = ConcurrentHashMap.newKeySet<String>()

    fun getProcessAbi(context: Context? = null): String {
        // 1. Prefer target app's actual primaryCpuAbi (handles Houdini / libndk_translation emulators)
        if (context != null) {
            try {
                val appInfo = context.applicationInfo
                val primaryField = appInfo.javaClass.getDeclaredField("primaryCpuAbi")
                primaryField.isAccessible = true
                val primary = (primaryField.get(appInfo) as? String)?.trim()
                if (!primary.isNullOrEmpty()) return primary
            } catch (_: Throwable) {}

            try {
                val nativeDir = context.applicationInfo.nativeLibraryDir
                if (!nativeDir.isNullOrEmpty()) {
                    val last = File(nativeDir).name.lowercase(Locale.ROOT)
                    when (last) {
                        "arm64" -> return "arm64-v8a"
                        "arm" -> return "armeabi-v7a"
                        "x86_64" -> return "x86_64"
                        "x86" -> return "x86"
                    }
                }
            } catch (_: Throwable) {}
        }

        // 2. Fallback to Process.is64Bit() + Build.SUPPORTED_ABIS
        val is64 = try {
            Process.is64Bit()
        } catch (_: Throwable) {
            true
        }
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        if (is64) {
            abis.firstOrNull { it.contains("64") }?.let { return it }
        } else {
            abis.firstOrNull { !it.contains("64") }?.let { return it }
        }
        return abis.firstOrNull() ?: if (is64) "arm64-v8a" else "armeabi-v7a"
    }

    private fun buildProviderLibUri(safeRelPath: String): Uri {
        val builder = Uri.Builder()
            .scheme("content")
            .authority("net.gokturka.xhermes.provider")
            .appendPath("libs")
        for (seg in safeRelPath.split("/")) {
            if (seg.isNotEmpty()) builder.appendPath(seg)
        }
        return builder.build()
    }

    private fun sha256File(file: File): String? = LibraryStorageUtil.sha256File(file)

    /**
     * Stages a binary file atomically using temp + rename (never truncates an existing mmap'd .so inode
     * in multi-process target apps, preventing SIGBUS). Skips replacement if SHA-256 matches.
     */
    private fun stageBinaryAtomically(destFile: File, expectedSha256: String?, openSource: () -> InputStream?): Boolean {
        val parent = destFile.parentFile ?: return false
        if (!parent.exists()) parent.mkdirs()

        // Fast skip if already staged with identical content
        if (!expectedSha256.isNullOrEmpty() && destFile.exists() && destFile.length() > 0L) {
            val existingHash = sha256File(destFile)
            if (existingHash != null && existingHash.equals(expectedSha256, ignoreCase = true)) {
                destFile.setReadable(true, true)
                destFile.setExecutable(true, true)
                destFile.setWritable(false, false)
                return true
            }
        }

        val input = openSource() ?: return false
        val tmpFile = File.createTempFile("xh_so_", ".tmp", parent)
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            input.use { src ->
                tmpFile.outputStream().use { out ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            val newHash = md.digest().joinToString("") { "%02x".format(it) }
            if (destFile.exists() && destFile.length() > 0L) {
                val existingHash = sha256File(destFile)
                if (existingHash != null && existingHash.equals(newHash, ignoreCase = true)) {
                    tmpFile.delete()
                    destFile.setReadable(true, true)
                    destFile.setExecutable(true, true)
                    destFile.setWritable(false, false)
                    return true
                }
            }
            tmpFile.setReadable(true, true)
            tmpFile.setExecutable(true, true)
            tmpFile.setWritable(false, false)
            if (!tmpFile.renameTo(destFile)) {
                // Unlink existing inode before rename so any other process holding mmap stays valid (no SIGBUS)
                destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.delete()
                    return false
                }
            }
            true
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    private fun writeTextAtomically(destFile: File, content: String) {
        AtomicFileUtil.writeText(destFile, content, prefix = "xh_txt_", ownerReadableOnly = true)
    }

    fun loadConfig(context: Context, packageName: String, xposed: XposedInterface?): Boolean {
        try {
            var configsJson: String? = null
            var matchedConfig: JSONObject? = null

            XLog.i("Querying ContentProvider IPC...")
            // Always use the target app's own application ContentResolver (avoids foreign ContextImpl leak & Android 12+ AttributionSource errors)
            val resolver = context.applicationContext?.contentResolver ?: context.contentResolver
            try {
                val uri = Uri.parse("content://net.gokturka.xhermes.provider/settings")
                val cursor = resolver.query(uri, null, null, null, null)
                if (cursor != null) {
                    cursor.use {
                        if (it.moveToFirst()) {
                            val idx = it.getColumnIndex("configs_json")
                            if (idx != -1) {
                                configsJson = it.getString(idx)
                                XLog.i("Retrieved configs via SettingsProvider.")
                            }
                        }
                    }
                } else {
                    XLog.w("SettingsProvider query returned null cursor.")
                }
            } catch (e: Throwable) {
                XLog.e("SettingsProvider query failed: " + e.message, e)
            }

            if (configsJson != null) {
                val jsonArray = JSONArray(configsJson)
                for (i in 0 until jsonArray.length()) {
                    val config = jsonArray.optJSONObject(i) ?: continue
                    val target = config.optString("targetPackage", "").trim()
                    val enabled = config.optBoolean("enabled", false)
                    if (target.equals(packageName, ignoreCase = true) && enabled) {
                        matchedConfig = config
                        break
                    }
                }
            } else if (xposed != null) {
                // Fallback: LibXposed API 102 RemotePreferences (works even when Android 11+ AppsFilter / HMA hides ContentProvider)
                try {
                    val remotePrefs = xposed.getRemotePreferences(RemoteIpcNames.REMOTE_PREFS_GROUP)
                    val pkgKey = RemoteIpcNames.configKeyForPackage(packageName)
                    val singleJson = remotePrefs.getString(pkgKey, null)
                    if (!singleJson.isNullOrBlank()) {
                        val candidate = JSONObject(singleJson)
                        if (candidate.optBoolean("enabled", false)) {
                            matchedConfig = candidate
                            XLog.i("Retrieved config via LibXposed RemotePreferences.")
                        } else {
                            XLog.i("RemotePreferences config for $packageName is disabled.")
                            return false
                        }
                    } else {
                        XLog.i("No RemotePreferences entry found for $packageName.")
                    }
                } catch (e: Throwable) {
                    XLog.w("LibXposed RemotePreferences fallback unavailable: ${e.message}")
                }
            }

            if (matchedConfig == null) {
                if (configsJson == null) {
                    XLog.i("Unable to retrieve any configuration json via ContentProvider or LibXposed RemotePreferences.")
                } else {
                    XLog.i("No active config found for $packageName")
                }
                return false
            }

            preScript = matchedConfig.optString("preScript", "")
            postScript = matchedConfig.optString("postScript", "")
            preScriptEnabled = matchedConfig.optBoolean("preScriptEnabled", true)
            postScriptEnabled = matchedConfig.optBoolean("postScriptEnabled", true)
            blockOriginalBundle = matchedConfig.optBoolean("blockOriginalBundle", false)
            injectWebView = matchedConfig.optBoolean("injectWebView", false)
            enableWebViewDebugging = matchedConfig.optBoolean("enableWebViewDebugging", false)
            webViewUrl = matchedConfig.optString("webViewUrl", "")
            hollowProcess = matchedConfig.optBoolean("hollowProcess", false)
            dynamicLibrariesEnabled = matchedConfig.optBoolean("dynamicLibrariesEnabled", false)
            bundleOptionsJson = matchedConfig.optJSONObject("bundleOptions") ?: JSONObject()

            // Always configure loopback server & built-in FFI/introspection bridge for active targets
            NativeFfiBridge.configureRepl(resolver, packageName, xposed)
            stageAndInitFfiBridge(context, resolver, xposed)

            // Parse & stage user dynamic libraries (.so) + Frida Gadget Ready Mode
            dynamicLibraries.clear()
            loadedLibraryIds.clear()
            fridaGadgetMeta = null

            val fgJson = matchedConfig.optJSONObject("fridaGadget")
            val fridaActive = dynamicLibrariesEnabled && fgJson != null && fgJson.optBoolean("enabled", false)
            if (!fridaActive) {
                try {
                    val libsDir = File(context.filesDir, "xhermes_libs")
                    File(libsDir, "libfrida-gadget.config.so").takeIf { it.exists() }?.delete()
                    File(libsDir, "frida-gadget-script.js").takeIf { it.exists() }?.delete()
                } catch (_: Throwable) {}
            }

            if (dynamicLibrariesEnabled) {
                if (fridaActive && fgJson != null) {
                    stageFridaGadget(context, resolver, xposed, fgJson)
                }
                val libsJson = matchedConfig.optJSONArray("dynamicLibraries")
                if (libsJson != null) {
                    stageDynamicLibraries(context, resolver, xposed, libsJson)
                }
            }

            // Write scripts atomically into the target application's private internal storage
            val filesDir = context.filesDir
            if (filesDir != null) {
                val beforeFile = File(filesDir, "before-hermes-hook.js")
                val afterFile = File(filesDir, "hermes-hook.js")

                if (preScriptEnabled && preScript.isNotEmpty()) {
                    writeTextAtomically(beforeFile, preScript)
                    preScriptPath = beforeFile.absolutePath
                    XLog.i("Pre-script written to target app storage: $preScriptPath")
                } else {
                    preScriptPath = null
                    if (beforeFile.exists()) beforeFile.delete()
                }

                if (postScriptEnabled && postScript.isNotEmpty()) {
                    writeTextAtomically(afterFile, postScript)
                    postScriptPath = afterFile.absolutePath
                    XLog.i("Post-script written to target app storage: $postScriptPath")
                } else {
                    postScriptPath = null
                    if (afterFile.exists()) afterFile.delete()
                }
                return true
            }
            return false
        } catch (t: Throwable) {
            XLog.e("Failed to load config", t)
            return false
        }
    }

    private fun stageAndInitFfiBridge(
        context: Context,
        resolver: ContentResolver,
        xposed: XposedInterface?,
    ) {
        try {
            val processAbi = getProcessAbi(context)
            val targetLibsDir = File(context.filesDir, "xhermes_libs")
            if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

            val destFile = File(targetLibsDir, "libxhermes_ffi.so")
            val ffiUri = Uri.Builder()
                .scheme("content")
                .authority("net.gokturka.xhermes.provider")
                .appendPath("ffi")
                .appendPath(processAbi)
                .build()
            var staged = try {
                stageBinaryAtomically(destFile, null) { resolver.openInputStream(ffiUri) }
            } catch (_: Throwable) {
                false
            }
            if (!staged && xposed != null) {
                val remoteName = RemoteIpcNames.remoteFfiFileName(processAbi)
                staged = try {
                    stageBinaryAtomically(destFile, null) {
                        ParcelFileDescriptor.AutoCloseInputStream(xposed.openRemoteFile(remoteName))
                    }
                } catch (e: Throwable) {
                    XLog.w("LibXposed RemoteFile stream failed for $remoteName: ${e.message}")
                    false
                }
                if (staged) {
                    XLog.i("Staged libxhermes_ffi.so ($processAbi) via LibXposed RemoteFile.")
                }
            }

            if (staged && destFile.exists()) {
                NativeFfiBridge.init(destFile.absolutePath)
            } else {
                XLog.w("Could not stream libxhermes_ffi.so for ABI $processAbi")
            }
        } catch (t: Throwable) {
            XLog.e("Failed to stage/init NativeFfiBridge", t)
        }
    }

    private fun stageFridaGadget(
        context: Context,
        resolver: ContentResolver,
        xposed: XposedInterface?,
        fgObj: JSONObject,
    ) {
        val processAbi = getProcessAbi(context)
        val abi = fgObj.optString("abi", "any").trim().lowercase(Locale.ROOT)
        if (abi != "any" && abi.isNotEmpty() && !abi.equals(processAbi, ignoreCase = true)) {
            XLog.w("Skipping Frida Gadget (ABI mismatch: lib=$abi, process=$processAbi)")
            return
        }

        val targetLibsDir = File(context.filesDir, "xhermes_libs")
        if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

        val rawRelPath = fgObj.optString("fileName", "libfrida-gadget.so").replace('\\', '/').trimStart('/')
        val sourcePath = fgObj.optString("sourcePath", "").trim()
        val expectedSha = fgObj.optString("sha256", "").trim().ifEmpty { null }
        val mode = fgObj.optString("mode", "listen").trim().lowercase(Locale.ROOT)
        val address = fgObj.optString("address", "").trim()
            .ifEmpty { fgObj.optString("host", "").trim() }
            .ifEmpty { "127.0.0.1" }
        val port = fgObj.optInt("port", 27042).let { if (it in 1..65535) it else 27042 }
        val scriptCode = fgObj.optString("scriptCode", "")
        val loadStage = fgObj.optString("loadStage", "early").trim().lowercase(Locale.ROOT)

        val gadgetFile = File(targetLibsDir, "libfrida-gadget.so")
        val configFile = File(targetLibsDir, "libfrida-gadget.config.so")
        val scriptFile = File(targetLibsDir, "frida-gadget-script.js")

        val entry = DynamicLibRuntimeEntry(
            id = "__frida_gadget__",
            name = "Frida Gadget ($mode)",
            fileName = "libfrida-gadget.so",
            abi = abi,
            loadStage = loadStage,
            sourcePath = sourcePath,
            hermesExportHint = "",
        )

        try {
            var copied = false
            val segs = rawRelPath.split("/")
            if (rawRelPath.isNotEmpty() && segs.none { it.isEmpty() || it == "." || it == ".." }) {
                try {
                    val libUri = buildProviderLibUri(rawRelPath)
                    copied = stageBinaryAtomically(gadgetFile, expectedSha) { resolver.openInputStream(libUri) }
                } catch (e: Throwable) {
                    XLog.w("Provider stream failed for Frida Gadget '$rawRelPath': ${e.message}")
                }
                if (!copied && xposed != null) {
                    val remoteName = RemoteIpcNames.remoteLibFileName(rawRelPath)
                    try {
                        copied = stageBinaryAtomically(gadgetFile, expectedSha) {
                            ParcelFileDescriptor.AutoCloseInputStream(xposed.openRemoteFile(remoteName))
                        }
                        if (copied) XLog.i("Staged Frida Gadget via LibXposed RemoteFile ($remoteName).")
                    } catch (e: Throwable) {
                        XLog.w("LibXposed RemoteFile stream failed for Frida Gadget '$remoteName': ${e.message}")
                    }
                }
            }
            if (!copied && sourcePath.isNotEmpty()) {
                val srcFile = File(sourcePath)
                if (srcFile.exists() && srcFile.isFile) {
                    copied = stageBinaryAtomically(gadgetFile, expectedSha) { FileInputStream(srcFile) }
                }
            }

            if (copied && gadgetFile.exists()) {
                val interaction = JSONObject()
                when (mode) {
                    "script" -> {
                        writeTextAtomically(scriptFile, scriptCode.ifBlank { "console.log('[XHermes] Frida Gadget script active');" })
                        interaction.put("type", "script")
                        interaction.put("path", scriptFile.absolutePath)
                    }
                    "wait" -> {
                        interaction.put("type", "listen")
                        interaction.put("address", address)
                        interaction.put("port", port)
                        interaction.put("on_port_conflict", "fail")
                        interaction.put("on_load", "wait")
                    }
                    else -> {
                        interaction.put("type", "listen")
                        interaction.put("address", address)
                        interaction.put("port", port)
                        interaction.put("on_port_conflict", "fail")
                        interaction.put("on_load", "resume")
                    }
                }
                val gadgetConfigJson = JSONObject().put("interaction", interaction)
                writeTextAtomically(configFile, gadgetConfigJson.toString(2))

                entry.stagedPath = gadgetFile.absolutePath
                fridaGadgetMeta = JSONObject().apply {
                    put("enabled", true)
                    put("mode", mode)
                    put("address", address)
                    put("port", port)
                    put("loadStage", loadStage)
                    put("configPath", configFile.absolutePath)
                }
                XLog.i("Staged Frida Gadget ($mode) -> ${gadgetFile.absolutePath} with config ${configFile.absolutePath}")
            } else {
                entry.error = "Frida Gadget binary could not be staged"
                XLog.w("Failed to stage Frida Gadget binary")
            }
        } catch (t: Throwable) {
            entry.error = t.message ?: "Frida Gadget stage error"
            XLog.e("Error staging Frida Gadget", t)
        }

        dynamicLibraries.add(entry)
    }

    private fun stageDynamicLibraries(
        context: Context,
        resolver: ContentResolver,
        xposed: XposedInterface?,
        libsJson: JSONArray,
    ) {
        val processAbi = getProcessAbi(context)
        val targetLibsDir = File(context.filesDir, "xhermes_libs").canonicalFile
        if (!targetLibsDir.exists()) targetLibsDir.mkdirs()

        for (i in 0 until libsJson.length()) {
            val obj = libsJson.optJSONObject(i) ?: continue
            if (!obj.optBoolean("enabled", true)) continue

            val id = obj.optString("id", "lib-$i")
            val name = obj.optString("name", "unnamed.so")
            val rawRelPath = obj.optString("fileName", name).replace('\\', '/').trimStart('/')
            val rawSegs = rawRelPath.split("/")
            val fallbackBase = File(name).name.let { if (it.isEmpty() || it == "." || it == "..") "lib_$i.so" else it }
            val safeRelPath = if (rawRelPath.isEmpty() || rawSegs.any { it.isEmpty() || it == "." || it == ".." }) {
                fallbackBase
            } else {
                rawRelPath
            }
            val abi = obj.optString("abi", "any").trim().lowercase(Locale.ROOT)
            val loadStage = obj.optString("loadStage", "before_bundle").trim().lowercase(Locale.ROOT)
            val sourcePath = obj.optString("sourcePath", "").trim()
            val expectedSha = obj.optString("sha256", "").trim().ifEmpty { null }
            val hermesExportHint = obj.optString("hermesExportHint", "").trim()

            if (abi != "any" && abi.isNotEmpty() && !abi.equals(processAbi, ignoreCase = true)) {
                XLog.i("Skipping dynamic library '$name' (ABI mismatch: lib=$abi, process=$processAbi)")
                continue
            }

            val entry = DynamicLibRuntimeEntry(
                id = id,
                name = name,
                fileName = safeRelPath,
                abi = abi,
                loadStage = loadStage,
                sourcePath = sourcePath,
                hermesExportHint = hermesExportHint,
            )

            try {
                val destFile = File(targetLibsDir, safeRelPath).canonicalFile
                if (!destFile.path.startsWith(targetLibsDir.path + File.separator)) {
                    entry.error = "Library path escapes target sandbox"
                    dynamicLibraries.add(entry)
                    continue
                }
                destFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                var copied = false

                // 1. Stream binary from XHermes SettingsProvider over Binder IPC (atomic, SHA-256 cached)
                if (safeRelPath.isNotEmpty()) {
                    try {
                        val libUri = buildProviderLibUri(safeRelPath)
                        copied = stageBinaryAtomically(destFile, expectedSha) { resolver.openInputStream(libUri) }
                    } catch (e: Throwable) {
                        XLog.w("Provider stream failed for '$safeRelPath': ${e.message}")
                    }
                    // 1b. Fallback to LibXposed API 102 RemoteFile when ContentProvider is filtered by AppsFilter/HMA
                    if (!copied && xposed != null) {
                        val remoteName = RemoteIpcNames.remoteLibFileName(safeRelPath)
                        try {
                            copied = stageBinaryAtomically(destFile, expectedSha) {
                                ParcelFileDescriptor.AutoCloseInputStream(xposed.openRemoteFile(remoteName))
                            }
                            if (copied) XLog.i("Staged dynamic library '$safeRelPath' via LibXposed RemoteFile.")
                        } catch (e: Throwable) {
                            XLog.w("LibXposed RemoteFile stream failed for '$remoteName': ${e.message}")
                        }
                    }
                }

                // 2. Fallback to direct sourcePath if provided
                if (!copied && sourcePath.isNotEmpty()) {
                    val srcFile = File(sourcePath)
                    if (srcFile.exists() && srcFile.isFile) {
                        copied = stageBinaryAtomically(destFile, expectedSha) { FileInputStream(srcFile) }
                    }
                }

                if (copied && destFile.exists()) {
                    entry.stagedPath = destFile.absolutePath
                    XLog.i("Staged dynamic library '$name' -> ${destFile.absolutePath}")
                } else {
                    entry.error = "Library binary could not be staged"
                    XLog.w("Failed to stage dynamic library '$name'")
                }
            } catch (t: Throwable) {
                entry.error = t.message ?: "Stage error"
                XLog.e("Error staging dynamic library '$name'", t)
            }

            dynamicLibraries.add(entry)
        }
    }

    @Synchronized
    fun loadLibrariesForStage(stage: String) {
        if (!dynamicLibrariesEnabled || dynamicLibraries.isEmpty()) return

        for (lib in dynamicLibraries) {
            if (lib.loadStage != stage) continue
            if (loadedLibraryIds.contains(lib.id)) continue

            val path = lib.stagedPath
            if (path.isNullOrEmpty()) {
                if (lib.error == null) lib.error = "No staged path"
                continue
            }

            try {
                XLog.i("Loading dynamic library '${lib.name}' at stage '$stage' from $path")
                System.load(path)
                lib.loaded = true
                lib.error = null
                loadedLibraryIds.add(lib.id)
                XLog.i("Successfully loaded dynamic library '${lib.name}' (JNI_OnLoad invoked if present).")
            } catch (t: Throwable) {
                lib.loaded = false
                lib.error = t.message ?: t.javaClass.simpleName
                XLog.e("Failed to load dynamic library '${lib.name}' at stage '$stage'", t)
            }
        }
    }

    fun writeHermesPreludeFile(context: Context): String? {
        val path = HermesPreludeBuilder.writePreludeFile(
            context = context,
            dynamicLibraries = dynamicLibraries.toList(),
            bundleOptionsJson = bundleOptionsJson,
            fridaGadgetMeta = fridaGadgetMeta,
            abi = getProcessAbi(context),
        )
        if (path != null) {
            preludeScriptPath = path
        }
        return path
    }

    fun writePostBootstrapFile(context: Context): String? {
        return HermesPreludeBuilder.writePostBootstrapFile(
            context = context,
            dynamicLibraries = dynamicLibraries.toList(),
        )
    }
}
