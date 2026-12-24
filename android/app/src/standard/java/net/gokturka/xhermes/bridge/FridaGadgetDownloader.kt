package net.gokturka.xhermes.bridge

import android.content.Context
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Downloads, auto-detects & decompresses (.xz), verifies ELF magic, and atomically stores Frida Gadget binaries.
 */
object FridaGadgetDownloader {
    private const val MAX_DECOMPRESSED_BYTES = 160L * 1024L * 1024L
    private val VERSION_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([a-zA-Z0-9._-]*)?$")
    private val XZ_MAGIC = byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00)

    fun download(context: Context, version: String, abi: String, customUrl: String?): JSONObject {
        val cleanVer = version.trim().removePrefix("v")
        require(cleanVer.matches(VERSION_REGEX)) { "Invalid Frida version: $version" }

        val rawAbi = abi.trim().lowercase(Locale.ROOT).ifEmpty { "arm64-v8a" }
        val (canonicalAbi, fridaArch) = when (rawAbi) {
            "arm64-v8a", "arm64" -> "arm64-v8a" to "android-arm64"
            "armeabi-v7a", "arm" -> "armeabi-v7a" to "android-arm"
            "x86_64" -> "x86_64" to "android-x86_64"
            "x86" -> "x86" to "android-x86"
            else -> throw IllegalArgumentException("Unsupported ABI: $rawAbi")
        }

        val targetUrl = customUrl?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "https://github.com/frida/frida/releases/download/$cleanVer/frida-gadget-$cleanVer-$fridaArch.so.xz"

        val initialParsed = URL(targetUrl)
        val initialProtocol = initialParsed.protocol.lowercase(Locale.ROOT)
        require(initialProtocol == "https" || initialProtocol == "http") {
            "Unsupported URL scheme: ${initialParsed.protocol}"
        }

        val libsDir = File(context.filesDir, "xhermes_libs")
        if (!libsDir.exists()) libsDir.mkdirs()

        val fileName = "frida-gadget-$cleanVer-$canonicalAbi.so"
        val outFile = File(libsDir, fileName)
        val tmpFile = File.createTempFile("frida_gadget_${canonicalAbi}_", ".tmp", libsDir)

        var currentUrl = targetUrl
        var conn: HttpURLConnection? = null
        var redirects = 0
        try {
            while (redirects < 8) {
                val parsed = URL(currentUrl)
                val proto = parsed.protocol.lowercase(Locale.ROOT)
                if (proto != "https" && proto != "http") {
                    throw SecurityException("Disallowed redirect scheme: $proto")
                }
                if (initialProtocol == "https" && proto != "https") {
                    throw SecurityException("Blocked HTTPS-to-HTTP downgrade during redirect.")
                }

                val c = (parsed.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20000
                    readTimeout = 60000
                    setRequestProperty("User-Agent", "XHermes-Android")
                    setRequestProperty("Accept", "application/octet-stream")
                }
                val code = try {
                    c.responseCode
                } catch (t: Throwable) {
                    c.disconnect()
                    throw t
                }
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) throw Exception("Empty redirect location (HTTP $code)")
                    currentUrl = URL(parsed, loc).toString()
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
                    val buffered = BufferedInputStream(rawIn, 32768)
                    buffered.mark(XZ_MAGIC.size)
                    val probe = ByteArray(XZ_MAGIC.size)
                    var probeRead = 0
                    while (probeRead < XZ_MAGIC.size) {
                        val r = buffered.read(probe, probeRead, XZ_MAGIC.size - probeRead)
                        if (r <= 0) break
                        probeRead += r
                    }
                    buffered.reset()

                    val isXz = probeRead == XZ_MAGIC.size && probe.contentEquals(XZ_MAGIC)
                    val decompressedIn: InputStream = if (isXz) XZInputStream(buffered) else buffered
                    decompressedIn.use { dataIn ->
                        tmpFile.outputStream().use { out ->
                            val buf = ByteArray(32768)
                            while (true) {
                                val n = dataIn.read(buf)
                                if (n <= 0) break
                                totalBytes += n
                                if (totalBytes > MAX_DECOMPRESSED_BYTES) {
                                    throw Exception("Frida Gadget exceeds maximum allowed size (160 MB).")
                                }
                                if (magicRead < 4) {
                                    val take = minOf(4 - magicRead, n)
                                    System.arraycopy(buf, 0, magic, magicRead, take)
                                    magicRead += take
                                }
                                digest.update(buf, 0, n)
                                out.write(buf, 0, n)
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
                throw Exception("Downloaded file is not a valid ELF (.so) binary.")
            }

            tmpFile.setReadable(true, true)
            // Atomic POSIX rename over outFile preserves any active readers of the previous inode
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            outFile.setReadable(true, true)

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            return JSONObject().apply {
                put("name", "Frida Gadget v$cleanVer ($canonicalAbi)")
                put("fileName", fileName)
                put("version", cleanVer)
                put("abi", canonicalAbi)
                put("sizeBytes", totalBytes)
                put("sha256", sha256)
                put("path", outFile.absolutePath)
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }
}
