package com.xhermes.bridge

import android.content.Context
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads, decompresses (.xz), verifies ELF magic, and stores Frida Gadget binaries.
 */
object FridaGadgetDownloader {
    private val VERSION_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([a-zA-Z0-9._-]*)?$")

    fun download(context: Context, version: String, abi: String, customUrl: String?): JSONObject {
        val cleanVer = version.trim().removePrefix("v")
        require(cleanVer.matches(VERSION_REGEX)) { "Invalid Frida version: $version" }

        val normAbi = abi.trim().lowercase().ifEmpty { "arm64-v8a" }
        val fridaArch = when (normAbi) {
            "arm64-v8a", "arm64" -> "android-arm64"
            "armeabi-v7a", "arm" -> "android-arm"
            "x86_64" -> "android-x86_64"
            "x86" -> "android-x86"
            else -> throw IllegalArgumentException("Unsupported ABI: $normAbi")
        }

        val targetUrl = customUrl?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "https://github.com/frida/frida/releases/download/$cleanVer/frida-gadget-$cleanVer-$fridaArch.so.xz"

        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) libsDir.mkdirs()

        val fileName = "frida-gadget-$cleanVer-$normAbi.so"
        val outFile = File(libsDir, fileName)
        val tmpFile = File(libsDir, "$fileName.tmp")

        var currentUrl = targetUrl
        var conn: HttpURLConnection? = null
        var redirects = 0
        while (redirects < 8) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20000
                readTimeout = 60000
                setRequestProperty("User-Agent", "XHermes-Android")
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw Exception("Empty redirect location (HTTP $code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            if (code != 200) {
                c.disconnect()
                throw Exception("Failed to download Frida Gadget (HTTP $code): $targetUrl")
            }
            conn = c
            break
        }
        val activeConn = conn ?: throw Exception("Too many redirects")

        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        val magic = ByteArray(4)
        var magicRead = 0

        try {
            activeConn.inputStream.use { rawIn ->
                val decompressedIn: InputStream = if (targetUrl.endsWith(".xz", ignoreCase = true)) {
                    XZInputStream(BufferedInputStream(rawIn, 32768))
                } else {
                    BufferedInputStream(rawIn, 32768)
                }
                decompressedIn.use { xzIn ->
                    tmpFile.outputStream().use { out ->
                        val buf = ByteArray(32768)
                        while (true) {
                            val n = xzIn.read(buf)
                            if (n <= 0) break
                            if (magicRead < 4) {
                                val take = minOf(4 - magicRead, n)
                                System.arraycopy(buf, 0, magic, magicRead, take)
                                magicRead += take
                            }
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                            totalBytes += n
                        }
                    }
                }
            }
        } finally {
            activeConn.disconnect()
        }

        if (magicRead < 4 || magic[0] != 0x7F.toByte() || magic[1] != 'E'.code.toByte() ||
            magic[2] != 'L'.code.toByte() || magic[3] != 'F'.code.toByte()
        ) {
            tmpFile.delete()
            throw Exception("Downloaded file is not a valid ELF (.so) binary.")
        }

        if (outFile.exists()) outFile.delete()
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        outFile.setReadable(true, true)

        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        return JSONObject().apply {
            put("name", "Frida Gadget v$cleanVer ($normAbi)")
            put("fileName", fileName)
            put("version", cleanVer)
            put("abi", normAbi)
            put("sizeBytes", totalBytes)
            put("sha256", sha256)
            put("path", outFile.absolutePath)
        }
    }
}
