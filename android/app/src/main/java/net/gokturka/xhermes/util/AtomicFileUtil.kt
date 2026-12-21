package net.gokturka.xhermes.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Shared atomic file I/O and bounded stream reading helpers.
 * Uses temp-file + unlink-before-rename so active mmap readers (multi-process `.so` files)
 * never receive SIGBUS on replacement.
 */
object AtomicFileUtil {
    fun writeBytes(destFile: File, bytes: ByteArray, prefix: String = "xh_bin_") {
        val parent = destFile.parentFile ?: throw IllegalArgumentException("Invalid target directory")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile(prefix, ".tmp", parent)
        try {
            tmp.writeBytes(bytes)
            replaceAtomically(tmp, destFile, copyFallback = true)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun writeText(
        destFile: File,
        content: String,
        prefix: String = "xh_txt_",
        ownerReadableOnly: Boolean = false,
    ) {
        val parent = destFile.parentFile ?: throw IllegalArgumentException("Invalid target directory")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile(prefix, ".tmp", parent)
        try {
            tmp.writeText(content, Charsets.UTF_8)
            if (ownerReadableOnly) {
                tmp.setReadable(true, true)
            }
            replaceAtomically(tmp, destFile, copyFallback = true)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun writeStream(destFile: File, input: InputStream, prefix: String = "xh_str_") {
        val parent = destFile.parentFile ?: return
        if (!parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile(prefix, ".tmp", parent)
        try {
            tmp.outputStream().use { output -> input.copyTo(output) }
            replaceAtomically(tmp, destFile, copyFallback = true)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun replaceAtomically(tmpFile: File, destFile: File, copyFallback: Boolean): Boolean {
        if (tmpFile.renameTo(destFile)) return true
        // Unlink existing inode before rename so any other process holding mmap stays valid (no SIGBUS)
        destFile.delete()
        if (tmpFile.renameTo(destFile)) return true
        if (copyFallback) {
            tmpFile.copyTo(destFile, overwrite = true)
            tmpFile.delete()
            return true
        }
        tmpFile.delete()
        return false
    }

    /**
     * Reads an [InputStream] into memory up to [maxBytes], throwing [IllegalArgumentException]
     * immediately if the stream exceeds the cap (prevents OOM crashes on oversized SAF selections).
     */
    fun readBytesBounded(input: InputStream, maxBytes: Int, limitLabel: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0L
        val limit = maxBytes.toLong()
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            total += n
            if (total > limit) {
                throw IllegalArgumentException("$limitLabel exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MB).")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
