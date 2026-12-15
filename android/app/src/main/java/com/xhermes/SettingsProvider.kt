package com.xhermes

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import com.xhermes.bridge.HeadlessRpcHandler
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SettingsProvider : ContentProvider() {
    companion object {
        private val FFI_EXTRACT_LOCK = Any()
    }

    data class ReplCommand(val id: String, val code: String, val createdAt: Long)
    data class ReplResult(val ok: Boolean, val value: String, val error: String?)

    object ReplBroker {
        private val pendingByPkg = ConcurrentHashMap<String, ArrayDeque<ReplCommand>>()
        private val latches = ConcurrentHashMap<String, CountDownLatch>()
        private val results = ConcurrentHashMap<String, ReplResult>()

        fun enqueueAndWait(packageName: String, code: String, timeoutMs: Long): ReplResult {
            val pkg = packageName.trim().lowercase()
            val id = UUID.randomUUID().toString()
            val latch = CountDownLatch(1)
            latches[id] = latch

            val queue = pendingByPkg.getOrPut(pkg) { ArrayDeque() }
            synchronized(queue) {
                if (queue.size >= 32) queue.pollFirst()
                queue.addLast(ReplCommand(id, code, System.currentTimeMillis()))
            }

            return try {
                val completed = latch.await(timeoutMs.coerceIn(1000L, 60000L), TimeUnit.MILLISECONDS)
                val res = results.remove(id)
                latches.remove(id)
                if (!completed || res == null) {
                    ReplResult(
                        ok = false,
                        value = "",
                        error = "REPL zaman aşımı ($packageName). Hedef uygulamanın açık ve XHermes tarafından kancalanmış olduğundan emin olun.",
                    )
                } else {
                    res
                }
            } catch (e: InterruptedException) {
                latches.remove(id)
                results.remove(id)
                ReplResult(ok = false, value = "", error = "REPL kesildi: ${e.message}")
            }
        }

        fun pollForPackage(packageName: String): List<ReplCommand> {
            val pkg = packageName.trim().lowercase()
            val queue = pendingByPkg[pkg] ?: return emptyList()
            val out = mutableListOf<ReplCommand>()
            val now = System.currentTimeMillis()
            synchronized(queue) {
                while (queue.isNotEmpty()) {
                    val cmd = queue.pollFirst() ?: break
                    if (now - cmd.createdAt < 65000L) {
                        out.add(cmd)
                    }
                }
            }
            return out
        }

        fun complete(id: String, ok: Boolean, value: String, error: String?) {
            val latch = latches[id] ?: return
            results[id] = ReplResult(ok = ok, value = value, error = error)
            latch.countDown()
        }
    }
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val context = context ?: return null
        val path = uri.path ?: ""

        // Live Hermes REPL: target process polls pending eval commands
        if (path.startsWith("/repl/poll")) {
            val pkg = uri.getQueryParameter("pkg") ?: ""
            val cmds = if (pkg.isNotBlank()) ReplBroker.pollForPackage(pkg) else emptyList()
            val cursor = MatrixCursor(arrayOf("id", "code"))
            for (cmd in cmds) {
                cursor.addRow(arrayOf(cmd.id, cmd.code))
            }
            return cursor
        }

        // Hooked packages status query
        if (path.contains("hooked_status")) {
            val prefs = context.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val packages = prefs.getStringSet("hooked_packages", emptySet()) ?: emptySet()
            val cursor = MatrixCursor(arrayOf("package_name", "last_seen"))
            for (pkg in packages) {
                val ts = prefs.getLong("ts_$pkg", 0L)
                cursor.addRow(arrayOf(pkg, ts.toString()))
            }
            return cursor
        }

        // Default: return configs (strip remote auth secrets when queried by untrusted target apps)
        val prefs = context.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
        val rawConfigsJson = prefs.getString("configs_json", "[]") ?: "[]"
        val callingUid = Binder.getCallingUid()
        val isPrivilegedCaller =
            callingUid == Process.myUid() || callingUid == 0 || callingUid == 2000
        val configsJson = if (isPrivilegedCaller) rawConfigsJson else sanitizeConfigsForTargetApp(rawConfigsJson)
        val cursor = MatrixCursor(arrayOf("configs_json"))
        cursor.addRow(arrayOf(configsJson))
        return cursor
    }

    private fun sanitizeConfigsForTargetApp(rawJson: String): String {
        return try {
            val arr = org.json.JSONArray(rawJson)
            val filtered = org.json.JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("targetPackage") == "__xhermes_metadata__" ||
                    obj.optString("id") == "__metadata__"
                ) {
                    continue
                }
                filtered.put(obj)
            }
            filtered.toString()
        } catch (_: Throwable) {
            rawJson
        }
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/vnd.com.xhermes.provider.settings"

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val context = context ?: return null
        val path = uri.path ?: ""

        // Live Hermes REPL: target process submits eval result
        if (path.startsWith("/repl/result") && values != null) {
            val id = values.getAsString("id") ?: return null
            val ok = values.getAsBoolean("ok") ?: false
            val value = values.getAsString("value") ?: ""
            val error = values.getAsString("error")
            ReplBroker.complete(id, ok, value, error)
            return Uri.parse("content://com.xhermes.provider/repl/result/$id")
        }

        // Register a hooked package
        if (path.contains("register_hook") && values != null) {
            val pkg = values.getAsString("package_name") ?: return null
            val prefs = context.getSharedPreferences("com.xhermes_hooked", Context.MODE_PRIVATE)
            val existing = prefs.getStringSet("hooked_packages", mutableSetOf()) ?: mutableSetOf()
            val updated = existing.toMutableSet()
            updated.add(pkg)
            prefs.edit()
                .putStringSet("hooked_packages", updated)
                .putLong("ts_$pkg", System.currentTimeMillis())
                .putBoolean("module_active", true)
                .commit()
            return Uri.parse("content://com.xhermes.provider/hooked_status/$pkg")
        }

        return null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = context ?: throw FileNotFoundException("Context unavailable")
        val path = uri.path ?: throw FileNotFoundException("Missing URI path")

        // Serve built-in libxhermes_ffi.so for the target process ABI
        if (path.startsWith("/ffi/")) {
            val rawAbi = path.removePrefix("/ffi/")
            val safeAbi = File(rawAbi).name
            if (safeAbi.isEmpty() || safeAbi != rawAbi || safeAbi.contains("..")) {
                throw FileNotFoundException("Invalid ABI: $rawAbi")
            }

            // 1. Check extracted nativeLibraryDir if ABI matches primary
            val nativeDir = context.applicationInfo.nativeLibraryDir
            if (nativeDir != null) {
                val direct = File(nativeDir, "libxhermes_ffi.so")
                if (direct.exists() && direct.isFile) {
                    val primaryAbi = android.os.Build.SUPPORTED_ABIS?.firstOrNull() ?: ""
                    if (primaryAbi.equals(safeAbi, ignoreCase = true)) {
                        return ParcelFileDescriptor.open(direct, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                }
            }

            // 2. Atomically extract exact ABI lib/<abi>/libxhermes_ffi.so from XHermes APK into cacheDir
            val cached = File(context.cacheDir, "xhermes_ffi_$safeAbi.so")
            val apkPath = context.applicationInfo.sourceDir
                ?: throw FileNotFoundException("APK sourceDir unavailable")
            val apkFile = File(apkPath)
            synchronized(FFI_EXTRACT_LOCK) {
                if (!cached.exists() || cached.lastModified() < apkFile.lastModified()) {
                    val tmpFile = File.createTempFile("xhermes_ffi_${safeAbi}_", ".tmp", context.cacheDir)
                    try {
                        java.util.zip.ZipFile(apkFile).use { zip ->
                            val entry = zip.getEntry("lib/$safeAbi/libxhermes_ffi.so")
                                ?: throw FileNotFoundException("libxhermes_ffi.so not found for ABI $safeAbi")
                            zip.getInputStream(entry).use { input ->
                                tmpFile.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                        }
                        if (!tmpFile.renameTo(cached)) {
                            tmpFile.copyTo(cached, overwrite = true)
                            tmpFile.delete()
                        }
                    } catch (t: Throwable) {
                        tmpFile.delete()
                        throw t
                    }
                }
            }
            return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        if (!path.startsWith("/libs/")) {
            throw FileNotFoundException("Unsupported path: $path")
        }
        val relPath = path.removePrefix("/libs/").replace('\\', '/').trimStart('/')
        if (relPath.isEmpty() || relPath.contains("..")) {
            throw FileNotFoundException("Invalid library file path: $relPath")
        }
        val libsRoot = File(context.filesDir, "xhermes_libs").canonicalFile
        val libFile = File(libsRoot, relPath).canonicalFile
        if (!libFile.path.startsWith(libsRoot.path + File.separator)) {
            throw FileNotFoundException("Library path escapes sandbox: $relPath")
        }
        if (!libFile.exists() || !libFile.isFile) {
            throw FileNotFoundException("Library not found: $relPath")
        }
        return ParcelFileDescriptor.open(libFile, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "xhermes_rpc") return super.call(method, arg, extras)
        val callingUid = Binder.getCallingUid()
        if (callingUid != Process.myUid() && callingUid != 0 && callingUid != 2000) {
            throw SecurityException("Unauthorized headless RPC caller UID=$callingUid")
        }
        val ctx = context ?: return Bundle().apply {
            putInt("error_code", -32603)
            putString("error_message", "SettingsProvider context unavailable")
        }
        val rpcMethod = (arg ?: "").trim()
        val reply = Bundle()
        try {
            val paramsStr = readParamsFromExtras(extras)
            val paramsObj = if (paramsStr.isBlank()) JSONObject() else JSONObject(paramsStr)
            val resultObj = HeadlessRpcHandler.handle(ctx, rpcMethod, paramsObj)
            val resultStr = resultObj.toString()
            if (resultStr.length > 120_000) {
                val tmp = File.createTempFile("xh_hres_", ".json", ctx.cacheDir)
                tmp.writeText(resultStr, Charsets.UTF_8)
                val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                // Unlink immediately on Linux/Android: open FD stays readable, zero temp file leaks
                tmp.delete()
                reply.putParcelable("result_fd", pfd)
            } else {
                reply.putString("result_json", resultStr)
            }
        } catch (e: UnsupportedOperationException) {
            reply.putInt("error_code", -32601)
            reply.putString("error_message", e.message ?: "Method not found: $rpcMethod")
        } catch (e: IllegalArgumentException) {
            reply.putInt("error_code", -32602)
            reply.putString("error_message", e.message ?: "Invalid params")
        } catch (e: SecurityException) {
            reply.putInt("error_code", -32003)
            reply.putString("error_message", e.message ?: "Permission denied")
        } catch (t: Throwable) {
            reply.putInt("error_code", -32603)
            reply.putString("error_message", t.message ?: "Headless RPC error")
        }
        return reply
    }

    @Suppress("DEPRECATION")
    private fun readParamsFromExtras(extras: Bundle?): String {
        if (extras == null) return "{}"
        val pfd = extras.getParcelable<ParcelFileDescriptor>("params_fd")
        if (pfd != null) {
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                input.bufferedReader(Charsets.UTF_8).readText()
            }
        }
        return extras.getString("params_json") ?: "{}"
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
