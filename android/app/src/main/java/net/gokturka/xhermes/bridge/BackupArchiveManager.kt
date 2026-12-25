package net.gokturka.xhermes.bridge

import android.content.Context
import android.net.Uri
import net.gokturka.xhermes.SettingsProvider
import net.gokturka.xhermes.util.AtomicFileUtil
import net.gokturka.xhermes.util.LibraryStorageUtil
import net.gokturka.xhermes.xposed.XposedRemoteStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Handles hybrid JSON (.json) and full archive (.zip) backup export & import.
 *
 * - Streams ZIP archives directly to/from disk to avoid OOM on large `.so` libraries.
 * - Uses SAF `openFileDescriptor("rwt")` (fallback `"wt"`) + `flush()` + `fsync()` +
 *   streaming read-back verification so silent 0x00-corrupted writes always fail cleanly.
 * - Enforces ZIP-slip canonical containment, entry count & uncompressed byte caps,
 *   ELF magic checks on `.so` entries, null-byte checks, and path normalization across devices.
 */
object BackupArchiveManager {
    private const val MAX_ARCHIVE_ENTRIES = 512
    private const val MAX_ARCHIVE_UNCOMPRESSED_BYTES = 160L * 1024L * 1024L
    private const val MAX_SINGLE_ENTRY_BYTES = LibraryStorageUtil.MAX_LIB_BYTES.toLong()
    private const val MIN_VALID_ZIP_BYTES = 22L
    private const val IO_BUFFER_SIZE = 16 * 1024

    private val BUNDLE_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")

    fun writeJsonBackupToUri(context: Context, uri: Uri, jsonContent: String) {
        val bytes = jsonContent.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) {
            throw IllegalArgumentException("Backup payload is empty.")
        }
        val pfd = openWritableDescriptor(context, uri)
        pfd.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { out ->
                out.write(bytes)
                out.flush()
                syncQuietly(descriptor.fileDescriptor)
            }
        }

        val verifyBytes = context.contentResolver.openInputStream(uri)?.use {
            AtomicFileUtil.readBytesBounded(it, LibraryStorageUtil.MAX_BACKUP_JSON_BYTES, "Backup verification")
        } ?: throw Exception("Failed to verify saved backup file.")

        val firstMeaningful = verifyBytes.firstOrNull { !isAsciiWhitespace(it) }
        val lastMeaningful = verifyBytes.lastOrNull { !isAsciiWhitespace(it) }
        if (
            verifyBytes.isEmpty() ||
            verifyBytes.size != bytes.size ||
            firstMeaningful == null ||
            lastMeaningful == null ||
            firstMeaningful == 0.toByte() ||
            lastMeaningful == 0.toByte()
        ) {
            throw Exception(
                "Backup verification failed: written file is empty or corrupted (expected ${bytes.size} bytes, read ${verifyBytes.size} bytes)."
            )
        }
    }

    fun writeZipBackupToUri(context: Context, uri: Uri, backupJsonContent: String) {
        val backupJsonBytes = backupJsonContent.toByteArray(Charsets.UTF_8)
        if (backupJsonBytes.isEmpty()) {
            throw IllegalArgumentException("Backup metadata payload is empty.")
        }
        val rootObj = try {
            JSONObject(backupJsonContent)
        } catch (t: Throwable) {
            throw IllegalArgumentException("Invalid backup JSON metadata: ${t.message}", t)
        }

        val officialFridaIds = collectOfficialFridaLibraryIds(rootObj.optJSONArray("configs"))
        val pfd = openWritableDescriptor(context, uri)
        pfd.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { rawOut ->
                ZipOutputStream(BufferedOutputStream(rawOut, IO_BUFFER_SIZE)).use { zos ->
                    val writtenEntries = HashSet<String>()

                    // 1. backup.json at archive root
                    putBytesEntry(zos, "backup.json", backupJsonBytes, writtenEntries)

                    // 2. Deduplicated custom user .so libraries (excluding large official Frida Gadgets)
                    val libsMeta = rootObj.optJSONArray("librariesMeta")
                    if (libsMeta != null) {
                        for (i in 0 until libsMeta.length()) {
                            val lib = libsMeta.optJSONObject(i) ?: continue
                            val libId = lib.optString("id", "").trim()
                            val rawFileName = lib.optString("fileName", "").trim()
                            if (rawFileName.isEmpty() || rawFileName.startsWith("bundles/")) continue
                            if (libId in officialFridaIds || isOfficialFridaFileName(rawFileName)) continue

                            val safeName = try {
                                LibraryStorageUtil.sanitizeSingleFileName(rawFileName)
                            } catch (_: Throwable) {
                                continue
                            }
                            val file = try {
                                LibraryStorageUtil.resolveSafeLibFile(context, safeName)
                            } catch (_: Throwable) {
                                continue
                            }
                            if (!file.exists() || !file.isFile || !hasElfHeaderFile(file)) continue
                            putFileEntry(zos, "libs/$safeName", file, writtenEntries)
                        }
                    }

                    // 3. Installed bundles (manifest.json + scripts + bundle native libs)
                    val bundlesMeta = rootObj.optJSONArray("bundlesMeta")
                    if (bundlesMeta != null) {
                        val libsRoot = File(context.filesDir, "xhermes_libs").canonicalFile
                        val bundlesRoot = File(libsRoot, "bundles").canonicalFile

                        for (i in 0 until bundlesMeta.length()) {
                            val bundle = bundlesMeta.optJSONObject(i) ?: continue
                            val rawId = bundle.optString("id", "").trim()
                            if (rawId.isEmpty() || !BUNDLE_ID_REGEX.matches(rawId)) continue
                            val safeBundleId = sanitizeBundleId(rawId)
                            val prefix = "bundles/$safeBundleId"

                            // Synthesize self-contained manifest.json for archive portability
                            val manifestObj = JSONObject().apply {
                                put("manifest_version", bundle.optInt("manifestVersion", 1))
                                put("id", rawId)
                                put("name", bundle.optString("name", rawId))
                                put("version", bundle.optString("version", "1.0.0"))
                                put("author", bundle.optString("author", ""))
                                put("description", bundle.optString("description", ""))
                                put("targetPackage", bundle.optString("targetPackage", ""))
                                bundle.optJSONObject("settings")?.let { put("settings", it) }
                                bundle.optJSONArray("optionsSchema")?.let { put("options", it) }
                            }
                            putBytesEntry(
                                zos,
                                "$prefix/manifest.json",
                                manifestObj.toString(2).toByteArray(Charsets.UTF_8),
                                writtenEntries,
                            )

                            val preCode = bundle.optString("preScript", "")
                            if (preCode.isNotEmpty()) {
                                val preFile = normalizeSubPath(bundle.optString("preScriptFile", "").trim())
                                    ?.takeIf { it.isNotEmpty() } ?: "pre.js"
                                putBytesEntry(
                                    zos,
                                    "$prefix/$preFile",
                                    preCode.toByteArray(Charsets.UTF_8),
                                    writtenEntries,
                                )
                            }
                            val postCode = bundle.optString("postScript", "")
                            if (postCode.isNotEmpty()) {
                                val postFile = normalizeSubPath(bundle.optString("postScriptFile", "").trim())
                                    ?.takeIf { it.isNotEmpty() } ?: "post.js"
                                putBytesEntry(
                                    zos,
                                    "$prefix/$postFile",
                                    postCode.toByteArray(Charsets.UTF_8),
                                    writtenEntries,
                                )
                            }

                            // Stream bundle's on-disk native libraries from xhermes_libs/bundles/<safeBundleId>/
                            val bundleDiskDir = File(bundlesRoot, safeBundleId).canonicalFile
                            if (bundleDiskDir.path.startsWith(bundlesRoot.path + File.separator) && bundleDiskDir.isDirectory) {
                                collectFilesRecursively(bundleDiskDir, bundleDiskDir).forEach { (relPath, diskFile) ->
                                    if (diskFile.isFile && (!relPath.endsWith(".so", ignoreCase = true) || hasElfHeaderFile(diskFile))) {
                                        putFileEntry(zos, "$prefix/libs/$relPath", diskFile, writtenEntries)
                                    }
                                }
                            }
                        }
                    }

                    zos.finish()
                    zos.flush()
                }
                rawOut.flush()
                syncQuietly(descriptor.fileDescriptor)
            }
        }

        // Streaming read-back verification (no full archive buffered in RAM)
        verifyZipReadBack(context, uri)
    }

    /**
     * Auto-detects `.zip` (`PK\x03\x04`) vs `.json` (`{`) backup format from the stream header.
     * Restores `.so` and bundle files atomically when importing a `.zip`, normalizes paths to the
     * current `context.filesDir`, triggers `XposedRemoteStore` sync, and returns the backup JSON string.
     */
    fun readBackupFromUri(context: Context, uri: Uri): String {
        val rawStream = context.contentResolver.openInputStream(uri)
            ?: throw Exception("Failed to open selected backup file.")

        PushbackInputStream(BufferedInputStream(rawStream, IO_BUFFER_SIZE), 4).use { pb ->
            val header = ByteArray(4)
            var readCount = 0
            while (readCount < 4) {
                val n = pb.read(header, readCount, 4 - readCount)
                if (n <= 0) break
                readCount += n
            }
            if (readCount == 0) {
                throw IllegalArgumentException("Selected backup file is empty.")
            }
            pb.unread(header, 0, readCount)

            val isZip = readCount >= 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()

            return if (isZip) {
                importZipArchive(context, pb)
            } else {
                importJsonStream(pb)
            }
        }
    }

    private fun importJsonStream(input: InputStream): String {
        val bytes = AtomicFileUtil.readBytesBounded(input, LibraryStorageUtil.MAX_BACKUP_JSON_BYTES, "Backup file")
        if (bytes.isEmpty() || bytes.any { it == 0.toByte() }) {
            throw IllegalArgumentException("Backup file is empty or corrupted (contains null bytes).")
        }
        val firstNonWs = bytes.firstOrNull { !isAsciiWhitespace(it) }
        if (firstNonWs != '{'.code.toByte()) {
            throw IllegalArgumentException("Selected file is neither a valid XHermes JSON backup nor a ZIP archive.")
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun importZipArchive(context: Context, input: InputStream): String {
        val stagingRoot = File(context.cacheDir, "xh_backup_restore_${System.nanoTime()}").canonicalFile
        if (!stagingRoot.mkdirs()) {
            throw Exception("Failed to create temporary staging directory for backup restore.")
        }

        val stagedLibs = linkedMapOf<String, File>() // safeFileName -> staged file
        val stagedBundleFiles = linkedMapOf<String, File>() // "bundles/<safeBundleId>/<subRelPath>" -> staged file
        var backupJsonBytes: ByteArray? = null

        try {
            ZipInputStream(input).use { zis ->
                var entryCount = 0
                var totalUncompressed = 0L
                val buf = ByteArray(IO_BUFFER_SIZE)

                var entry = zis.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ARCHIVE_ENTRIES) {
                        throw IllegalArgumentException("Backup archive contains too many entries (max $MAX_ARCHIVE_ENTRIES).")
                    }
                    val normalized = normalizeSubPath(entry.name)
                        ?: throw SecurityException("Unsafe path in backup archive: ${entry.name}")

                    if (!entry.isDirectory && normalized.isNotEmpty()) {
                        when {
                            normalized == "backup.json" -> {
                                val out = ByteArrayOutputStream()
                                var entryBytes = 0L
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n <= 0) break
                                    entryBytes += n
                                    totalUncompressed += n
                                    if (entryBytes > LibraryStorageUtil.MAX_BACKUP_JSON_BYTES || totalUncompressed > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                                        throw IllegalArgumentException("Backup metadata exceeds maximum allowed size.")
                                    }
                                    out.write(buf, 0, n)
                                }
                                backupJsonBytes = out.toByteArray()
                            }

                            normalized.startsWith("libs/") -> {
                                val rawName = normalized.removePrefix("libs/")
                                if (rawName.contains('/')) {
                                    throw SecurityException("Nested path not allowed under libs/: $normalized")
                                }
                                val safeName = LibraryStorageUtil.sanitizeSingleFileName(rawName)
                                val stagedFile = createContainedFile(stagingRoot, "libs/$safeName")
                                val written = streamZipEntryToFile(zis, stagedFile, buf, totalUncompressed, requireElf = true)
                                totalUncompressed += written
                                stagedLibs[safeName] = stagedFile
                            }

                            normalized.startsWith("bundles/") -> {
                                val rest = normalized.removePrefix("bundles/")
                                val slashIdx = rest.indexOf('/')
                                if (slashIdx > 0) {
                                    val safeBundleId = rest.substring(0, slashIdx)
                                    val innerPath = rest.substring(slashIdx + 1)
                                    if (!BUNDLE_ID_REGEX.matches(safeBundleId) && !safeBundleId.matches(Regex("^[a-zA-Z0-9._-]{1,64}$"))) {
                                        throw SecurityException("Invalid bundle directory name in archive: $safeBundleId")
                                    }
                                    // Restore bundle native files stored under bundles/<id>/libs/<subPath>
                                    if (innerPath.startsWith("libs/")) {
                                        val subRel = innerPath.removePrefix("libs/")
                                        val safeSubRel = normalizeSubPath(subRel)
                                            ?: throw SecurityException("Unsafe bundle library path: $normalized")
                                        if (safeSubRel.isNotEmpty()) {
                                            val requireElf = safeSubRel.endsWith(".so", ignoreCase = true)
                                            val stagedFile = createContainedFile(stagingRoot, "bundles/$safeBundleId/$safeSubRel")
                                            val written = streamZipEntryToFile(zis, stagedFile, buf, totalUncompressed, requireElf = requireElf)
                                            totalUncompressed += written
                                            stagedBundleFiles["bundles/$safeBundleId/$safeSubRel"] = stagedFile
                                        }
                                    } else {
                                        // Count bytes of non-lib bundle entries (manifest.json, pre.js, post.js) against ZIP-bomb cap
                                        totalUncompressed += drainZipEntryBounded(zis, buf, totalUncompressed)
                                    }
                                }
                            }

                            else -> {
                                totalUncompressed += drainZipEntryBounded(zis, buf, totalUncompressed)
                            }
                        }
                    }

                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val jsonBytes = backupJsonBytes
                ?: throw IllegalArgumentException("Invalid backup archive: 'backup.json' not found at archive root.")
            if (jsonBytes.isEmpty() || jsonBytes.any { it == 0.toByte() }) {
                throw IllegalArgumentException("Backup archive 'backup.json' is empty or corrupted (contains null bytes).")
            }

            val backupObj = try {
                JSONObject(String(jsonBytes, Charsets.UTF_8))
            } catch (t: Throwable) {
                throw IllegalArgumentException("Backup archive 'backup.json' is malformed JSON: ${t.message}", t)
            }

            // Atomically commit staged .so files into xhermes_libs/
            val libsRoot = File(context.filesDir, "xhermes_libs").canonicalFile
            if (!libsRoot.exists()) libsRoot.mkdirs()

            var restoredLibsCount = 0
            for ((safeName, stagedFile) in stagedLibs) {
                val targetFile = LibraryStorageUtil.resolveSafeLibFile(context, safeName)
                atomicMoveOrCopyFile(stagedFile, targetFile)
                restoredLibsCount++
            }

            var restoredBundleFilesCount = 0
            for ((relPath, stagedFile) in stagedBundleFiles) {
                val targetFile = LibraryStorageUtil.resolveSafeLibFile(context, relPath)
                atomicMoveOrCopyFile(stagedFile, targetFile)
                restoredBundleFilesCount++
            }

            // Normalize absolute paths in librariesMeta & bundlesMeta to current context.filesDir
            normalizeRestoredPaths(context, backupObj)

            // Sync XposedRemoteStore so AppsFilter targets immediately see restored .so files
            triggerRemoteStoreSync(context)

            backupObj.put(
                "_restoreStats",
                JSONObject().apply {
                    put("format", "zip")
                    put("restoredLibs", restoredLibsCount)
                    put("restoredBundleFiles", restoredBundleFilesCount)
                },
            )
            return backupObj.toString()
        } finally {
            stagingRoot.deleteRecursively()
        }
    }

    private fun normalizeRestoredPaths(context: Context, backupObj: JSONObject) {
        val libsMeta = backupObj.optJSONArray("librariesMeta")
        if (libsMeta != null) {
            for (i in 0 until libsMeta.length()) {
                val lib = libsMeta.optJSONObject(i) ?: continue
                val fileName = lib.optString("fileName", "").trim()
                if (fileName.isEmpty()) {
                    lib.remove("sourcePath")
                    continue
                }
                val resolved = try {
                    LibraryStorageUtil.resolveSafeLibFile(context, fileName)
                } catch (_: Throwable) {
                    null
                }
                if (resolved != null && resolved.exists() && resolved.isFile) {
                    lib.put("sourcePath", resolved.absolutePath)
                    lib.put("sizeBytes", resolved.length())
                    if (lib.optString("sha256", "").isBlank()) {
                        LibraryStorageUtil.sha256File(resolved)?.let { lib.put("sha256", it) }
                    }
                } else {
                    // Clear stale absolute path from another device / install
                    lib.remove("sourcePath")
                }
            }
        }

        val bundlesMeta = backupObj.optJSONArray("bundlesMeta")
        if (bundlesMeta != null) {
            for (i in 0 until bundlesMeta.length()) {
                val bundle = bundlesMeta.optJSONObject(i) ?: continue
                val bundleLibs = bundle.optJSONArray("libraries") ?: continue
                for (j in 0 until bundleLibs.length()) {
                    val bl = bundleLibs.optJSONObject(j) ?: continue
                    val fileName = bl.optString("fileName", "").trim()
                    val resolved = if (fileName.isNotEmpty()) {
                        try {
                            LibraryStorageUtil.resolveSafeLibFile(context, fileName)
                        } catch (_: Throwable) {
                            null
                        }
                    } else null
                    if (resolved != null && resolved.exists() && resolved.isFile) {
                        bl.put("sourcePath", resolved.absolutePath)
                        bl.put("sizeBytes", resolved.length())
                        if (bl.optString("sha256", "").isBlank()) {
                            LibraryStorageUtil.sha256File(resolved)?.let { bl.put("sha256", it) }
                        }
                    } else {
                        bl.remove("sourcePath")
                    }
                }
            }
        }
    }

    private fun triggerRemoteStoreSync(context: Context) {
        try {
            val currentConfigsJson = synchronized(SettingsProvider.CONFIGS_LOCK) {
                val prefs = context.getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
                prefs.getString("configs_json", "[]") ?: "[]"
            }
            XposedRemoteStore.syncConfigsAsync(context, currentConfigsJson)
        } catch (_: Throwable) {}
    }

    private fun verifyZipReadBack(context: Context, uri: Uri) {
        context.contentResolver.openInputStream(uri)?.use { rawIn ->
            BufferedInputStream(rawIn, IO_BUFFER_SIZE).use { bis ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                val head = ByteArray(4)
                var headLen = 0
                var totalBytes = 0L
                var anyNonZeroAfterHead = false

                while (true) {
                    val n = bis.read(buf)
                    if (n <= 0) break
                    var offset = 0
                    if (headLen < 4) {
                        val take = minOf(4 - headLen, n)
                        System.arraycopy(buf, 0, head, headLen, take)
                        headLen += take
                        offset = take
                    }
                    if (!anyNonZeroAfterHead) {
                        for (i in offset until n) {
                            if (buf[i] != 0.toByte()) {
                                anyNonZeroAfterHead = true
                                break
                            }
                        }
                    }
                    totalBytes += n
                }

                val validMagic = headLen == 4 &&
                    head[0] == 0x50.toByte() &&
                    head[1] == 0x4B.toByte() &&
                    head[2] == 0x03.toByte() &&
                    head[3] == 0x04.toByte()

                if (!validMagic || totalBytes < MIN_VALID_ZIP_BYTES || !anyNonZeroAfterHead) {
                    throw Exception(
                        "Backup ZIP verification failed: written archive is empty, missing PK header, or corrupted (read $totalBytes bytes)."
                    )
                }
            }
        } ?: throw Exception("Failed to verify saved backup archive.")
    }

    private fun streamZipEntryToFile(
        zis: ZipInputStream,
        destFile: File,
        buf: ByteArray,
        currentTotal: Long,
        requireElf: Boolean,
    ): Long {
        destFile.parentFile?.mkdirs()
        var entryBytes = 0L
        val head = ByteArray(4)
        var headLen = 0

        FileOutputStream(destFile).use { fos ->
            while (true) {
                val n = zis.read(buf)
                if (n <= 0) break
                entryBytes += n
                if (entryBytes > MAX_SINGLE_ENTRY_BYTES || currentTotal + entryBytes > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                    throw IllegalArgumentException("Backup archive uncompressed size exceeds limit (max 160 MB).")
                }
                if (headLen < 4) {
                    val take = minOf(4 - headLen, n)
                    System.arraycopy(buf, 0, head, headLen, take)
                    headLen += take
                }
                fos.write(buf, 0, n)
            }
            fos.flush()
        }

        if (entryBytes == 0L) {
            destFile.delete()
            throw IllegalArgumentException("Corrupted archive entry: '${destFile.name}' is empty.")
        }
        if (requireElf && (headLen < 4 || !LibraryStorageUtil.isElfHeader(head))) {
            destFile.delete()
            throw IllegalArgumentException("Invalid native library in backup archive: '${destFile.name}' is not a valid ELF (.so) binary.")
        }
        return entryBytes
    }

    private fun drainZipEntryBounded(zis: ZipInputStream, buf: ByteArray, currentTotal: Long): Long {
        var entryBytes = 0L
        while (true) {
            val n = zis.read(buf)
            if (n <= 0) break
            entryBytes += n
            if (entryBytes > MAX_SINGLE_ENTRY_BYTES || currentTotal + entryBytes > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                throw IllegalArgumentException("Backup archive uncompressed size exceeds limit (max 160 MB).")
            }
        }
        return entryBytes
    }

    private fun atomicMoveOrCopyFile(stagedFile: File, targetFile: File) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent, ".xh_restore_${targetFile.name}_${System.nanoTime()}.tmp")
        try {
            FileInputStream(stagedFile).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(IO_BUFFER_SIZE)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                    syncQuietly(output.fd)
                }
            }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.copyTo(targetFile, overwrite = true)
                    tmp.delete()
                }
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun putBytesEntry(
        zos: ZipOutputStream,
        entryName: String,
        data: ByteArray,
        writtenEntries: MutableSet<String>,
    ) {
        if (!writtenEntries.add(entryName)) return
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(data)
        zos.closeEntry()
    }

    private fun putFileEntry(
        zos: ZipOutputStream,
        entryName: String,
        file: File,
        writtenEntries: MutableSet<String>,
    ) {
        if (!writtenEntries.add(entryName)) return
        zos.putNextEntry(ZipEntry(entryName))
        val buf = ByteArray(IO_BUFFER_SIZE)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
    }

    private fun openWritableDescriptor(context: Context, uri: Uri) =
        try {
            context.contentResolver.openFileDescriptor(uri, "rwt")
        } catch (_: Throwable) {
            null
        } ?: try {
            context.contentResolver.openFileDescriptor(uri, "wt")
        } catch (_: Throwable) {
            null
        } ?: throw Exception("Failed to open destination file for writing.")

    private fun syncQuietly(fd: java.io.FileDescriptor) {
        try {
            fd.sync()
        } catch (_: Throwable) {
            // Virtual pipe-backed SAF providers may not support fsync; read-back verifies integrity.
        }
    }

    private fun createContainedFile(root: File, relPath: String): File {
        val canonicalRoot = root.canonicalFile
        val candidate = File(canonicalRoot, relPath).canonicalFile
        if (!candidate.path.startsWith(canonicalRoot.path + File.separator)) {
            throw SecurityException("Archive entry escapes staging directory: $relPath")
        }
        return candidate
    }

    private fun collectFilesRecursively(baseDir: File, currentDir: File): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        val children = currentDir.listFiles() ?: return out
        for (child in children) {
            val canonical = child.canonicalFile
            if (!canonical.path.startsWith(baseDir.path + File.separator)) continue
            if (canonical.isDirectory) {
                out.addAll(collectFilesRecursively(baseDir, canonical))
            } else if (canonical.isFile) {
                val rel = canonical.path.removePrefix(baseDir.path + File.separator).replace('\\', '/')
                out.add(rel to canonical)
            }
        }
        return out
    }

    private fun collectOfficialFridaLibraryIds(configs: JSONArray?): Set<String> {
        val ids = HashSet<String>()
        if (configs == null) return ids
        for (i in 0 until configs.length()) {
            val cfg = configs.optJSONObject(i) ?: continue
            val fg = cfg.optJSONObject("fridaGadget") ?: continue
            if (fg.optString("source", "").equals("official", ignoreCase = true)) {
                val libId = fg.optString("libraryId", "").trim()
                if (libId.isNotEmpty()) ids.add(libId)
            }
        }
        return ids
    }

    private fun isOfficialFridaFileName(rawFileName: String): Boolean {
        val base = File(rawFileName).name.lowercase(Locale.ROOT)
        return base.startsWith("frida-gadget-") && base.endsWith(".so")
    }

    private fun hasElfHeaderFile(file: File): Boolean {
        return try {
            FileInputStream(file).use { fis ->
                val head = ByteArray(4)
                fis.read(head) == 4 && LibraryStorageUtil.isElfHeader(head)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun sanitizeBundleId(rawId: String): String =
        rawId.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private fun normalizeSubPath(raw: String): String? {
        if (raw.isEmpty()) return ""
        if (raw.indexOf('\u0000') >= 0) return null
        var cleaned = raw.replace('\\', '/')
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.removePrefix("./")
        }
        if (cleaned.startsWith("/")) return null
        val segments = cleaned.split("/")
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return cleaned
    }

    private fun isAsciiWhitespace(b: Byte): Boolean =
        b == ' '.code.toByte() || b == '\n'.code.toByte() || b == '\r'.code.toByte() || b == '\t'.code.toByte()
}
