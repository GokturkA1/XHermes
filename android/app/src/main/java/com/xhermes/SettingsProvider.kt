package com.xhermes

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

class SettingsProvider : ContentProvider() {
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

        // Default: return configs
        val prefs = context.getSharedPreferences("com.xhermes_preferences", Context.MODE_PRIVATE)
        val configsJson = prefs.getString("configs_json", "[]") ?: "[]"
        val cursor = MatrixCursor(arrayOf("configs_json"))
        cursor.addRow(arrayOf(configsJson))
        return cursor
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.dir/vnd.com.xhermes.provider.settings"

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val context = context ?: return null
        val path = uri.path ?: ""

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

            // 2. Extract exact ABI lib/<abi>/libxhermes_ffi.so from XHermes APK into cacheDir
            val cached = File(context.cacheDir, "xhermes_ffi_$safeAbi.so")
            val apkPath = context.applicationInfo.sourceDir
                ?: throw FileNotFoundException("APK sourceDir unavailable")
            java.util.zip.ZipFile(File(apkPath)).use { zip ->
                val entry = zip.getEntry("lib/$safeAbi/libxhermes_ffi.so")
                    ?: throw FileNotFoundException("libxhermes_ffi.so not found for ABI $safeAbi")
                zip.getInputStream(entry).use { input ->
                    cached.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            return ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        if (!path.startsWith("/libs/")) {
            throw FileNotFoundException("Unsupported path: $path")
        }
        val rawName = path.removePrefix("/libs/")
        val safeName = File(rawName).name
        if (safeName.isEmpty() || safeName != rawName || safeName.contains("..")) {
            throw FileNotFoundException("Invalid library file name")
        }
        val libFile = File(File(context.filesDir, "xhermes_libs"), safeName)
        if (!libFile.exists() || !libFile.isFile) {
            throw FileNotFoundException("Library not found: $safeName")
        }
        return ParcelFileDescriptor.open(libFile, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
