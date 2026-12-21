package net.gokturka.xhermes

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import net.gokturka.xhermes.bridge.HeadlessRpcHandler
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class SettingsProvider : ContentProvider() {
    companion object {
        private val FFI_EXTRACT_LOCK = Any()
        val CONFIGS_LOCK = Any()
        val HOOKED_LOCK = Any()
        // Cap concurrent blocking REPL Binder calls so /repl/poll & /repl/result always have free Binder threads
        private val REPL_INFLIGHT_LIMIT = Semaphore(4, true)

        fun isPrivilegedUid(uid: Int): Boolean {
            if (uid == Process.myUid()) return true
            val appId = uid % 100_000
            return appId == 0 || appId == 2000
        }
    }

    data class ReplCommand(val id: String, val code: String, val createdAt: Long)
    data class ReplResult(val ok: Boolean, val value: String, val error: String?)

    private class PendingRepl(
        val pkg: String,
        val latch: CountDownLatch = CountDownLatch(1),
        @Volatile var result: ReplResult? = null,
    )

    object ReplBroker {
        private val pendingByPkg = ConcurrentHashMap<String, ArrayDeque<ReplCommand>>()
        private val inFlight = ConcurrentHashMap<String, PendingRepl>()

        fun enqueueAndWait(packageName: String, code: String, timeoutMs: Long): ReplResult {
            val acquired = try {
                REPL_INFLIGHT_LIMIT.tryAcquire(5, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return ReplResult(ok = false, value = "", error = "REPL interrupted: ${e.message}")
            }
            if (!acquired) {
                return ReplResult(
                    ok = false,
                    value = "",
                    error = "Too many concurrent REPL requests; try again shortly.",
                )
            }

            val pkg = packageName.trim().lowercase(Locale.ROOT)
            val id = UUID.randomUUID().toString()
            val pending = PendingRepl(pkg = pkg)
            inFlight[id] = pending

            val queue = pendingByPkg.getOrPut(pkg) { ArrayDeque() }
            synchronized(queue) {
                if (queue.size >= 32) {
                    val evicted = queue.pollFirst()
                    if (evicted != null) {
                        val evictedPending = inFlight.remove(evicted.id)
                        if (evictedPending != null) {
                            evictedPending.result = ReplResult(
                                ok = false,
                                value = "",
                                error = "REPL queue overflow: command evicted before target polled it.",
                            )
                            evictedPending.latch.countDown()
                        }
                    }
                }
                queue.addLast(ReplCommand(id, code, System.currentTimeMillis()))
            }

            return try {
                val completed = pending.latch.await(timeoutMs.coerceIn(1000L, 60000L), TimeUnit.MILLISECONDS)
                inFlight.remove(id, pending)
                val res = pending.result
                if (!completed || res == null) {
                    ReplResult(
                        ok = false,
                        value = "",
                        error = "REPL timeout ($packageName). Ensure the target app is open and hooked by XHermes.",
                    )
                } else {
                    res
                }
            } catch (e: InterruptedException) {
                inFlight.remove(id, pending)
                Thread.currentThread().interrupt()
                ReplResult(ok = false, value = "", error = "REPL interrupted: ${e.message}")
            } finally {
                REPL_INFLIGHT_LIMIT.release()
            }
        }

        fun pollForPackage(packageName: String): List<ReplCommand> {
            val pkg = packageName.trim().lowercase(Locale.ROOT)
            val queue = pendingByPkg[pkg] ?: return emptyList()
            val out = mutableListOf<ReplCommand>()
            val now = System.currentTimeMillis()
            synchronized(queue) {
                while (queue.isNotEmpty()) {
                    val cmd = queue.pollFirst() ?: break
                    if (now - cmd.createdAt < 65000L) {
                        out.add(cmd)
                    } else {
                        inFlight.remove(cmd.id)?.latch?.countDown()
                    }
                }
            }
            return out
        }

        fun complete(
            id: String,
            ok: Boolean,
            value: String,
            error: String?,
            callerPackages: Set<String>? = null,
            isPrivileged: Boolean = true,
        ): Boolean {
            val pending = inFlight[id] ?: return false
            if (!isPrivileged) {
                val allowed = callerPackages ?: emptySet()
                if (!allowed.contains(pending.pkg)) {
                    return false
                }
            }
            if (inFlight.remove(id, pending)) {
                pending.result = ReplResult(ok = ok, value = value, error = error)
                pending.latch.countDown()
                return true
            }
            return false
        }
    }

    override fun onCreate(): Boolean = true

    private fun getCallerPackages(context: Context, callingUid: Int): Set<String> {
        val identity = Binder.clearCallingIdentity()
        return try {
            context.packageManager.getPackagesForUid(callingUid)
                ?.map { it.trim().lowercase(Locale.ROOT) }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()
        } catch (_: Throwable) {
            emptySet()
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val context = context ?: return null
        val path = uri.path ?: ""
        val callingUid = Binder.getCallingUid()
        val isPrivileged = isPrivilegedUid(callingUid)
        val callerPkgs = if (isPrivileged) emptySet() else getCallerPackages(context, callingUid)

        // Live Hermes REPL: target process polls pending eval commands for its own package only
        if (path.startsWith("/repl/poll")) {
            val pkg = (uri.getQueryParameter("pkg") ?: "").trim()
            val normPkg = pkg.lowercase(Locale.ROOT)
            val cmds = if (normPkg.isNotBlank() && (isPrivileged || callerPkgs.contains(normPkg))) {
                ReplBroker.pollForPackage(normPkg)
            } else {
                emptyList()
            }
            val cursor = MatrixCursor(arrayOf("id", "code"))
            for (cmd in cmds) {
                cursor.addRow(arrayOf(cmd.id, cmd.code))
            }
            return cursor
        }

        // Hooked packages status query (privileged callers see all; target apps only see themselves)
        if (path.contains("hooked_status")) {
            val cursor = MatrixCursor(arrayOf("package_name", "last_seen"))
            synchronized(HOOKED_LOCK) {
                val prefs = context.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
                val packages = prefs.getStringSet("hooked_packages", emptySet())?.toSet() ?: emptySet()
                for (pkg in packages) {
                    if (!isPrivileged && !callerPkgs.contains(pkg.lowercase(Locale.ROOT))) continue
                    val ts = prefs.getLong("ts_$pkg", 0L)
                    cursor.addRow(arrayOf(pkg, ts.toString()))
                }
            }
            return cursor
        }

        // Default: return configs (strip remote auth secrets & isolate to caller's own package(s))
        val rawConfigsJson = synchronized(CONFIGS_LOCK) {
            val prefs = context.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
            prefs.getString("configs_json", "[]") ?: "[]"
        }
        val configsJson = if (isPrivileged) {
            rawConfigsJson
        } else {
            sanitizeConfigsForTargetApp(rawConfigsJson, callerPkgs)
        }
        val cursor = MatrixCursor(arrayOf("configs_json"))
        cursor.addRow(arrayOf(configsJson))
        return cursor
    }

    private fun sanitizeConfigsForTargetApp(rawJson: String, callerPackages: Set<String>): String {
        if (callerPackages.isEmpty()) return "[]"
        return try {
            val arr = JSONArray(rawJson)
            val filtered = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val targetPkg = obj.optString("targetPackage", "").trim()
                if (targetPkg == "__xhermes_metadata__" || obj.optString("id") == "__metadata__") {
                    continue
                }
                if (callerPackages.contains(targetPkg.lowercase(Locale.ROOT))) {
                    filtered.put(obj)
                }
            }
            filtered.toString()
        } catch (_: Throwable) {
            // Fail closed: never leak unsanitized rawJson (which contains remote token/secrets)
            "[]"
        }
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/vnd.net.gokturka.xhermes.provider.settings"

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val context = context ?: return null
        val path = uri.path ?: ""
        val callingUid = Binder.getCallingUid()
        val isPrivileged = isPrivilegedUid(callingUid)
        val callerPkgs = if (isPrivileged) emptySet() else getCallerPackages(context, callingUid)

        // Live Hermes REPL: target process submits eval result for its own pending command
        if (path.startsWith("/repl/result") && values != null) {
            val id = values.getAsString("id") ?: return null
            val ok = values.getAsBoolean("ok") ?: false
            val value = values.getAsString("value") ?: ""
            val error = values.getAsString("error")
            val accepted = ReplBroker.complete(
                id = id,
                ok = ok,
                value = value,
                error = error,
                callerPackages = callerPkgs,
                isPrivileged = isPrivileged,
            )
            return if (accepted) Uri.parse("content://net.gokturka.xhermes.provider/repl/result/$id") else null
        }

        // Register a hooked package (caller may only register its own package)
        if (path.contains("register_hook") && values != null) {
            val pkg = values.getAsString("package_name")?.trim() ?: return null
            if (pkg.isEmpty()) return null
            if (!isPrivileged && !callerPkgs.contains(pkg.lowercase(Locale.ROOT))) {
                return null
            }
            synchronized(HOOKED_LOCK) {
                val prefs = context.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
                val existing = prefs.getStringSet("hooked_packages", emptySet()) ?: emptySet()
                val updated = HashSet(existing)
                updated.add(pkg)
                prefs.edit()
                    .putStringSet("hooked_packages", updated)
                    .putLong("ts_$pkg", System.currentTimeMillis())
                    .putBoolean("module_active", true)
                    .apply()
            }
            return Uri.parse("content://net.gokturka.xhermes.provider/hooked_status/$pkg")
        }

        return null
    }

    private fun elfMatchesAbi(file: File, expectedAbi: String): Boolean {
        return try {
            val hdr = ByteArray(20)
            FileInputStream(file).use { fis ->
                if (fis.read(hdr) < 20) return false
            }
            if (hdr[0] != 0x7F.toByte() || hdr[1] != 'E'.code.toByte() ||
                hdr[2] != 'L'.code.toByte() || hdr[3] != 'F'.code.toByte()
            ) {
                return false
            }
            val elfClass = hdr[4].toInt() and 0xFF // 1 = ELF32, 2 = ELF64
            val endian = hdr[5].toInt() and 0xFF   // 1 = LE, 2 = BE
            val eMachine = if (endian == 2) {
                ((hdr[18].toInt() and 0xFF) shl 8) or (hdr[19].toInt() and 0xFF)
            } else {
                (hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)
            }
            when (expectedAbi.lowercase(Locale.ROOT)) {
                "arm64-v8a" -> elfClass == 2 && eMachine == 183   // EM_AARCH64
                "armeabi-v7a" -> elfClass == 1 && eMachine == 40  // EM_ARM
                "x86_64" -> elfClass == 2 && eMachine == 62       // EM_X86_64
                "x86" -> elfClass == 1 && eMachine == 3           // EM_386
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = context ?: throw FileNotFoundException("Context unavailable")
        val path = uri.path ?: throw FileNotFoundException("Missing URI path")

        // Serve built-in libxhermes_ffi.so for the exact requested ABI
        if (path.startsWith("/ffi/")) {
            val rawAbi = path.removePrefix("/ffi/").trim()
            val safeAbi = File(rawAbi).name
            if (safeAbi.isEmpty() || safeAbi != rawAbi || safeAbi.contains("..") || safeAbi == ".") {
                throw FileNotFoundException("Invalid ABI: $rawAbi")
            }

            // 1. Check extracted nativeLibraryDir only if its ELF header genuinely matches safeAbi
            val nativeDir = context.applicationInfo.nativeLibraryDir
            if (nativeDir != null) {
                val direct = File(nativeDir, "libxhermes_ffi.so")
                if (direct.exists() && direct.isFile && elfMatchesAbi(direct, safeAbi)) {
                    return ParcelFileDescriptor.open(direct, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            }

            // 2. Atomically extract exact ABI lib/<abi>/libxhermes_ffi.so from XHermes APK into cacheDir
            val apkPath = context.applicationInfo.sourceDir
                ?: throw FileNotFoundException("APK sourceDir unavailable")
            val apkFile = File(apkPath)
            val versionTag = try {
                val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else {
                    @Suppress("DEPRECATION")
                    pkgInfo.versionCode.toLong()
                }
            } catch (_: Throwable) {
                0L
            }
            val cacheName = "xhermes_ffi_${safeAbi}_${versionTag}_${apkFile.length()}.so"
            val cached = File(context.cacheDir, cacheName)

            synchronized(FFI_EXTRACT_LOCK) {
                if (!cached.exists() || cached.length() == 0L || cached.lastModified() < apkFile.lastModified()) {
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
                            // Unlink target first so any active reader keeps its old inode intact
                            cached.delete()
                            if (!tmpFile.renameTo(cached)) {
                                tmpFile.copyTo(cached, overwrite = true)
                                tmpFile.delete()
                            }
                        }
                        // Clean up older versioned cache files for this ABI
                        val prefix = "xhermes_ffi_${safeAbi}_"
                        context.cacheDir.listFiles()?.forEach { f ->
                            if (f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".so") && f.name != cacheName) {
                                f.delete()
                            }
                        }
                    } catch (t: Throwable) {
                        tmpFile.delete()
                        throw t
                    }
                }
                return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }

        if (!path.startsWith("/libs/")) {
            throw FileNotFoundException("Unsupported path: $path")
        }
        val relPath = path.removePrefix("/libs/").replace('\\', '/').trimStart('/')
        val segments = relPath.split("/")
        if (relPath.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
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
        if (!isPrivilegedUid(callingUid)) {
            throw SecurityException("Unauthorized headless RPC caller UID=$callingUid")
        }
        val ctx = context ?: return Bundle().apply {
            putInt("error_code", -32603)
            putString("error_message", "SettingsProvider context unavailable")
        }
        val rpcMethod = (arg ?: "").trim()
        val reply = Bundle()
        val identity = Binder.clearCallingIdentity()
        try {
            val paramsStr = readParamsFromExtras(extras)
            val paramsObj = if (paramsStr.isBlank()) JSONObject() else JSONObject(paramsStr)
            val resultObj = HeadlessRpcHandler.handle(ctx, rpcMethod, paramsObj)
            val resultStr = resultObj.toString()
            if (resultStr.length > 120_000) {
                val tmp = File.createTempFile("xh_hres_", ".json", ctx.cacheDir)
                try {
                    tmp.writeText(resultStr, Charsets.UTF_8)
                    val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                    reply.putParcelable("result_fd", pfd)
                } finally {
                    // Always unlink immediately: open FD stays readable on Linux/Android, zero temp file leaks
                    tmp.delete()
                }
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
        } finally {
            Binder.restoreCallingIdentity(identity)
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
