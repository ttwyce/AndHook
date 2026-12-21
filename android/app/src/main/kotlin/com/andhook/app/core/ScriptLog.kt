package com.andhook.app.core

import com.andhook.app.core.model.Record
import org.json.JSONObject
import java.util.Base64

/**
 * Maps raw frida script messages (`console.log`, `send(payload)`, runtime errors)
 * to engine log lines, [Record] rows and network capture hints (DESIGN §3.7, §7.1).
 *
 * Pure function — unit tested by ScriptLogTest.
 */
object ScriptLog {
    data class LogDraft(val level: String, val message: String)

    data class Parsed(val record: Record? = null, val log: LogDraft? = null, val net: JSONObject? = null)

    private val RECORD_KEYS = setOf("type", "subType", "className", "methodName", "fieldName", "params", "result", "stack")

    fun parse(raw: String, data: ByteArray? = null): Parsed {
        val obj = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            val text = raw.trim()
            return Parsed(record = Record(type = "LOG", result = text), log = LogDraft("info", text))
        }
        return when (obj.optString("type", "")) {
            "log" -> parseConsoleLog(obj)
            "error" -> parseRuntimeError(obj)
            "send" -> parseSend(obj.opt("payload"), data)
            else -> parseSendObject(obj, data)
        }
    }

    private fun parseConsoleLog(obj: JSONObject): Parsed {
        val level = normalizeLevel(obj.optString("level", "info"))
        val payload = obj.opt("payload")
        val text = if (payload is String) payload else payloadText(payload)
        return Parsed(log = LogDraft(level, text))
    }

    private fun parseRuntimeError(obj: JSONObject): Parsed {
        val desc = obj.optString("description", "script error")
        val stack = obj.optString("stack", "")
        val extra = JSONObject()
        if (obj.has("fileName")) extra.put("fileName", obj.optString("fileName"))
        if (obj.has("lineNumber")) extra.put("lineNumber", obj.optInt("lineNumber"))
        if (obj.has("columnNumber")) extra.put("columnNumber", obj.optInt("columnNumber"))
        val rec = Record(
            type = "ERROR",
            subType = "script",
            result = desc,
            stack = stack,
            extra = if (extra.length() > 0) extra.toString() else "",
        )
        val logText = if (stack.isNotBlank()) "$desc (${stack.lineSequence().firstOrNull()?.trim() ?: ""})" else desc
        return Parsed(record = rec, log = LogDraft("error", logText))
    }

    private fun parseSend(payload: Any?, data: ByteArray?): Parsed = when (payload) {
        null, JSONObject.NULL -> Parsed(record = Record(type = "SEND", result = ""))
        is JSONObject -> parseSendObject(payload, data)
        is String -> Parsed(
            record = Record(type = "LOG", subType = "send", result = payload),
            log = LogDraft("info", payload),
        )
        else -> Parsed(record = Record(type = "SEND", result = payload.toString()))
    }

    private fun parseSendObject(obj: JSONObject, data: ByteArray?): Parsed {
        val rawType = obj.optString("type", "SEND").trim().ifBlank { "SEND" }
        if (rawType.equals("__AH_READY", ignoreCase = true)) return parseReadyProbe(obj)
        if (rawType.equals("EXT_STATUS", ignoreCase = true)) return parseExtensionStatus(obj)
        val type = rawType.uppercase()
        if (type == "NET") return Parsed(net = obj)

        val extra = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in RECORD_KEYS) extra.put(k, obj.opt(k))
        }
        if (data != null && data.isNotEmpty()) {
            extra.put("dataBase64", Base64.getEncoder().encodeToString(data))
        }
        val rec = Record(
            type = type,
            subType = obj.optString("subType", ""),
            className = obj.optString("className", ""),
            methodName = obj.optString("methodName", ""),
            fieldName = obj.optString("fieldName", ""),
            params = valueText(obj.opt("params")),
            result = valueText(obj.opt("result")),
            stack = obj.optString("stack", ""),
            extra = if (extra.length() > 0) extra.toString() else "",
        )
        val log = if (type == "LOG") {
            val message = when {
                obj.has("message") -> valueText(obj.opt("message"))
                obj.has("payload") -> payloadText(obj.opt("payload"))
                else -> rec.result.ifBlank { obj.optString("desc", "") }
            }
            LogDraft(normalizeLevel(obj.optString("level", "info")), message)
        } else null
        return Parsed(record = rec, log = log)
    }

    /** Internal readiness probe emitted by the prelude and generated Hook script. */
    private fun parseReadyProbe(obj: JSONObject): Parsed {
        val stage = obj.optString("stage", "script").ifBlank { "script" }
        val ok = obj.optBoolean("ok", true)
        val detail = valueText(obj.opt("detail")).ifBlank { if (ok) "ok" else "failed" }
        val text = "[AndHook] $stage: $detail"
        val log = LogDraft(if (ok) "info" else "error", text)
        val rec = if (ok) null else Record(type = "ERROR", subType = "ready", result = detail)
        return Parsed(record = rec, log = log)
    }

    /** Final installation report sent by the extensions script. */
    private fun parseExtensionStatus(obj: JSONObject): Parsed {
        val ok = obj.optBoolean("ok", false)
        val detail = valueText(obj.opt("result")).ifBlank { if (ok) "扩展 Hook 已安装" else "扩展 Hook 安装失败" }
        val rec = Record(type = "EXT_STATUS", subType = if (ok) "success" else "failed", result = detail)
        val log = LogDraft(if (ok) "info" else "error", "[AndHook] extensions: $detail")
        return Parsed(record = rec, log = log)
    }

    private fun normalizeLevel(level: String): String = when (level.lowercase()) {
        "error", "fatal", "exception" -> "error"
        "warn", "warning" -> "warn"
        else -> "info"
    }

    private fun payloadText(payload: Any?): String = when (payload) {
        null, JSONObject.NULL -> ""
        is String -> payload
        is org.json.JSONArray -> payload.toString()
        else -> payload.toString()
    }

    private fun valueText(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v
        is JSONObject, is org.json.JSONArray -> v.toString()
        else -> v.toString()
    }
}