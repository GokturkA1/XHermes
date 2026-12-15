package com.xhermes.module

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.ArrayDeque
import kotlin.concurrent.thread

object NativeFfiBridge {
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

    private data class FallbackEvent(val id: Long, val ts: Long, val topic: String, val payload: String)
    private val fallbackEventsLock = Any()
    private val fallbackEvents = ArrayDeque<FallbackEvent>(256)
    private var nextFallbackEventId = 1L

    val authKey: String = run {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }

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
    ): String

    @JvmStatic
    external fun nativeEmitEvent(topic: String, payload: String)

    @JvmStatic
    external fun nativeDrainEvents(afterId: Long): String

    @JvmStatic
    external fun nativeInstallJsi(runtimePtr: Long): Boolean

    fun installJsiOnRuntime(runtimePtr: Long): Boolean {
        if (!isNativeLoaded || runtimePtr == 0L) return false
        return try {
            val ok = nativeInstallJsi(runtimePtr)
            if (ok) {
                isJsiInstalled = true
                XLog.i("NativeFfiBridge: Synchronous JSI HostFunctions installed (ptr=0x${runtimePtr.toString(16)}).")
            }
            ok
        } catch (t: Throwable) {
            XLog.w("NativeFfiBridge: nativeInstallJsi failed (loopback fallback active): ${t.message}")
            false
        }
    }

    @Synchronized
    fun configureRepl(resolver: ContentResolver, packageName: String) {
        replResolver = resolver
        replPackageName = packageName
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
                return nativeDrainEvents(afterId)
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
        try {
            val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            port = serverSocket.localPort
            serverStarted = true
            XLog.i("NativeFfiBridge: Loopback FFI server listening on 127.0.0.1:$port")

            val workerPool = java.util.concurrent.Executors.newFixedThreadPool(8) { r ->
                Thread(r, "XHermes-FFI-Worker").apply { isDaemon = true }
            }
            thread(isDaemon = true, name = "XHermes-FFI-Loopback") {
                while (!serverSocket.isClosed) {
                    try {
                        val client = serverSocket.accept()
                        workerPool.execute {
                            handleClient(client)
                        }
                    } catch (t: Throwable) {
                        if (!serverSocket.isClosed) {
                            XLog.w("NativeFfiBridge accept error: ${t.message}")
                        }
                    }
                }
                workerPool.shutdownNow()
            }
        } catch (t: Throwable) {
            XLog.e("NativeFfiBridge: Failed to start loopback server", t)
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
                    if (state == 4 || headerBytes.size() > 16384) break
                }

                val headerText = headerBytes.toString("UTF-8")
                val lines = headerText.split("\r\n")
                if (lines.isEmpty()) return

                val requestLine = lines[0].split(" ")
                val method = requestLine.getOrNull(0) ?: return
                val path = requestLine.getOrNull(1) ?: "/"

                val headers = mutableMapOf<String, String>()
                for (i in 1 until lines.size) {
                    val idx = lines[i].indexOf(':')
                    if (idx > 0) {
                        headers[lines[i].substring(0, idx).trim().lowercase()] =
                            lines[i].substring(idx + 1).trim()
                    }
                }

                if (method == "OPTIONS") {
                    writeResponse(sock, 204, "")
                    return
                }

                val providedKey = headers["x-xhermes-key"] ?: ""
                if (providedKey != authKey) {
                    writeResponse(sock, 401, """{"ok":false,"error":"Unauthorized"}""")
                    return
                }

                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val body = if (contentLength > 0 && contentLength <= 2 * 1024 * 1024) {
                    val buf = ByteArray(contentLength)
                    var offset = 0
                    while (offset < contentLength) {
                        val read = input.read(buf, offset, contentLength - offset)
                        if (read == -1) break
                        offset += read
                    }
                    String(buf, 0, offset, Charsets.UTF_8)
                } else {
                    ""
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
                        val cmdsArr = JSONArray()
                        if (resolver != null && pkg.isNotBlank()) {
                            try {
                                val pollUri = Uri.parse("content://com.xhermes.provider/repl/poll?pkg=${Uri.encode(pkg)}")
                                resolver.query(pollUri, null, null, null, null)?.use { c ->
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
                            } catch (_: Throwable) {}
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
                        if (resolver != null) {
                            try {
                                val resUri = Uri.parse("content://com.xhermes.provider/repl/result")
                                val values = ContentValues().apply {
                                    put("id", req.optString("id", ""))
                                    put("ok", req.optBoolean("ok", false))
                                    put("value", req.optString("value", ""))
                                    if (!req.isNull("error")) {
                                        put("error", req.optString("error", ""))
                                    }
                                }
                                resolver.insert(resUri, values)
                            } catch (_: Throwable) {}
                        }
                        writeResponse(sock, 200, """{"ok":true}""")
                    }
                    path == "/ffi/has" && method == "POST" -> {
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
        if (libRef.isBlank()) return null
        if (libRef.startsWith("/")) return libRef
        val matched = ConfigManager.dynamicLibraries.firstOrNull {
            val base = it.fileName.substringAfterLast('/')
            it.id == libRef || it.name == libRef || it.fileName == libRef || base == libRef
        }
        return matched?.stagedPath
    }

    private fun writeResponse(socket: Socket, status: Int, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Content-Type, X-XHermes-Key\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }
}
