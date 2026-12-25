package net.gokturka.xhermes.bridge

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import net.gokturka.xhermes.BundlePackageManager
import net.gokturka.xhermes.BundleValidationException
import net.gokturka.xhermes.PortraitCaptureActivity
import net.gokturka.xhermes.util.AtomicFileUtil
import net.gokturka.xhermes.util.LibraryStorageUtil
import org.json.JSONObject
import java.io.File

/**
 * Coordinates SAF file pickers (`.so`, `.xhermes`/`.zip` bundles, JSON backup)
 * and the portrait-locked ZXing QR scanner for [net.gokturka.xhermes.XHermesModule].
 * Uses bounded stream reads so oversized files fail cleanly instead of causing OOM.
 */
class ActivityPickerCoordinator(
    private val reactContext: ReactApplicationContext,
    private val runIo: (Promise, String, () -> Unit) -> Unit,
) {
    companion object {
        private const val REQUEST_PICK_SO = 9481
        private const val REQUEST_PICK_BUNDLE = 9482
        private const val REQUEST_PICK_BACKUP = 9483
        private const val REQUEST_SCAN_QR = 9484
        private const val REQUEST_SAVE_BACKUP = 9485
    }

    private val promiseLock = Any()
    private var pendingPickPromise: Promise? = null
    private var pendingPickCustomName: String = ""
    private var pendingBundlePromise: Promise? = null
    private var pendingBackupPickPromise: Promise? = null
    private var pendingBackupSavePromise: Promise? = null
    private var pendingBackupSaveContent: String = ""
    private var pendingBackupSaveFileName: String = ""
    private var pendingBackupSaveAsZip: Boolean = false
    private var pendingQrPromise: Promise? = null

    val activityEventListener = object : BaseActivityEventListener() {
        override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
            when (requestCode) {
                REQUEST_SCAN_QR -> handleQrResult(resultCode, data)
                REQUEST_PICK_BACKUP -> handleBackupResult(resultCode, data)
                REQUEST_SAVE_BACKUP -> handleSaveBackupResult(resultCode, data)
                REQUEST_PICK_BUNDLE -> handleBundleResult(resultCode, data)
                REQUEST_PICK_SO -> handleLibraryResult(resultCode, data)
            }
        }
    }

    fun launchPickLibrary(customName: String, promise: Promise) {
        val activity = reactContext.currentActivity ?: run {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingPickPromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A file picker is already open.")
                return
            }
            pendingPickPromise = promise
            pendingPickCustomName = customName
        }
        try {
            activity.startActivityForResult(createOpenDocumentIntent(), REQUEST_PICK_SO)
        } catch (e: Exception) {
            synchronized(promiseLock) {
                pendingPickPromise = null
                pendingPickCustomName = ""
            }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    fun launchPickBundle(promise: Promise) {
        val activity = reactContext.currentActivity ?: run {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingBundlePromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A bundle picker is already open.")
                return
            }
            pendingBundlePromise = promise
        }
        try {
            activity.startActivityForResult(createOpenDocumentIntent(), REQUEST_PICK_BUNDLE)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingBundlePromise = null }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    fun launchPickBackup(promise: Promise) {
        val activity = reactContext.currentActivity ?: run {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingBackupPickPromise != null) {
                promise.reject("PICK_IN_PROGRESS", "A backup picker is already open.")
                return
            }
            pendingBackupPickPromise = promise
        }
        try {
            activity.startActivityForResult(createOpenDocumentIntent(), REQUEST_PICK_BACKUP)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingBackupPickPromise = null }
            promise.reject("PICK_LAUNCH_ERROR", e.message, e)
        }
    }

    fun launchSaveBackup(
        suggestedFileName: String,
        jsonContent: String,
        promise: Promise,
        asZip: Boolean = false,
    ) {
        val activity = reactContext.currentActivity ?: run {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        val ext = if (asZip) ".zip" else ".json"
        val defaultName = if (asZip) "xhermes-backup.zip" else "xhermes-backup.json"
        val safeName = suggestedFileName.trim().ifEmpty { defaultName }
            .let { if (it.endsWith(ext, ignoreCase = true)) it else "$it$ext" }
        synchronized(promiseLock) {
            if (pendingBackupSavePromise != null) {
                promise.reject("SAVE_IN_PROGRESS", "A backup save dialog is already open.")
                return
            }
            pendingBackupSavePromise = promise
            pendingBackupSaveContent = jsonContent
            pendingBackupSaveFileName = safeName
            pendingBackupSaveAsZip = asZip
        }
        try {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (asZip) "application/zip" else "application/json"
                putExtra(Intent.EXTRA_TITLE, safeName)
            }
            activity.startActivityForResult(intent, REQUEST_SAVE_BACKUP)
        } catch (e: Exception) {
            synchronized(promiseLock) {
                pendingBackupSavePromise = null
                pendingBackupSaveContent = ""
                pendingBackupSaveFileName = ""
                pendingBackupSaveAsZip = false
            }
            promise.reject("SAVE_LAUNCH_ERROR", e.message, e)
        }
    }

    fun launchQrScan(promise: Promise) {
        val activity = reactContext.currentActivity ?: run {
            promise.reject("NO_ACTIVITY", "Active screen unavailable.")
            return
        }
        synchronized(promiseLock) {
            if (pendingQrPromise != null) {
                promise.reject("QR_IN_PROGRESS", "QR scanner is already open.")
                return
            }
            pendingQrPromise = promise
        }
        try {
            val options = com.journeyapps.barcodescanner.ScanOptions().apply {
                setCaptureActivity(PortraitCaptureActivity::class.java)
                setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                setPrompt("Scan XHermes Web Studio QR code")
                setBeepEnabled(false)
                setOrientationLocked(true)
            }
            activity.startActivityForResult(options.createScanIntent(activity), REQUEST_SCAN_QR)
        } catch (e: Exception) {
            synchronized(promiseLock) { pendingQrPromise = null }
            promise.reject("QR_SCAN_ERROR", e.message, e)
        }
    }

    fun invalidate() {
        synchronized(promiseLock) {
            pendingPickPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingPickPromise = null
            pendingPickCustomName = ""
            pendingBundlePromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingBundlePromise = null
            pendingBackupPickPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingBackupPickPromise = null
            pendingBackupSavePromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingBackupSavePromise = null
            pendingBackupSaveContent = ""
            pendingBackupSaveFileName = ""
            pendingBackupSaveAsZip = false
            pendingQrPromise?.reject("MODULE_INVALIDATED", "Module invalidated")
            pendingQrPromise = null
        }
    }

    private fun createOpenDocumentIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }

    private fun handleQrResult(resultCode: Int, data: Intent?) {
        val promise = synchronized(promiseLock) {
            val p = pendingQrPromise
            pendingQrPromise = null
            p
        } ?: return
        if (resultCode != Activity.RESULT_OK || data == null) {
            promise.reject("QR_CANCELLED", "QR scan cancelled.")
            return
        }
        val contents = data.getStringExtra(com.google.zxing.client.android.Intents.Scan.RESULT)
        if (contents.isNullOrBlank()) {
            promise.reject("QR_EMPTY", "QR code content could not be read.")
        } else {
            promise.resolve(contents)
        }
    }

    private fun handleBackupResult(resultCode: Int, data: Intent?) {
        val promise = synchronized(promiseLock) {
            val p = pendingBackupPickPromise
            pendingBackupPickPromise = null
            p
        } ?: return
        val uri: Uri? = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) {
            promise.reject("PICK_CANCELLED", "Backup selection cancelled.")
            return
        }
        runIo(promise, "BACKUP_PICK_ERROR") {
            val backupJson = BackupArchiveManager.readBackupFromUri(reactContext, uri)
            promise.resolve(backupJson)
        }
    }

    private fun handleSaveBackupResult(resultCode: Int, data: Intent?) {
        val promise: Promise?
        val content: String
        val fallbackName: String
        val asZip: Boolean
        synchronized(promiseLock) {
            promise = pendingBackupSavePromise
            content = pendingBackupSaveContent
            fallbackName = pendingBackupSaveFileName
            asZip = pendingBackupSaveAsZip
            pendingBackupSavePromise = null
            pendingBackupSaveContent = ""
            pendingBackupSaveFileName = ""
            pendingBackupSaveAsZip = false
        }
        if (promise == null) return
        val uri: Uri? = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) {
            promise.reject("SAVE_CANCELLED", "Backup export cancelled.")
            return
        }
        runIo(promise, "BACKUP_SAVE_ERROR") {
            if (asZip) {
                BackupArchiveManager.writeZipBackupToUri(reactContext, uri, content)
            } else {
                BackupArchiveManager.writeJsonBackupToUri(reactContext, uri, content)
            }
            promise.resolve(queryDisplayName(uri) ?: fallbackName)
        }
    }

    private fun handleBundleResult(resultCode: Int, data: Intent?) {
        val promise = synchronized(promiseLock) {
            val p = pendingBundlePromise
            pendingBundlePromise = null
            p
        } ?: return
        val uri: Uri? = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) {
            promise.reject("PICK_CANCELLED", "Bundle selection cancelled.")
            return
        }
        runIo(promise, "BUNDLE_INSTALL_ERROR") {
            try {
                val bytes = reactContext.contentResolver.openInputStream(uri)?.use {
                    AtomicFileUtil.readBytesBounded(it, LibraryStorageUtil.MAX_BUNDLE_ZIP_BYTES, "Bundle archive")
                } ?: throw BundleValidationException("Failed to read selected bundle file.")
                val installed = BundlePackageManager.installFromBytes(reactContext, bytes)
                promise.resolve(installed.toString())
            } catch (e: BundleValidationException) {
                promise.reject("INVALID_BUNDLE", e.message, e)
            }
        }
    }

    private fun handleLibraryResult(resultCode: Int, data: Intent?) {
        val (promise, customName) = synchronized(promiseLock) {
            val p = pendingPickPromise
            val name = pendingPickCustomName
            pendingPickPromise = null
            pendingPickCustomName = ""
            Pair(p, name)
        }
        if (promise == null) return
        val uri: Uri? = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) {
            promise.reject("PICK_CANCELLED", "File selection cancelled.")
            return
        }
        runIo(promise, "PICK_ERROR") {
            val resolvedFileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.so"
            val safeFileName = LibraryStorageUtil.sanitizeSingleFileName(resolvedFileName, ensureSoSuffix = true)
            val libsDir = File(reactContext.filesDir, "xhermes_libs")
            if (!libsDir.exists()) libsDir.mkdirs()

            val bytes = reactContext.contentResolver.openInputStream(uri)?.use {
                AtomicFileUtil.readBytesBounded(it, LibraryStorageUtil.MAX_LIB_BYTES, "Library file")
            } ?: throw Exception("Failed to read selected file.")
            if (!LibraryStorageUtil.isElfHeader(bytes)) {
                throw IllegalArgumentException("Selected file is not a valid ELF (.so) binary.")
            }

            val outFile = File(libsDir, safeFileName)
            AtomicFileUtil.writeBytes(outFile, bytes, prefix = "xh_lib_")

            val sha256 = LibraryStorageUtil.sha256Hex(bytes)
            val displayName = customName.trim().ifEmpty { safeFileName }
            val res = JSONObject().apply {
                put("name", displayName)
                put("fileName", safeFileName)
                put("sizeBytes", bytes.size)
                put("sha256", sha256)
                put("path", outFile.absolutePath)
            }
            promise.resolve(res.toString())
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            reactContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }
}
