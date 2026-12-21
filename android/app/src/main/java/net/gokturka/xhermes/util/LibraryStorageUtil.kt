package net.gokturka.xhermes.util

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Single source of truth for ELF header validation, SHA-256 digests, Base64 size guards,
 * and canonical `xhermes_libs` sandbox path resolution.
 */
object LibraryStorageUtil {
    const val MAX_LIB_BYTES = 128 * 1024 * 1024
    const val MAX_BUNDLE_ZIP_BYTES = 96 * 1024 * 1024
    const val MAX_BACKUP_JSON_BYTES = 16 * 1024 * 1024

    fun isElfHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x7F.toByte() &&
            bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun sha256File(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Decodes Base64 while checking encoded length BEFORE allocating the decoded [ByteArray]
     * to prevent OOM DoS / crashes on oversized RPC payloads.
     */
    fun decodeBase64Bounded(base64Data: String, maxDecodedBytes: Int, label: String): ByteArray {
        val maxEncodedChars = ((maxDecodedBytes.toLong() + 2L) / 3L) * 4L + 1024L
        if (base64Data.length.toLong() > maxEncodedChars) {
            throw IllegalArgumentException("$label exceeds maximum allowed size (${maxDecodedBytes / (1024 * 1024)} MB)")
        }
        val bytes = Base64.decode(base64Data, Base64.DEFAULT)
        if (bytes.size > maxDecodedBytes) {
            throw IllegalArgumentException("$label exceeds maximum allowed size (${maxDecodedBytes / (1024 * 1024)} MB)")
        }
        return bytes
    }

    fun sanitizeSingleFileName(rawName: String, ensureSoSuffix: Boolean = false): String {
        val base = File(rawName).name
        val finalName = if (ensureSoSuffix && !base.endsWith(".so", ignoreCase = true)) "$base.so" else base
        if (finalName.isEmpty() || finalName == "." || finalName == ".." || finalName.contains("..")) {
            throw IllegalArgumentException("Invalid library filename: $rawName")
        }
        return finalName
    }

    fun resolveSafeLibFile(context: Context, rawRelPath: String): File {
        val relPath = rawRelPath.replace('\\', '/').trimStart('/')
        val segments = relPath.split("/")
        if (relPath.isEmpty() || segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw IllegalArgumentException("Invalid library path: $rawRelPath")
        }
        val libsRoot = File(context.filesDir, "xhermes_libs").canonicalFile
        val target = File(libsRoot, relPath).canonicalFile
        if (!target.path.startsWith(libsRoot.path + File.separator)) {
            throw SecurityException("Library path escapes sandbox: $rawRelPath")
        }
        return target
    }
}
