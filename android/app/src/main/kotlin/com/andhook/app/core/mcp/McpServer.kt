package com.andhook.app.core.mcp

import com.andhook.app.core.CoreException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicLong

/**
 * Built-in Streamable-HTTP MCP server (DESIGN §5.1, §5.7) — raw [ServerSocket], zero dependencies.
 *
 *   POST /mcp    JSON-RPC 2.0 (initialize / tools/list / tools/call ...), Bearer auth
 *   GET  /health unauthenticated liveness probe
 *   DELETE /mcp  stateless session termination ack
 *
 * Binds 127.0.0.1 by default; LAN binding must be enabled explicitly in settings.
 * Request body limit: 1 MiB. Failed auth attempts are rate limited per IP.
 */
class McpServer(
    private val router: McpRouter,
    private val tokenProvider: () -> String,
    private val log: (String) -> Unit = {},
) {
    private val limiter = AuthRateLimiter()
    private val requests = AtomicLong(0L)
    private val authFailures = AtomicLong(0L)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile var port: Int = 0; private set
    @Volatile var lan: Boolean = false; private set
    @Volatile var startedAt: Long = 0L; private set

    val isRunning: Boolean get() = serverSocket?.let { !it.isClosed } == true
    val requestCount: Long get() = requests.get()
    val authFailureCount: Long get() = authFailures.get()

    @Synchronized
    fun start(port: Int, lan: Boolean) {
        stop()
        val host = if (lan) "0.0.0.0" else "127.0.0.1"
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName(host), port), 50)
        } catch (t: Throwable) {
            runCatching { ss.close() }
            throw CoreException("MCP_BIND_FAILED", "无法监听 $host:$port：${t.message}", "检查端口是否被占用，或关闭局域网访问")
        }
        serverSocket = ss
        this.port = ss.localPort
        this.lan = lan
        this.startedAt = System.currentTimeMillis()
        acceptThread = Thread({ acceptLoop(ss) }, "andhook-mcp-accept").apply { isDaemon = true; start() }
        log("MCP listening on $host:${this.port} (lan=$lan)")
    }

    @Synchronized
    fun stop() {
        val ss = serverSocket
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        if (ss != null) runCatching { ss.close() }
        if (ss != null) log("MCP stopped")
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = try {
                ss.accept()
            } catch (e: SocketException) {
                break
            } catch (t: Throwable) {
                if (ss.isClosed) break
                continue
            }
            Thread({ runCatching { handleConnection(sock) }.onFailure { log("MCP conn error: ${it.message}") } }, "andhook-mcp-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    // ---- HTTP layer -------------------------------------------------------------

    private class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
        val remoteIp: String,
    )

    private fun handleConnection(sock: Socket) {
        sock.use { s ->
            runCatching { s.soTimeout = 15_000 }
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()
            val req = try {
                readRequest(input, s.inetAddress?.hostAddress ?: "unknown")
            } catch (e: HttpError) {
                writeJson(output, e.status, errorJson(e.message ?: "bad request"))
                return
            } ?: return
            route(req, output)
            runCatching { output.flush() }
        }
    }

    private class HttpError(val status: Int, message: String) : RuntimeException(message)

    private fun readRequest(input: InputStream, remoteIp: String): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (headerBytes.size() < 64 * 1024) {
            val b = input.read()
            if (b < 0) return if (headerBytes.size() == 0) null else throw HttpError(400, "incomplete request")
            headerBytes.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        if (state != 4) throw HttpError(431, "request headers too large")
        val lines = headerBytes.toString(Charsets.UTF_8.name()).split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) throw HttpError(400, "empty request")
        val parts = lines[0].split(" ")
        if (parts.size < 3) throw HttpError(400, "malformed request line")
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx <= 0) continue
            headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
        }
        val te = headers["transfer-encoding"]?.lowercase() ?: ""
        val body: ByteArray = if (te.contains("chunked")) {
            readChunked(input)
        } else {
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            if (len < 0) throw HttpError(400, "invalid content-length")
            if (len > MAX_BODY) throw HttpError(413, "request body too large (limit $MAX_BODY bytes)")
            val buf = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = input.read(buf, off, len - off)
                if (n < 0) throw HttpError(400, "truncated request body")
                off += n
            }
            buf
        }
        return HttpRequest(method, path, headers, body, remoteIp)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readLine(input) ?: throw HttpError(400, "truncated chunked body")
            val size = line.substringBefore(';').trim().toIntOrNull(16) ?: throw HttpError(400, "invalid chunk size")
            if (size == 0) {
                // consume trailers until blank line
                while (true) {
                    val t = readLine(input) ?: break
                    if (t.isEmpty()) break
                }
                break
            }
            if (out.size() + size > MAX_BODY) throw HttpError(413, "request body too large (limit $MAX_BODY bytes)")
            var remaining = size
            val buf = ByteArray(8192)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n < 0) throw HttpError(400, "truncated chunk")
                out.write(buf, 0, n)
                remaining -= n
            }
            readLine(input) // trailing CRLF
        }
        return out.toByteArray()
    }

    private fun readLine(input: InputStream): String? {
        val b = ByteArrayOutputStream()
        var prev = -1
        while (b.size() < 8192) {
            val c = input.read()
            if (c < 0) return if (b.size() == 0) null else b.toString(Charsets.UTF_8.name())
            if (c == '\n'.code) {
                val s = b.toString(Charsets.UTF_8.name())
                return if (s.endsWith("\r")) s.dropLast(1) else s
            }
            b.write(c)
            prev = c
        }
        return b.toString(Charsets.UTF_8.name())
    }

    private fun route(req: HttpRequest, output: OutputStream) {
        when {
            req.method == "OPTIONS" -> {
                writeRaw(output, 204, "No Content", "text/plain", ByteArray(0), extraHeaders = "Allow: GET, POST, DELETE, OPTIONS\r\n")
            }
            req.method == "GET" && req.path == "/health" -> {
                writeJson(output, 200, JSONObject().apply {
                    put("ok", true)
                    put("name", McpRouter.SERVER_NAME)
                    put("version", McpRouter.APP_VERSION)
                    put("running", isRunning)
                    put("time", System.currentTimeMillis())
                })
            }
            req.path != "/mcp" -> writeJson(output, 404, errorJson("not found"))
            req.method == "GET" -> {
                // Server-initiated SSE stream is not offered; spec allows 405 here.
                writeRaw(output, 405, "Method Not Allowed", "application/json; charset=utf-8",
                    errorJson("SSE stream is not supported; use POST /mcp").toString().toByteArray(Charsets.UTF_8),
                    extraHeaders = "Allow: POST, DELETE, OPTIONS\r\n")
            }
            req.method == "DELETE" -> writeJson(output, 200, JSONObject().put("ok", true).put("closed", true))
            req.method != "POST" -> writeRaw(output, 405, "Method Not Allowed", "application/json; charset=utf-8",
                errorJson("method not allowed").toString().toByteArray(Charsets.UTF_8), extraHeaders = "Allow: POST, DELETE, OPTIONS\r\n")
            else -> handleMcpPost(req, output)
        }
    }

    private fun handleMcpPost(req: HttpRequest, output: OutputStream) {
        val ip = req.remoteIp
        if (limiter.isLimited(ip)) {
            log("MCP auth rate limited ip=$ip")
            writeJson(output, 429, errorJson("too many failed auth attempts, retry later"), extraHeaders = "Retry-After: 60\r\n")
            return
        }
        val presented = Auth.bearer(req.headers["authorization"])
        val expected = tokenProvider()
        if (!Auth.matches(presented, expected)) {
            limiter.recordFailure(ip)
            authFailures.incrementAndGet()
            log("MCP unauthorized request ip=$ip")
            writeJson(output, 401, errorJson("unauthorized: missing or invalid Bearer token"), extraHeaders = "WWW-Authenticate: Bearer realm=\"andhook-mcp\"\r\n")
            return
        }
        val body = req.body.toString(Charsets.UTF_8)
        val response: String? = try {
            router.handle(body)
        } catch (t: Throwable) {
            log("MCP router failure: ${t.message}")
            JsonRpc.error(null, JsonRpc.INTERNAL_ERROR, t.message ?: "internal error").toString()
        }
        requests.incrementAndGet()
        if (response == null) {
            writeRaw(output, 202, "Accepted", "application/json; charset=utf-8", ByteArray(0))
        } else {
            writeRaw(output, 200, "OK", "application/json; charset=utf-8", response.toByteArray(Charsets.UTF_8))
        }
    }

    private fun errorJson(message: String): JSONObject = JSONObject().put("ok", false).put("error", JSONObject().put("code", "HTTP_ERROR").put("message", message))

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject, extraHeaders: String = "") {
        writeRaw(output, status, reason(status), "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8), extraHeaders)
    }

    private fun writeRaw(output: OutputStream, status: Int, reason: String, contentType: String, body: ByteArray, extraHeaders: String = "") {
        val head = StringBuilder()
        head.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        head.append("Content-Type: ").append(contentType).append("\r\n")
        head.append("Content-Length: ").append(body.size).append("\r\n")
        head.append("Connection: close\r\n")
        head.append("Cache-Control: no-store\r\n")
        head.append(extraHeaders)
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"; 202 -> "Accepted"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; 429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"; 500 -> "Internal Server Error"
        else -> "Status"
    }

    companion object {
        const val MAX_BODY = 1024 * 1024
    }
}