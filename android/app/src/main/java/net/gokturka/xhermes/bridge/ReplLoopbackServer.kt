package net.gokturka.xhermes.bridge

import android.content.Context
import android.net.Uri
import android.util.Log
import net.gokturka.xhermes.SettingsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Authenticated `127.0.0.1`-only loopback HTTP broker for Live Hermes REPL & hook registration.
 *
 * When Android 11+ `AppsFilter` or Hide My Applist blocks target apps from reaching
 * `content://net.gokturka.xhermes.provider`, the module publishes this server's ephemeral
 * loopback port and 256-bit random token via LibXposed `RemotePreferences("xhermes_repl")`.
 * Only hooked target processes receive the token, and `127.0.0.1` is unreachable from the network.
 */
object ReplLoopbackServer {
    private const val TAG = "XHermesReplLoopback"
    private const val MAX_HEADER_BYTES = 16384
    private const val MAX_BODY_BYTES = 4 * 1024 * 1024

    private val lock = Any()

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    private var started = false

    @Volatile
    private var appContext: Context? = null

    val authToken: String = run {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }
    private val authTokenBytes: ByteArray = authToken.toByteArray(Charsets.UTF_8)

    fun ensureStarted(context: Context): Pair<Int, String>? {
        appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (started && port > 0) {
                return Pair(port, authToken)
            }
            return try {
                val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
                port = serverSocket.localPort
                started = true
                val pool = ThreadPoolExecutor(
                    2,
                    6,
                    30L,
                    TimeUnit.SECONDS,
                    ArrayBlockingQueue(32),
                    { r -> Thread(r, "XHermesReplWorker").apply { isDaemon = true } },
                    ThreadPoolExecutor.DiscardPolicy(),
                )
                thread(name = "XHermesReplAccept", isDaemon = true) {
                    try {
                        while (!serverSocket.isClosed) {
                            val client = serverSocket.accept()
                            pool.execute { handleClient(client) }
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Loopback accept loop ended: ${t.message}")
                    } finally {
                        synchronized(lock) {
                            started = false
                            port = 0
                        }
                        try { serverSocket.close() } catch (_: Throwable) {}
                        try { pool.shutdownNow() } catch (_: Throwable) {}
                    }
                }
                Log.i(TAG, "Loopback REPL broker listening on 127.0.0.1:$port")
                Pair(port, authToken)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to start loopback REPL broker: ${t.message}")
                null
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 3000
                val input = BufferedInputStream(sock.getInputStream())
                val headerBuf = ByteArrayOutputStream()
                var matched = 0
                while (headerBuf.size() < MAX_HEADER_BYTES) {
                    val b = input.read()
                    if (b == -1) return
                    headerBuf.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                    if (matched == 4) break
                }
                if (matched != 4) {
                    writeResponse(sock, 431, """{"ok":false,"error":"Headers too large"}""")
                    return
                }
                val headerText = headerBuf.toString("ISO-8859-1")
                val lines = headerText.split("\r\n")
                if (lines.isEmpty()) return
                val reqParts = lines[0].split(" ")
                if (reqParts.size < 2) return
                val method = reqParts[0].uppercase(Locale.ROOT)
                val fullTarget = reqParts[1]
                val qIdx = fullTarget.indexOf('?')
                val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
                val query = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""

                var contentLength = 0
                var providedToken = ""
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                    val value = line.substring(colon + 1).trim()
                    when (name) {
                        "content-length" -> contentLength = value.toIntOrNull() ?: 0
                        "x-xhermes-repl-token" -> providedToken = value
                    }
                }

                val providedBytes = providedToken.toByteArray(Charsets.UTF_8)
                if (!MessageDigest.isEqual(providedBytes, authTokenBytes)) {
                    writeResponse(sock, 403, """{"ok":false,"error":"Forbidden"}""")
                    return
                }
                if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                    writeResponse(sock, 413, """{"ok":false,"error":"Payload too large"}""")
                    return
                }

                val body = if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var offset = 0
                    while (offset < contentLength) {
                        val r = input.read(buf, offset, contentLength - offset)
                        if (r <= 0) break
                        offset += r
                    }
                    if (offset < contentLength) {
                        writeResponse(sock, 400, """{"ok":false,"error":"Truncated body"}""")
                        return
                    }
                    String(buf, 0, offset, Charsets.UTF_8)
                } else {
                    ""
                }

                when {
                    path == "/repl/poll" && method == "GET" -> {
                        val pkg = parseQueryParam(query, "pkg")
                        val cmds = if (pkg.isNotBlank()) SettingsProvider.ReplBroker.pollForPackage(pkg) else emptyList()
                        val arr = JSONArray()
                        for (c in cmds) {
                            arr.put(JSONObject().apply {
                                put("id", c.id)
                                put("code", c.code)
                            })
                        }
                        writeResponse(sock, 200, JSONObject().put("ok", true).put("commands", arr).toString())
                    }
                    path == "/repl/result" && method == "POST" -> {
                        val req = JSONObject(body)
                        val id = req.optString("id", "")
                        val ok = req.optBoolean("ok", false)
                        val value = req.optString("value", "")
                        val err = if (req.isNull("error")) null else req.optString("error", "")
                        val accepted = if (id.isNotBlank()) {
                            SettingsProvider.ReplBroker.complete(
                                id = id,
                                ok = ok,
                                value = value,
                                error = err,
                                callerPackages = emptySet(),
                                isPrivileged = true,
                            )
                        } else {
                            false
                        }
                        writeResponse(sock, 200, """{"ok":$accepted}""")
                    }
                    path == "/register_hook" && method == "POST" -> {
                        val req = JSONObject(body)
                        val pkg = req.optString("packageName", "").trim()
                        val ctx = appContext
                        if (pkg.isNotEmpty() && ctx != null) {
                            synchronized(SettingsProvider.HOOKED_LOCK) {
                                val prefs = ctx.getSharedPreferences("net.gokturka.xhermes_hooked", Context.MODE_PRIVATE)
                                val existing = prefs.getStringSet("hooked_packages", emptySet()) ?: emptySet()
                                val updated = HashSet(existing)
                                updated.add(pkg)
                                prefs.edit()
                                    .putStringSet("hooked_packages", updated)
                                    .putLong("ts_$pkg", System.currentTimeMillis())
                                    .putBoolean("module_active", true)
                                    .apply()
                            }
                        }
                        writeResponse(sock, 200, """{"ok":true}""")
                    }
                    else -> {
                        writeResponse(sock, 404, """{"ok":false,"error":"Not found"}""")
                    }
                }
            } catch (_: Throwable) {
                try {
                    writeResponse(sock, 500, """{"ok":false,"error":"Internal error"}""")
                } catch (_: Throwable) {}
            }
        }
    }

    private fun parseQueryParam(query: String, key: String): String {
        if (query.isEmpty()) return ""
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = Uri.decode(pair.substring(0, eq))
            if (k == key) return Uri.decode(pair.substring(eq + 1)).trim()
        }
        return ""
    }

    private fun writeResponse(sock: Socket, status: Int, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            431 -> "Request Header Fields Too Large"
            else -> "Internal Server Error"
        }
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(bodyBytes)
        out.flush()
    }
}
