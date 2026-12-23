package net.gokturka.xhermes.module

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale

/**
 * Bounded HTTP/1.1 request parser (headers, constant-time auth key check, chunked/Content-Length body)
 * and JSON response writer for the local `127.0.0.1` FFI/REPL loopback server.
 */
internal object LoopbackHttpCodec {
    private const val MAX_HEADER_BYTES = 16384
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    sealed class ParseResult {
        data class Ok(val request: HttpRequest) : ParseResult()
        data class Error(val status: Int, val body: String) : ParseResult()
        object Eof : ParseResult()
    }

    fun readRequest(input: BufferedInputStream, authKeyBytes: ByteArray): ParseResult {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = input.read()
            if (b == -1) return ParseResult.Eof
            headerBytes.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (state == 4) break
            if (headerBytes.size() > MAX_HEADER_BYTES) {
                return ParseResult.Error(431, """{"ok":false,"error":"Request header fields too large"}""")
            }
        }

        val headerText = headerBytes.toString("UTF-8")
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return ParseResult.Eof

        val requestLine = lines[0].split(" ")
        val method = requestLine.getOrNull(0) ?: return ParseResult.Eof
        val rawTarget = requestLine.getOrNull(1) ?: "/"
        val path = rawTarget.substringBefore('?')

        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase(Locale.ROOT)] =
                    lines[i].substring(idx + 1).trim()
            }
        }

        val providedKey = headers["x-xhermes-key"] ?: ""
        if (!MessageDigest.isEqual(providedKey.toByteArray(Charsets.UTF_8), authKeyBytes)) {
            return ParseResult.Error(401, """{"ok":false,"error":"Unauthorized"}""")
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT) ?: ""
        val body: String = if (transferEncoding.contains("chunked")) {
            readChunkedBody(input)
                ?: return ParseResult.Error(400, """{"ok":false,"error":"Malformed or oversized chunked body"}""")
        } else {
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                return ParseResult.Error(413, """{"ok":false,"error":"Payload too large"}""")
            }
            if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var offset = 0
                while (offset < contentLength) {
                    val read = input.read(buf, offset, contentLength - offset)
                    if (read == -1) break
                    offset += read
                }
                if (offset < contentLength) {
                    return ParseResult.Error(400, """{"ok":false,"error":"Truncated request body"}""")
                }
                String(buf, 0, offset, Charsets.UTF_8)
            } else {
                ""
            }
        }

        return ParseResult.Ok(HttpRequest(method, path, headers, body))
    }

    fun writeJsonResponse(socket: Socket, status: Int, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    private fun readChunkedBody(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readCrLfLine(input) ?: return null
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
            if (chunkSize < 0) return null
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readCrLfLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (out.size() + chunkSize > MAX_BODY_BYTES) return null
            val buf = ByteArray(chunkSize)
            var off = 0
            while (off < chunkSize) {
                val n = input.read(buf, off, chunkSize - off)
                if (n == -1) return null
                off += n
            }
            out.write(buf)
            val r = input.read()
            val lf = input.read()
            if (r == -1 || lf == -1) return null
        }
        return out.toString("UTF-8")
    }

    private fun readCrLfLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return null
            if (prev == '\r'.code && b == '\n'.code) {
                val bytes = baos.toByteArray()
                return String(bytes, 0, (bytes.size - 1).coerceAtLeast(0), Charsets.UTF_8)
            }
            if (baos.size() > 4096) return null
            baos.write(b)
            prev = b
        }
    }
}
