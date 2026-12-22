package com.andhook.app.core.mcp

import com.andhook.app.core.CoreException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class McpProtocolTest {

    private val recorded = ArrayList<Pair<String, JSONObject>>()
    private var recordListTotal = 0
    private var throwOn: String? = null

    private fun fakeCall(method: String, args: JSONObject): Any? {
        recorded.add(method to JSONObject(args.toString()))
        if (method == throwOn) throw CoreException("SERVER_OFFLINE", "frida-server not connected", "先启动 server")
        return when (method) {
            "getStatus" -> mapOf("injectMode" to "external", "server" to mapOf("connected" to false))
            "getSettings" -> mapOf("injectMode" to "external")
            "setInjectMode" -> mapOf("ok" to true, "settings" to mapOf("injectMode" to args.optString("mode", "external")))
            "startServer" -> mapOf("ok" to true, "server" to mapOf("connected" to true))
            "appList" -> mapOf("apps" to listOf(
                mapOf("pkg" to "com.demo.one", "label" to "Demo One", "configured" to true, "enabled" to true),
                mapOf("pkg" to "com.other.two", "label" to "Other Two", "configured" to false, "enabled" to false),
                mapOf("pkg" to "org.demo.three", "label" to "Three", "configured" to true, "enabled" to false),
            ))
            "recordList" -> mapOf("items" to emptyList<Any>(), "total" to recordListTotal)
            "recordDelete", "recordClear", "stopServer", "appDetach" -> mapOf("ok" to true, "deleted" to 1)
            "hookGet" -> mapOf("pkg" to args.optString("pkg"), "hook" to mapOf("id" to "h1", "mode" to 0, "className" to "com.demo.A", "methodName" to "m", "params" to "", "resultValues" to "", "hookPoint" to "before", "enable" to true))
            "hookAdd" -> mapOf("ok" to true, "hook" to mapOf("id" to "hnew", "enable" to true))
            "recordExport" -> mapOf("ok" to true, "format" to args.optString("format"), "content" to "[]", "count" to 2)
            "diagRun" -> mapOf("ok" to true, "check" to args.optString("check"), "items" to emptyList<Any>())
            else -> mapOf("ok" to true, "echo" to args.optString("pkg"))
        }
    }

    private fun newTools(dir: File? = null): McpTools = McpTools(
        call = { m, a -> fakeCall(m, a) },
        info = { mapOf("version" to "0.2.0", "toolCount" to 53, "tokenFingerprint" to "abcdef012345", "running" to true) },
        exportDir = dir,
        clock = { 1700000000000L },
    )

    private fun newRouter(dir: File? = null): McpRouter = McpRouter(newTools(dir))

    private fun rpc(router: McpRouter, method: String, params: JSONObject? = null, id: Int = 1): JSONObject {
        val req = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method)
        if (params != null) req.put("params", params)
        return JSONObject(router.handle(req.toString())!!)
    }

    private fun callTool(router: McpRouter, name: String, args: JSONObject): JSONObject {
        val resp = rpc(router, "tools/call", JSONObject().put("name", name).put("arguments", args))
        return resp.getJSONObject("result")
    }

    // ---- protocol -------------------------------------------------------------

    @Test fun initializeNegotiatesProtocol() {
        val router = newRouter()
        val r = rpc(router, "initialize", JSONObject().put("protocolVersion", "2025-06-18").put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "t").put("version", "1"))).getJSONObject("result")
        assertEquals("2025-06-18", r.getString("protocolVersion"))
        assertEquals("andhook-mcp", r.getJSONObject("serverInfo").getString("name"))
        assertFalse(r.getJSONObject("capabilities").getJSONObject("tools").getBoolean("listChanged"))
        val r2 = rpc(router, "initialize", JSONObject().put("protocolVersion", "1999-01-01")).getJSONObject("result")
        assertEquals("2025-03-26", r2.getString("protocolVersion"))
    }

    @Test fun toolsListHas56ToolsWithSchemas() {
        val router = newRouter()
        val tools = rpc(router, "tools/list").getJSONObject("result").getJSONArray("tools")
        assertEquals(56, tools.length())
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }.toSet()
        for (expected in listOf(
            "server_status", "server_start", "server_stop", "embedded_status", "embedded_start", "embedded_stop",
            "device_info", "app_list", "app_get", "app_set_enabled", "app_set_auto_attach", "app_set_inject_timing", "app_attach", "app_detach",
            "app_relaunch", "app_pid", "script_list", "script_get", "script_import", "script_delete",
            "script_set_enabled", "script_reload", "script_check", "script_test_run", "script_status", "script_templates", "hook_list", "hook_get", "hook_add", "hook_update",
            "hook_delete", "hook_toggle", "hook_export_js", "extension_get", "extension_patch", "extension_options",
            "record_list", "record_get", "record_stats", "record_set_state", "record_delete", "record_clear", "log_list",
            "net_capture_start", "net_capture_stop", "net_list", "net_body", "config_export", "config_import",
            "record_export", "mcp_info", "diag_run",
            "log_sessions", "log_export", "log_delete", "log_session_delete",
        )) assertTrue("missing tool $expected", expected in names)
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            assertEquals("object", t.getJSONObject("inputSchema").getString("type"))
            assertTrue(t.getString("description").isNotBlank())
        }
    }

    @Test fun notificationsAndBatch() {
        val router = newRouter()
        val note = JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized")
        assertNull(router.handle(note.toString()))
        val batch = JSONArray().put(JSONObject().put("jsonrpc", "2.0").put("id", 7).put("method", "ping")).put(note)
        val resp = JSONArray(router.handle(batch.toString())!!)
        assertEquals(1, resp.length())
        assertEquals(7, resp.getJSONObject(0).getInt("id"))
        assertEquals("2.0", resp.getJSONObject(0).getString("jsonrpc"))
    }

    @Test fun parseAndMethodErrors() {
        val router = newRouter()
        val parse = JSONObject(router.handle("{not json")!!)
        assertEquals(-32700, parse.getJSONObject("error").getInt("code"))
        val unknown = rpc(router, "nope/method")
        assertEquals(-32601, unknown.getJSONObject("error").getInt("code"))
        val badTool = rpc(router, "tools/call", JSONObject().put("name", "no_such_tool").put("arguments", JSONObject()))
        assertEquals(-32602, badTool.getJSONObject("error").getInt("code"))
    }

    // ---- tools ----------------------------------------------------------------

    @Test fun toolCallSuccessEnvelopeAndStructuredContent() {
        val router = newRouter()
        val res = callTool(router, "app_list", JSONObject().put("onlyConfigured", true).put("limit", 1))
        assertFalse(res.getBoolean("isError"))
        val sc = res.getJSONObject("structuredContent")
        assertTrue(sc.getBoolean("ok"))
        val data = sc.getJSONObject("data")
        assertEquals(2, data.getInt("total"))
        assertEquals(1, data.getJSONArray("items").length())
        assertEquals("com.demo.one", data.getJSONArray("items").getJSONObject(0).getString("pkg"))
        assertTrue(data.getBoolean("hasMore"))
        val text = res.getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals(sc.toString(), text)
        // query filter
        val res2 = callTool(router, "app_list", JSONObject().put("query", "demo"))
        assertEquals(2, res2.getJSONObject("structuredContent").getJSONObject("data").getInt("total"))
        val res3 = callTool(router, "app_list", JSONObject().put("query", "org.demo"))
        assertEquals(1, res3.getJSONObject("structuredContent").getJSONObject("data").getInt("total"))
    }

    @Test fun missingRequiredArgumentIsToolError() {
        val router = newRouter()
        val res = callTool(router, "app_get", JSONObject())
        assertTrue(res.getBoolean("isError"))
        val err = res.getJSONObject("structuredContent").getJSONObject("error")
        assertEquals("INVALID_ARGUMENT", err.getString("code"))
        assertTrue(err.getString("message").contains("pkg"))
    }

    @Test fun wrongArgumentTypeIsToolError() {
        val router = newRouter()
        val res = callTool(router, "app_set_enabled", JSONObject().put("pkg", "com.demo.one").put("enabled", "yes"))
        assertTrue(res.getBoolean("isError"))
        assertEquals("INVALID_ARGUMENT", res.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
    }

    @Test fun coreExceptionBecomesErrorEnvelope() {
        val router = newRouter()
        throwOn = "appAttach"
        val res = callTool(router, "app_attach", JSONObject().put("pkg", "com.demo.one"))
        assertTrue(res.getBoolean("isError"))
        val err = res.getJSONObject("structuredContent").getJSONObject("error")
        assertEquals("SERVER_OFFLINE", err.getString("code"))
        assertEquals("frida-server not connected", err.getString("message"))
        assertTrue(err.getString("hint").isNotBlank())
    }

    @Test fun dangerousToolsRequireConfirm() {
        val router = newRouter()
        recorded.clear()
        val clear = callTool(router, "record_clear", JSONObject())
        assertTrue(clear.getBoolean("isError"))
        assertEquals("CONFIRM_REQUIRED", clear.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        assertTrue(recorded.none { it.first == "recordClear" })

        val ok = callTool(router, "record_clear", JSONObject().put("confirm", true))
        assertFalse(ok.getBoolean("isError"))
        assertTrue(recorded.any { it.first == "recordClear" })

        val del = callTool(router, "script_delete", JSONObject().put("pkg", "com.demo.one").put("name", "a.js"))
        assertEquals("CONFIRM_REQUIRED", del.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        val imp = callTool(router, "config_import", JSONObject().put("json", "{}").put("mode", "replace"))
        assertEquals("CONFIRM_REQUIRED", imp.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        val imp2 = callTool(router, "config_import", JSONObject().put("json", "{}").put("mode", "merge"))
        assertFalse(imp2.getBoolean("isError"))
    }

    @Test fun recordDeleteIsBounded() {
        val router = newRouter()
        recorded.clear()
        recordListTotal = 600
        val tooMany = callTool(router, "record_delete", JSONObject().put("pkg", "com.demo.one"))
        assertTrue(tooMany.getBoolean("isError"))
        assertEquals("TOO_MANY_AFFECTED", tooMany.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        assertTrue(recorded.none { it.first == "recordDelete" })

        recordListTotal = 3
        val ok = callTool(router, "record_delete", JSONObject().put("pkg", "com.demo.one").put("maxAffected", 10))
        assertFalse(ok.getBoolean("isError"))
        val del = recorded.last { it.first == "recordDelete" }.second
        assertEquals("com.demo.one", del.getString("pkg"))

        val ids = JSONArray()
        for (i in 1..501) ids.put(i)
        val tooManyIds = callTool(router, "record_delete", JSONObject().put("ids", ids))
        assertTrue(tooManyIds.getBoolean("isError"))
    }

    @Test fun recordSetStateMapsFieldToFacadeArg() {
        val router = newRouter()
        recorded.clear()
        val res = callTool(router, "record_set_state", JSONObject().put("ids", JSONArray(listOf(1, 2))).put("field", "read").put("value", true))
        assertFalse(res.getBoolean("isError"))
        val (m, a) = recorded.first { it.first == "recordSetState" }
        assertEquals("recordSetState", m)
        assertTrue(a.getBoolean("read"))
        val bad = callTool(router, "record_set_state", JSONObject().put("ids", JSONArray(listOf(1))).put("field", "nope").put("value", true))
        assertTrue(bad.getBoolean("isError"))
    }

    @Test fun hookAddAndExportMapArguments() {
        val router = newRouter()
        recorded.clear()
        val add = callTool(router, "hook_add", JSONObject().put("pkg", "com.demo.one").put("config", JSONObject().put("className", "com.demo.A").put("methodName", "m")))
        assertFalse(add.getBoolean("isError"))
        val (_, addArgs) = recorded.first { it.first == "hookAdd" }
        assertEquals("com.demo.A", addArgs.getJSONObject("hook").getString("className"))

        recorded.clear()
        val exp = callTool(router, "hook_export_js", JSONObject().put("pkg", "com.demo.one").put("id", "h1"))
        assertFalse(exp.getBoolean("isError"))
        val data = exp.getJSONObject("structuredContent").getJSONObject("data")
        assertTrue(data.getString("code").contains("com.demo.A"))
        assertEquals(1, data.getInt("hookCount"))
    }

    @Test fun netToolsDelegateToFacade() {
        val router = newRouter()
        recorded.clear()
        val start = callTool(router, "net_capture_start", JSONObject().put("pkg", "com.demo.one"))
        assertFalse(start.getBoolean("isError"))
        assertTrue(recorded.any { it.first == "netCaptureStart" })
        recorded.clear()
        val list = callTool(router, "net_list", JSONObject().put("sessionId", "com.demo.one").put("afterId", 5).put("limit", 10))
        assertFalse(list.getBoolean("isError"))
        val (_, args) = recorded.first { it.first == "netList" }
        assertEquals("com.demo.one", args.getString("pkg"))
        assertEquals(5L, args.getLong("afterId"))
        assertEquals(10, args.getInt("limit"))
        val body = callTool(router, "net_body", JSONObject().put("sessionId", "com.demo.one").put("id", 3).put("offset", 10).put("length", 20))
        assertFalse(body.getBoolean("isError"))
        val (_, bargs) = recorded.first { it.first == "netBody" }
        assertEquals(3L, bargs.getLong("id"))
        assertEquals(10, bargs.getInt("offset"))
        assertEquals(20, bargs.getInt("length"))
    }

    @Test fun logToolsDelegateAndGuardDangerousDeletes() {
        val router = newRouter()
        recorded.clear()
        val sessions = callTool(router, "log_sessions", JSONObject().put("pkg", "com.demo.one").put("limit", 20))
        assertFalse(sessions.getBoolean("isError"))
        val (_, sargs) = recorded.first { it.first == "logSessions" }
        assertEquals("com.demo.one", sargs.getString("pkg"))
        assertEquals(20, sargs.getInt("limit"))

        recorded.clear()
        val list = callTool(router, "log_list", JSONObject().put("pkg", "com.demo.one")
            .put("sessionId", 7).put("source", "engine").put("level", "warn").put("keyword", "boom").put("beforeId", 99))
        assertFalse(list.getBoolean("isError"))
        val (_, largs) = recorded.first { it.first == "logList" }
        assertEquals(7L, largs.getLong("sessionId"))
        assertEquals("engine", largs.getString("source"))
        assertEquals("warn", largs.getString("level"))
        assertEquals("boom", largs.getString("keyword"))
        assertEquals(99L, largs.getLong("beforeId"))

        recorded.clear()
        val exp = callTool(router, "log_export", JSONObject().put("pkg", "com.demo.one").put("sessionId", 7).put("format", "jsonl"))
        assertFalse(exp.getBoolean("isError"))
        val (_, eargs) = recorded.first { it.first == "logExport" }
        assertFalse(eargs.getBoolean("share"))

        recorded.clear()
        val deny = callTool(router, "log_delete", JSONObject().put("pkg", "com.demo.one"))
        assertTrue(deny.getBoolean("isError"))
        assertEquals("CONFIRM_REQUIRED", deny.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        assertTrue(recorded.isEmpty())

        val ok = callTool(router, "log_delete", JSONObject().put("pkg", "com.demo.one").put("confirm", true))
        assertFalse(ok.getBoolean("isError"))
        assertTrue(recorded.any { it.first == "logDelete" })

        recorded.clear()
        val deny2 = callTool(router, "log_session_delete", JSONObject().put("pkg", "com.demo.one").put("sessionId", 3))
        assertTrue(deny2.getBoolean("isError"))
        assertTrue(recorded.isEmpty())
        val ok2 = callTool(router, "log_session_delete", JSONObject().put("pkg", "com.demo.one").put("sessionId", 3).put("confirm", true))
        assertFalse(ok2.getBoolean("isError"))
        assertTrue(recorded.any { it.first == "logSessionDelete" })
    }

    @Test fun recordExportWritesFile() {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "andhook_mcp_export_test_${System.nanoTime()}")
        try {
            val router = newRouter(dir)
            val res = callTool(router, "record_export", JSONObject().put("pkg", "com.demo.one").put("format", "jsonl").put("limit", 10))
            assertFalse(res.getBoolean("isError"))
            val data = res.getJSONObject("structuredContent").getJSONObject("data")
            val f = File(data.getString("path"))
            assertTrue(f.exists())
            assertEquals("jsonl", data.getString("format"))
            assertEquals("[]", f.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun mcpInfoNeverExposesToken() {
        val router = newRouter()
        val res = callTool(router, "mcp_info", JSONObject())
        val sc = res.getJSONObject("structuredContent")
        assertFalse(res.getBoolean("isError"))
        assertFalse(sc.toString().contains("mcpToken"))
        assertEquals("abcdef012345", sc.getJSONObject("data").getString("tokenFingerprint"))
    }

    // ---- auth & rate limiter ------------------------------------------------------

    @Test fun tokenFormatAndConstantTimeMatch() {
        val token = Auth.newToken()
        assertEquals(48, token.length)
        assertTrue(Auth.isValidTokenFormat(token))
        assertTrue(Auth.matches(token, token))
        assertFalse(Auth.matches(token.dropLast(1) + (if (token.last() == 'a') "b" else "a"), token))
        assertFalse(Auth.matches(token + "x", token))
        assertFalse(Auth.matches(null, token))
        assertFalse(Auth.matches("", token))
        assertEquals(token, Auth.bearer("Bearer $token"))
        assertEquals(token, Auth.bearer("bearer   $token "))
        assertNull(Auth.bearer("Basic abc"))
        assertNull(Auth.bearer(null))
        assertNull(Auth.bearer("Bearer "))
        assertEquals(12, Auth.fingerprint(token).length)
        assertEquals("", Auth.fingerprint(""))
    }

    @Test fun rateLimiterWindow() {
        var now = 1_000_000L
        val limiter = AuthRateLimiter(maxFailures = 3, windowMs = 60_000L, clock = { now })
        val ip = "127.0.0.1"
        for (i in 1..2) { limiter.recordFailure(ip); assertFalse(limiter.isLimited(ip)) }
        limiter.recordFailure(ip)
        assertTrue(limiter.isLimited(ip))
        assertFalse(limiter.isLimited("10.0.0.2"))
        now += 60_001L
        assertFalse(limiter.isLimited(ip))
        limiter.recordFailure(ip)
        limiter.reset(ip)
        assertFalse(limiter.isLimited(ip))
    }

    // ---- HTTP server -------------------------------------------------------------

    private data class Resp(val status: Int, val headers: String, val body: String)

    private fun http(port: Int, method: String, path: String, headers: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0)): Resp {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 2000)
            s.soTimeout = 5000
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\n")
            for ((k, v) in headers) sb.append("$k: $v\r\n")
            if (body.isNotEmpty() || method == "POST") sb.append("Content-Length: ${body.size}\r\n")
            sb.append("\r\n")
            s.getOutputStream().write(sb.toString().toByteArray(Charsets.US_ASCII))
            if (body.isNotEmpty()) s.getOutputStream().write(body)
            s.getOutputStream().flush()
            val all = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            val idx = all.indexOf("\r\n\r\n")
            assertTrue("malformed HTTP response: $all", idx > 0)
            val head = all.substring(0, idx)
            val status = head.lineSequence().first().split(" ")[1].toInt()
            val bodyText = all.substring(idx + 4)
            return Resp(status, head, bodyText)
        }
    }

    private fun postMcp(port: Int, token: String?, json: String): Resp {
        val headers = HashMap<String, String>()
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "application/json, text/event-stream"
        if (token != null) headers["Authorization"] = "Bearer $token"
        return http(port, "POST", "/mcp", headers, json.toByteArray(Charsets.UTF_8))
    }

    @Test fun httpServerEndToEnd() {
        val token = Auth.newToken()
        val router = newRouter()
        val server = McpServer(router, { token })
        server.start(0, false)
        try {
            assertTrue(server.isRunning)
            val port = server.port
            assertTrue(port > 0)

            val health = http(port, "GET", "/health")
            assertEquals(200, health.status)
            assertTrue(health.body.contains("andhook-mcp"))

            assertEquals(404, http(port, "GET", "/nope").status)
            assertEquals(405, http(port, "GET", "/mcp").status)
            assertEquals(200, http(port, "DELETE", "/mcp").status)
            assertEquals(204, http(port, "OPTIONS", "/mcp").status)

            // no / wrong token
            assertEquals(401, postMcp(port, null, "{}").status)
            assertEquals(401, postMcp(port, "deadbeef", "{}").status)
            assertEquals(2, server.authFailureCount)

            val init = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""
            val r = postMcp(port, token, init)
            assertEquals(200, r.status)
            assertTrue(r.headers.contains("application/json"))
            assertEquals("2025-03-26", JSONObject(r.body).getJSONObject("result").getString("protocolVersion"))

            // notification → 202 with empty body
            val note = postMcp(port, token, """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
            assertEquals(202, note.status)
            assertEquals("", note.body)

            val call = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"extension_get","arguments":{"pkg":"com.demo.one"}}}"""
            val c = postMcp(port, token, call)
            assertEquals(200, c.status)
            val cj = JSONObject(c.body)
            assertFalse(cj.getJSONObject("result").getBoolean("isError"))
            assertEquals("com.demo.one", cj.getJSONObject("result").getJSONObject("structuredContent").getJSONObject("data").getString("echo"))

            // chunked body
            val chunkBody = init.toByteArray(Charsets.UTF_8)
            val half = chunkBody.size / 2
            val chunked = ByteArrayOutputStream().apply {
                write("${Integer.toHexString(half)}\r\n".toByteArray()); write(chunkBody, 0, half); write("\r\n".toByteArray())
                write("${Integer.toHexString(chunkBody.size - half)}\r\n".toByteArray()); write(chunkBody, half, chunkBody.size - half); write("\r\n".toByteArray())
                write("0\r\n\r\n".toByteArray())
            }.toByteArray()
            val ch = http(port, "POST", "/mcp", mapOf("Authorization" to "Bearer $token", "Transfer-Encoding" to "chunked"), chunked)
            assertEquals(200, ch.status)
            assertEquals("2025-03-26", JSONObject(ch.body).getJSONObject("result").getString("protocolVersion"))

            // too large → 413 (header check only)
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 2000); s.soTimeout = 5000
                s.getOutputStream().write("POST /mcp HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer $token\r\nContent-Length: ${McpServer.MAX_BODY + 10}\r\n\r\n".toByteArray())
                s.getOutputStream().flush()
                val line = s.getInputStream().readBytes().toString(Charsets.UTF_8).lineSequence().first()
                assertTrue(line.contains("413"))
            }

            assertTrue(server.requestCount >= 4)
        } finally {
            server.stop()
        }
        assertFalse(server.isRunning)

        // rate limit: fresh server, 10 bad attempts → 429 even with the right token
        val server2 = McpServer(newRouter(), { token })
        server2.start(0, false)
        try {
            val port = server2.port
            var saw429 = false
            for (i in 1..11) {
                val st = postMcp(port, "wrong$i", "{}").status
                if (i <= 10) assertEquals(401, st) else { assertEquals(429, st); saw429 = true }
            }
            assertTrue(saw429)
            val blocked = postMcp(port, token, """{"jsonrpc":"2.0","id":1,"method":"ping"}""")
            assertEquals(429, blocked.status)
            val body = JSONObject(blocked.body)
            assertFalse(body.getBoolean("ok"))
        } finally {
            server2.stop()
        }
    }

    @Test fun bindFailureIsReportedAsCoreException() {
        val server = McpServer(newRouter(), { "x".repeat(48) })
        server.start(0, false)
        try {
            val other = McpServer(newRouter(), { "x".repeat(48) })
            try {
                other.start(server.port, false)
                throw AssertionError("expected bind failure")
            } catch (e: CoreException) {
                assertEquals("MCP_BIND_FAILED", e.code)
            }
        } finally {
            server.stop()
        }
    }
}