package com.andhook.app.core.mcp

import com.andhook.app.core.CoreException
import org.json.JSONArray
import org.json.JSONObject

/**
 * MCP JSON-RPC 2.0 dispatcher (DESIGN §5.7): initialize / notifications/initialized /
 * ping / tools/list / tools/call / resources/list / prompts/list. Stateless — no session id needed.
 */
class McpRouter(
    private val tools: McpTools,
    private val serverVersion: String = APP_VERSION,
    private val log: (String) -> Unit = {},
) {
    companion object {
        const val APP_VERSION = "0.2.17"
        const val PROTOCOL_PREFERRED = "2025-03-26"
        val SUPPORTED_PROTOCOLS = listOf("2025-03-26", "2025-06-18", "2024-11-05")
        const val SERVER_NAME = "andhook-mcp"
    }

    /**
     * Handles a raw JSON-RPC message (object or batch array). Returns the serialized response,
     * or null when the message only contains notifications.
     */
    fun handle(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return JsonRpc.parseError("empty request body").toString()
        val parsed: Any = try {
            if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
        } catch (t: Throwable) {
            return JsonRpc.parseError("invalid JSON: ${t.message}").toString()
        }
        return if (parsed is JSONArray) handleBatch(parsed) else {
            val resp = handleObject(parsed as JSONObject)
            resp?.toString()
        }
    }

    private fun handleBatch(arr: JSONArray): String? {
        if (arr.length() == 0) return JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "empty batch").toString()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o == null) {
                out.put(JsonRpc.error(null, JsonRpc.INVALID_REQUEST, "invalid batch element"))
                continue
            }
            handleObject(o)?.let { out.put(it) }
        }
        return if (out.length() == 0) null else out.toString()
    }

    fun handleObject(req: JSONObject): JSONObject? {
        val hasId = req.has("id") && !req.isNull("id")
        val id: Any? = if (hasId) req.opt("id") else null
        val method = req.optString("method", "")
        if (req.optString("jsonrpc") != "2.0" || method.isEmpty()) {
            if (!hasId && method.isEmpty()) return null // garbage notification: ignore per JSON-RPC
            return JsonRpc.error(id, JsonRpc.INVALID_REQUEST, "invalid JSON-RPC request: jsonrpc must be 2.0 and method is required")
        }
        // notifications never produce a response
        if (method.startsWith("notifications/")) return null
        if (!hasId && method !in setOf("initialize", "ping", "tools/list", "tools/call")) return null

        val params = req.optJSONObject("params") ?: JSONObject()
        return try {
            when (method) {
                "initialize" -> {
                    val requested = params.optString("protocolVersion", "")
                    val negotiated = if (requested in SUPPORTED_PROTOCOLS) requested else PROTOCOL_PREFERRED
                    JsonRpc.result(id, JSONObject().apply {
                        put("protocolVersion", negotiated)
                        put("capabilities", JSONObject().apply {
                            put("tools", JSONObject().put("listChanged", false))
                            put("resources", JSONObject().put("listChanged", false))
                            put("prompts", JSONObject())
                        })
                        put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", serverVersion))
                        put("instructions", "AndHook MCP：通过 tools/list 查看工具，用 app_list/app_get 发现应用，hook_*/script_*/extension_*/record_*/app_* 完成 Frida 注入与记录查询。")
                    })
                }
                "ping" -> JsonRpc.result(id, JSONObject())
                "tools/list" -> JsonRpc.result(id, JSONObject().put("tools", tools.listJson()))
                "resources/list" -> JsonRpc.result(id, JSONObject().put("resources", JSONArray()))
                "resources/templates/list" -> JsonRpc.result(id, JSONObject().put("resourceTemplates", JSONArray()))
                "prompts/list" -> JsonRpc.result(id, JSONObject().put("prompts", JSONArray()))
                "tools/call" -> handleToolCall(id, params)
                else -> JsonRpc.error(id, JsonRpc.METHOD_NOT_FOUND, "method not found: $method")
            }
        } catch (t: Throwable) {
            log("mcp router error method=$method: ${t.message}")
            JsonRpc.error(id, JsonRpc.INTERNAL_ERROR, t.message ?: "internal error")
        }
    }

    private fun handleToolCall(id: Any?, params: JSONObject): JSONObject {
        val name = params.optString("name", "")
        if (name.isEmpty()) return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "tools/call requires params.name")
        val tool = tools.find(name) ?: return JsonRpc.error(id, JsonRpc.INVALID_PARAMS, "unknown tool: $name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        val started = System.currentTimeMillis()
        val envelope: JSONObject = try {
            tools.invoke(name, args)
        } catch (e: ToolException) {
            failure(e.code, e.message ?: "invalid arguments", e.hint)
        } catch (e: CoreException) {
            failure(e.code, e.message ?: "operation failed", e.hint)
        } catch (t: Throwable) {
            failure("INTERNAL", t.message ?: "internal error", "")
        }
        val ok = envelope.optBoolean("ok", false)
        val ms = System.currentTimeMillis() - started
        log("mcp tool=$name ok=$ok ms=$ms")
        val text = envelope.toString()
        return JsonRpc.result(id, JSONObject().apply {
            put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            put("structuredContent", envelope)
            put("isError", !ok)
        })
    }

    private fun failure(code: String, message: String, hint: String): JSONObject = JSONObject().apply {
        put("ok", false)
        put("error", JSONObject().apply {
            put("code", code)
            put("message", message)
            if (hint.isNotBlank()) put("hint", hint)
        })
    }
}