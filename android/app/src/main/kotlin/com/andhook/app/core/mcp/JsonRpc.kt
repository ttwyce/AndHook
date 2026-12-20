package com.andhook.app.core.mcp

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/** JSON-RPC 2.0 constants and small builders (MCP uses JSON-RPC 2.0 over HTTP). */
object JsonRpc {
    const val VERSION = "2.0"
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    fun result(id: Any?, result: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", VERSION)
        put("id", id ?: JSONObject.NULL)
        put("result", result)
    }

    fun error(id: Any?, code: Int, message: String, data: Any? = null): JSONObject = JSONObject().apply {
        put("jsonrpc", VERSION)
        put("id", id ?: JSONObject.NULL)
        put("error", JSONObject().apply {
            put("code", code)
            put("message", message)
            if (data != null) put("data", data)
        })
    }

    fun parseError(message: String): JSONObject = error(null, PARSE_ERROR, message)
}

/** Bearer-token verification (constant time), token fingerprint and per-IP failure rate limiting. */
object Auth {
    private val random = SecureRandom()

    fun newToken(bytes: Int = 24): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    fun isValidTokenFormat(token: String): Boolean = token.length == 48 && token.all { it in '0'..'9' || it in 'a'..'f' }

    /** Constant-time comparison of the presented token against the expected one. */
    fun matches(presented: String?, expected: String): Boolean {
        if (presented == null || expected.isEmpty()) return false
        val a = presented.toByteArray(Charsets.UTF_8)
        val b = expected.toByteArray(Charsets.UTF_8)
        if (a.size != b.size) {
            // still compare a dummy to keep timing flat
            var acc = 0
            for (i in b.indices) acc = acc or b[i].toInt()
            return false
        }
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    /** Extracts the token from an `Authorization: Bearer <token>` header. */
    fun bearer(header: String?): String? {
        if (header == null) return null
        val h = header.trim()
        if (h.length < 7) return null
        if (!h.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) return null
        val token = h.substring(7).trim()
        return token.ifEmpty { null }
    }

    /** Short SHA-256 fingerprint (12 hex chars) — safe to show in UI / MCP; never the plaintext token. */
    fun fingerprint(token: String): String {
        if (token.isEmpty()) return ""
        val md = MessageDigest.getInstance("SHA-256")
        val d = md.digest(token.toByteArray(Charsets.UTF_8))
        return d.take(6).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Sliding-window failure limiter: after [maxFailures] failed auth attempts from one IP
 * within [windowMs], further attempts from that IP are rejected with 429 until the window expires.
 */
class AuthRateLimiter(
    private val maxFailures: Int = 10,
    private val windowMs: Long = 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val failures = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun isLimited(ip: String): Boolean {
        val q = failures[ip] ?: return false
        val now = clock()
        while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst()
        if (q.isEmpty()) {
            failures.remove(ip)
            return false
        }
        return q.size >= maxFailures
    }

    @Synchronized
    fun recordFailure(ip: String) {
        val now = clock()
        val q = failures.getOrPut(ip) { ArrayDeque() }
        q.addLast(now)
        // hard cap memory per IP
        while (q.size > maxFailures * 2) q.removeFirst()
    }

    @Synchronized
    fun reset(ip: String) {
        failures.remove(ip)
    }
}