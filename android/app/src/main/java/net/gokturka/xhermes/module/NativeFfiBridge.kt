package net.gokturka.xhermes.module

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import io.github.libxposed.api.XposedInterface
import net.gokturka.xhermes.util.RemoteIpcNames
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

object NativeFfiBridge {
    private const val MAX_HEADER_BYTES = 16384
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var isJsiInstalled: Boolean = false
        private set

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    private var replResolver: ContentResolver? = null

    @Volatile
    private var replPackageName: String = ""

    @Volatile
    private var replXposed: XposedInterface? = null

    @Volatile
    private var providerBlockedUntilMs: Long = 0L

    private data class FallbackEvent(val id: Long, val ts: Long, val topic: String, val payload: String)
    private val fallbackEventsLock = Any()
    private val fallbackEvents = ArrayDeque<FallbackEvent>(256)
    private var nextFallbackEventId = 1L

    val authKey: String = run {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }
    private val authKeyBytes: ByteArray = authKey.toByteArray(Charsets.UTF_8)

    @Volatile
    private var serverStarted = false

    @JvmStatic
    external fun nativeHasSymbol(libPath: String, symbolName: String): Boolean

    @JvmStatic
    external fun nativeCallSymbol(
        libPath: String,
        symbolName: String,
        retType: String,
        argTypes: Array<String>,
        argValues: Array<String>,
    ): String?

    @JvmStatic
    external fun nativeEmitEvent(topic: String, payload: String)

    @JvmStatic
    external fun nativeDrainEvents(afterId: Long): String?

    @JvmStatic
    external fun nativeFfiControl(op: String, payloadJson: String): String?

    @JvmStatic
    external fun nativeInstallJsi(runtimePtr: Long): Boolean

    fun resetJsiState() {
        isJsiInstalled = false
    }

    fun installJsiOnRuntime(runtimePtr: Long): Boolean {
        if (!isNativeLoaded || runtimePtr == 0L) return false
        return try {
            val ok = nativeInstallJsi(runtimePtr)
            isJsiInstalled = ok
            if (ok) {
                XLog.i("NativeFfiBridge: Synchronous JSI HostFunctions installed (ptr=0x${runtimePtr.toString(16)}).")
            }
            ok
        } catch (t: Throwable) {
            isJsiInstalled = false
            XLog.w("NativeFfiBridge: nativeInstallJsi failed (loopback fallback active): ${t.message}")
            false
        }
    }

    @Synchronized
    fun configureRepl(resolver: ContentResolver, packageName: String, xposed: XposedInterface? = null) {
        replResolver = resolver
        replPackageName = packageName
        if (xposed != null) {
            replXposed = xposed
        }
        if (!serverStarted) {
            startLoopbackServer()
        }
    }

    fun emitEvent(topic: String, payload: String) {
        if (isNativeLoaded) {
            try {
                nativeEmitEvent(topic, payload)
                return
            } catch (_: Throwable) {}
        }
        synchronized(fallbackEventsLock) {
            val id = nextFallbackEventId++
            fallbackEvents.addLast(FallbackEvent(id, System.currentTimeMillis(), topic, payload))
            while (fallbackEvents.size > 256) fallbackEvents.pollFirst()
        }
    }

    private fun drainEventsJson(afterId: Long): String {
        if (isNativeLoaded) {
            try {
                val nativeRes = nativeDrainEvents(afterId)
                if (!nativeRes.isNullOrBlank()) return nativeRes
            } catch (_: Throwable) {}
        }
        val arr = JSONArray()
        var lastId = afterId
        synchronized(fallbackEventsLock) {
            for (ev in fallbackEvents) {
                if (ev.id > afterId) {
                    arr.put(
                        JSONObject().apply {
                            put("id", ev.id)
                            put("ts", ev.ts)
                            put("topic", ev.topic)
                            put("payload", ev.payload)
                        }
                    )
                    if (ev.id > lastId) lastId = ev.id
                }
            }
        }
        return JSONObject().apply {
            put("ok", true)
            put("lastId", lastId)
            put("events", arr)
        }.toString()
    }

    @Synchronized
    fun init(ffiLibraryPath: String): Boolean {
        if (!isNativeLoaded) {
            try {
                System.load(ffiLibraryPath)
                isNativeLoaded = true
                XLog.i("NativeFfiBridge: libxhermes_ffi.so loaded successfully from $ffiLibraryPath")
                // Migrate any pre-init fallback events into the Rust queue so none are lost
                synchronized(fallbackEventsLock) {
                    while (fallbackEvents.isNotEmpty()) {
                        val ev = fallbackEvents.pollFirst() ?: break
                        try { nativeEmitEvent(ev.topic, ev.payload) } catch (_: Throwable) {}
                    }
                }
            } catch (t: Throwable) {
                XLog.e("NativeFfiBridge: Failed to load libxhermes_ffi.so", t)
                return false
            }
        }
        if (!serverStarted) {
            startLoopbackServer()
        }
        return isNativeLoaded && port > 0
    }

    private fun startLoopbackServer() {
        val boundLatch = CountDownLatch(1)
        thread(isDaemon = true, name = "XHermes-FFI-Loopback") {
            var serverSocket: ServerSocket? = null
            // Bounded pool + bounded queue prevents FD exhaustion if FFI calls block
            val workerPool = ThreadPoolExecutor(
                4,
                12,
                30L,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(64),
                { r -> Thread(r, "XHermes-FFI-Worker").apply { isDaemon = true } }
            )
            try {
                // Bind on background thread so StrictMode NetworkOnMainThread never fires in Application.attach
                serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
                port = serverSocket.localPort
                serverStarted = true
                XLog.i("NativeFfiBridge: Loopback FFI server listening on 127.0.0.1:$port")
                boundLatch.countDown()

                while (!serverSocket.isClosed) {
                    try {
                        val client = serverSocket.accept()
                        try {
                            workerPool.execute { handleClient(client) }
                        } catch (_: Throwable) {
                            try { writeResponse(client, 503, """{"ok":false,"error":"Server busy"}""") } catch (_: Throwable) {}
                            try { client.close() } catch (_: Throwable) {}
                        }
                    } catch (t: Throwable) {
                        if (!serverSocket.isClosed) {
                            XLog.w("NativeFfiBridge accept error: ${t.message}")
                        }
                    }
                }
            } catch (t: Throwable) {
                XLog.e("NativeFfiBridge: Failed to start loopback server", t)
                boundLatch.countDown()
            } finally {
                try { serverSocket?.close() } catch (_: Throwable) {}
                workerPool.shutdownNow()
            }
        }
        try {
            boundLatch.await(1500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun readChunkedBody(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readCrLfLine(input) ?: return null
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: return null
            if (chunkSize < 0) return null
            if (chunkSize == 0) {
                // Consume trailing headers until empty line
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
            // Consume CRLF after chunk payload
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

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 5000
                val input = BufferedInputStream(sock.getInputStream())
                val headerBytes = ByteArrayOutputStream()
                var state = 0
                while (true) {
                    val b = input.read()
                    if (b == -1) return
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
                        writeResponse(sock, 431, """{"ok":false,"error":"Request header fields too large"}""")
                        return
                    }
                }

                val headerText = headerBytes.toString("UTF-8")
                val lines = headerText.split("\r\n")
                if (lines.isEmpty()) return

                val requestLine = lines[0].split(" ")
                val method = requestLine.getOrNull(0) ?: return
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
                    writeResponse(sock, 401, """{"ok":false,"error":"Unauthorized"}""")
                    return
                }

                val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT) ?: ""
                val body: String = if (transferEncoding.contains("chunked")) {
                    readChunkedBody(input) ?: run {
                        writeResponse(sock, 400, """{"ok":false,"error":"Malformed or oversized chunked body"}""")
                        return
                    }
                } else {
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                        writeResponse(sock, 413, """{"ok":false,"error":"Payload too large"}""")
                        return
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
                            writeResponse(sock, 400, """{"ok":false,"error":"Truncated request body"}""")
                            return
                        }
                        String(buf, 0, offset, Charsets.UTF_8)
                    } else {
                        ""
                    }
                }

                when {
                    path == "/ffi/health" -> {
                        writeResponse(sock, 200, """{"ok":true,"loaded":$isNativeLoaded}""")
                    }
                    path == "/ffi/events" && method == "POST" -> {
                        val req = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val afterId = req.optLong("afterId", 0L)
                        writeResponse(sock, 200, drainEventsJson(afterId))
                    }
                    path == "/ffi/emit" && method == "POST" -> {
                        val req = JSONObject(body)
                        val topic = req.optString("topic", "")
                        val payload = req.optString("payload", "")
                        emitEvent(topic, payload)
                        writeResponse(sock, 200, """{"ok":true}""")
                    }
                    path == "/repl/poll" && method == "GET" -> {
                        val resolver = replResolver
                        val pkg = replPackageName
                        var cmdsArr = JSONArray()
                        var providerOk = false
                        val nowMs = System.currentTimeMillis()
                        if (resolver != null && pkg.isNotBlank() && nowMs >= providerBlockedUntilMs) {
                            try {
                                val pollUri = Uri.parse("content://net.gokturka.xhermes.provider/repl/poll?pkg=${Uri.encode(pkg)}")
                                val cursor = resolver.query(pollUri, null, null, null, null)
                                if (cursor != null) {
                                    providerOk = true
                                    cursor.use { c ->
                                        val idIdx = c.getColumnIndex("id")
                                        val codeIdx = c.getColumnIndex("code")
                                        while (c.moveToNext()) {
                                            if (idIdx != -1 && codeIdx != -1) {
                                                cmdsArr.put(
                                                    JSONObject().apply {
                                                        put("id", c.getString(idIdx))
                                                        put("code", c.getString(codeIdx))
                                                    }
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    providerBlockedUntilMs = nowMs + 30_000L
                                }
                            } catch (_: Throwable) {
                                providerBlockedUntilMs = nowMs + 30_000L
                            }
                        }
                        if (!providerOk && pkg.isNotBlank()) {
                            cmdsArr = pollReplViaLoopback(pkg)
                        }
                        val resp = JSONObject().apply {
                            put("ok", true)
                            put("commands", cmdsArr)
                        }.toString()
                        writeResponse(sock, 200, resp)
                    }
                    path == "/repl/result" && method == "POST" -> {
                        val req = JSONObject(body)
                        val resolver = replResolver
                        var providerOk = false
                        val nowMs = System.currentTimeMillis()
                        if (resolver != null && nowMs >= providerBlockedUntilMs) {
                            try {
                                val resUri = Uri.parse("content://net.gokturka.xhermes.provider/repl/result")
                                val values = ContentValues().apply {
                                    put("id", req.optString("id", ""))
                                    put("ok", req.optBoolean("ok", false))
                                    put("value", req.optString("value", ""))
                                    if (!req.isNull("error")) {
                                        put("error", req.optString("error", ""))
                                    }
                                }
                                providerOk = resolver.insert(resUri, values) != null
                                if (!providerOk) providerBlockedUntilMs = nowMs + 30_000L
                            } catch (_: Throwable) {
                                providerBlockedUntilMs = nowMs + 30_000L
                            }
                        }
                        if (!providerOk) {
                            postReplResultViaLoopback(body)
                        }
                        writeResponse(sock, 200, """{"ok":true}""")
                    }
                    path == "/ffi/has" && method == "POST" -> {
                        if (!isNativeLoaded) {
                            writeResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                            return
                        }
                        val req = JSONObject(body)
                        val libRef = req.optString("lib", "")
                        val symbol = req.optString("symbol", "")
                        val libPath = resolveLibraryPath(libRef)
                        if (libPath == null) {
                            val err = JSONObject().put("ok", false).put("error", "Library not found: $libRef").toString()
                            writeResponse(sock, 200, err)
                        } else {
                            val exists = nativeHasSymbol(libPath, symbol)
                            writeResponse(sock, 200, """{"ok":true,"value":$exists}""")
                        }
                    }
                    path == "/ffi/call" && method == "POST" -> {
                        if (!isNativeLoaded) {
                            writeResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                            return
                        }
                        val req = JSONObject(body)
                        val libRef = req.optString("lib", "")
                        val symbol = req.optString("symbol", "")
                        val retType = req.optString("retType", "i32")
                        val argTypesArr = req.optJSONArray("argTypes") ?: JSONArray()
                        val argsArr = req.optJSONArray("args") ?: JSONArray()

                        val libPath = resolveLibraryPath(libRef)
                        if (libPath == null) {
                            val err = JSONObject().put("ok", false).put("error", "Library not found: $libRef").toString()
                            writeResponse(sock, 200, err)
                            return
                        }

                        val argTypes = Array(argTypesArr.length()) { idx -> argTypesArr.optString(idx, "i32") }
                        val argValues = Array(argsArr.length()) { idx ->
                            val raw = argsArr.opt(idx)
                            if (raw == null || raw == JSONObject.NULL) "0" else raw.toString()
                        }

                        val resultJson = nativeCallSymbol(libPath, symbol, retType, argTypes, argValues)
                            ?: """{"ok":false,"error":"Native FFI returned null"}"""
                        writeResponse(sock, 200, resultJson)
                    }
                    path == "/ffi/ctl" && method == "POST" -> {
                        if (!isNativeLoaded) {
                            writeResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                            return
                        }
                        val req = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val op = req.optString("op", "").trim()
                        val payloadObj = req.optJSONObject("payload") ?: JSONObject()
                        if (op.isEmpty()) {
                            writeResponse(sock, 400, """{"ok":false,"error":"Missing control operation"}""")
                            return
                        }
                        val libRef = payloadObj.optString("lib", "")
                        if (libRef.isNotBlank()) {
                            val resolved = resolveLibraryPath(libRef)
                            if (resolved != null) {
                                payloadObj.put("lib", resolved)
                            }
                        }
                        val resultJson = nativeFfiControl(op, payloadObj.toString())
                            ?: """{"ok":false,"error":"Native FFI control returned null"}"""
                        writeResponse(sock, 200, resultJson)
                    }
                    else -> {
                        writeResponse(sock, 404, """{"ok":false,"error":"Not found"}""")
                    }
                }
            } catch (t: Throwable) {
                try {
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("error", t.message ?: t.javaClass.simpleName)
                    }.toString()
                    writeResponse(sock, 500, err)
                } catch (_: Throwable) {}
            }
        }
    }

    private fun resolveLibraryPath(libRef: String): String? {
        val trimmed = libRef.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("/")) return trimmed
        val matched = ConfigManager.dynamicLibraries.firstOrNull {
            val base = it.fileName.substringAfterLast('/')
            it.id == trimmed || it.name == trimmed || it.fileName == trimmed || base == trimmed
        }
        if (matched?.stagedPath != null) return matched.stagedPath
        // Allow bare system/app library SONAMEs (e.g. "libc.so", "libreactnative.so") to pass through
        if (!trimmed.contains("..") && !trimmed.contains('/')) return trimmed
        return null
    }

    private fun writeResponse(socket: Socket, status: Int, body: String) {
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

    private fun getLoopbackReplEndpoint(): Pair<Int, String>? {
        val xposed = replXposed ?: return null
        return try {
            val prefs = xposed.getRemotePreferences(RemoteIpcNames.REMOTE_REPL_GROUP)
            val p = prefs.getInt(RemoteIpcNames.KEY_REPL_PORT, 0)
            val tok = prefs.getString(RemoteIpcNames.KEY_REPL_TOKEN, "") ?: ""
            if (p in 1..65535 && tok.isNotEmpty()) Pair(p, tok) else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun pollReplViaLoopback(pkg: String): JSONArray {
        val endpoint = getLoopbackReplEndpoint() ?: return JSONArray()
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://127.0.0.1:${endpoint.first}/repl/poll?pkg=${Uri.encode(pkg)}")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 800
                readTimeout = 1200
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
            }
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                JSONObject(text).optJSONArray("commands") ?: JSONArray()
            } else {
                JSONArray()
            }
        } catch (_: Throwable) {
            JSONArray()
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun postReplResultViaLoopback(jsonBody: String) {
        val endpoint = getLoopbackReplEndpoint() ?: return
        var conn: HttpURLConnection? = null
        try {
            val url = URL("http://127.0.0.1:${endpoint.first}/repl/result")
            val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 800
                readTimeout = 1500
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            conn.responseCode
        } catch (_: Throwable) {
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    fun registerHookViaLoopback(pkg: String, xposed: XposedInterface?): Boolean {
        val xp = xposed ?: replXposed ?: return false
        val endpoint = try {
            val prefs = xp.getRemotePreferences(RemoteIpcNames.REMOTE_REPL_GROUP)
            val p = prefs.getInt(RemoteIpcNames.KEY_REPL_PORT, 0)
            val tok = prefs.getString(RemoteIpcNames.KEY_REPL_TOKEN, "") ?: ""
            if (p in 1..65535 && tok.isNotEmpty()) Pair(p, tok) else null
        } catch (_: Throwable) {
            null
        } ?: return false

        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://127.0.0.1:${endpoint.first}/register_hook")
            val bodyBytes = JSONObject().put("packageName", pkg).toString().toByteArray(Charsets.UTF_8)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 800
                readTimeout = 1200
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-XHermes-Repl-Token", endpoint.second)
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            conn.responseCode == 200
        } catch (_: Throwable) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }
}
