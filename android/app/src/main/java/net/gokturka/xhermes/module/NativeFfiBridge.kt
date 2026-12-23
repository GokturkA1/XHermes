package net.gokturka.xhermes.module

import android.content.ContentResolver
import io.github.libxposed.api.XposedInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
        TargetReplClient.configure(resolver, packageName, xposed)
        if (!serverStarted) {
            startLoopbackServer()
        }
    }

    fun registerHookViaLoopback(pkg: String, xposed: XposedInterface?): Boolean =
        TargetReplClient.registerHookViaLoopback(pkg, xposed)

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
                            try { LoopbackHttpCodec.writeJsonResponse(client, 503, """{"ok":false,"error":"Server busy"}""") } catch (_: Throwable) {}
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

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 5000
                val input = BufferedInputStream(sock.getInputStream())
                val req = when (val parsed = LoopbackHttpCodec.readRequest(input, authKeyBytes)) {
                    is LoopbackHttpCodec.ParseResult.Eof -> return
                    is LoopbackHttpCodec.ParseResult.Error -> {
                        LoopbackHttpCodec.writeJsonResponse(sock, parsed.status, parsed.body)
                        return
                    }
                    is LoopbackHttpCodec.ParseResult.Ok -> parsed.request
                }
                dispatchRequest(sock, req)
            } catch (t: Throwable) {
                try {
                    val err = JSONObject().apply {
                        put("ok", false)
                        put("error", t.message ?: t.javaClass.simpleName)
                    }.toString()
                    LoopbackHttpCodec.writeJsonResponse(sock, 500, err)
                } catch (_: Throwable) {}
            }
        }
    }

    private fun dispatchRequest(sock: Socket, req: LoopbackHttpCodec.HttpRequest) {
        val path = req.path
        val method = req.method
        val body = req.body

        when {
            path == "/ffi/health" -> {
                LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":true,"loaded":$isNativeLoaded}""")
            }
            path == "/ffi/events" && method == "POST" -> {
                val payload = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                val afterId = payload.optLong("afterId", 0L)
                LoopbackHttpCodec.writeJsonResponse(sock, 200, drainEventsJson(afterId))
            }
            path == "/ffi/emit" && method == "POST" -> {
                val payload = JSONObject(body)
                emitEvent(payload.optString("topic", ""), payload.optString("payload", ""))
                LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":true}""")
            }
            path == "/repl/poll" && method == "GET" -> {
                val resp = JSONObject().apply {
                    put("ok", true)
                    put("commands", TargetReplClient.pollCommands())
                }.toString()
                LoopbackHttpCodec.writeJsonResponse(sock, 200, resp)
            }
            path == "/repl/result" && method == "POST" -> {
                val payload = JSONObject(body)
                TargetReplClient.postResult(payload, body)
                LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":true}""")
            }
            path == "/ffi/has" && method == "POST" -> {
                if (!isNativeLoaded) {
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                    return
                }
                val payload = JSONObject(body)
                val libRef = payload.optString("lib", "")
                val symbol = payload.optString("symbol", "")
                val libPath = resolveLibraryPath(libRef)
                if (libPath == null) {
                    val err = JSONObject().put("ok", false).put("error", "Library not found: $libRef").toString()
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, err)
                } else {
                    val exists = nativeHasSymbol(libPath, symbol)
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":true,"value":$exists}""")
                }
            }
            path == "/ffi/call" && method == "POST" -> {
                if (!isNativeLoaded) {
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                    return
                }
                val payload = JSONObject(body)
                val libRef = payload.optString("lib", "")
                val symbol = payload.optString("symbol", "")
                val retType = payload.optString("retType", "i32")
                val argTypesArr = payload.optJSONArray("argTypes") ?: JSONArray()
                val argsArr = payload.optJSONArray("args") ?: JSONArray()

                val libPath = resolveLibraryPath(libRef)
                if (libPath == null) {
                    val err = JSONObject().put("ok", false).put("error", "Library not found: $libRef").toString()
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, err)
                    return
                }

                val argTypes = Array(argTypesArr.length()) { idx -> argTypesArr.optString(idx, "i32") }
                val argValues = Array(argsArr.length()) { idx ->
                    val raw = argsArr.opt(idx)
                    if (raw == null || raw == JSONObject.NULL) "0" else raw.toString()
                }

                val resultJson = nativeCallSymbol(libPath, symbol, retType, argTypes, argValues)
                    ?: """{"ok":false,"error":"Native FFI returned null"}"""
                LoopbackHttpCodec.writeJsonResponse(sock, 200, resultJson)
            }
            path == "/ffi/ctl" && method == "POST" -> {
                if (!isNativeLoaded) {
                    LoopbackHttpCodec.writeJsonResponse(sock, 200, """{"ok":false,"error":"Native FFI library not loaded"}""")
                    return
                }
                val payload = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                val op = payload.optString("op", "").trim()
                val payloadObj = payload.optJSONObject("payload") ?: JSONObject()
                if (op.isEmpty()) {
                    LoopbackHttpCodec.writeJsonResponse(sock, 400, """{"ok":false,"error":"Missing control operation"}""")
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
                LoopbackHttpCodec.writeJsonResponse(sock, 200, resultJson)
            }
            else -> {
                LoopbackHttpCodec.writeJsonResponse(sock, 404, """{"ok":false,"error":"Not found"}""")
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
}
