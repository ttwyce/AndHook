package com.andhook.app.core.frida

import com.andhook.app.core.model.Record
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure helper that turns a Frida session detach / watcher process-gone event into
 * a detailed CRASH or EXIT record. There is deliberately no fuse/circuit-breaker
 * side effect here: hooking targets (especially anti-debug / hardened apps) crash
 * regularly, so the only thing we keep is an accurate audit trail.
 */
object SessionExit {
    const val TYPE_CRASH = "CRASH"
    const val TYPE_EXIT = "EXIT"

    const val SOURCE_FRIDA_DETACH = "frida_detach"
    const val SOURCE_WATCHER_PROCESS_GONE = "watcher_process_gone"
    const val SOURCE_WATCHER_SESSION_DEAD = "watcher_session_dead"

    private const val MAX_SUMMARY_CHARS = 2_000
    private const val MAX_REPORT_CHARS = 16_000
    private const val MAX_PARAM_CHARS = 4_000
    private const val MAX_LOGCAT_CHARS = 8_000
    private const val MAX_LAST_ERROR_CHARS = 2_000
    private const val MAX_SCRIPT_FIELD_CHARS = 600

    /** FridaSessionDetachReason values from frida-core 17.x. */
    const val REASON_APPLICATION_REQUESTED = 1
    const val REASON_PROCESS_REPLACED = 2
    const val REASON_PROCESS_TERMINATED = 3
    const val REASON_CONNECTION_TERMINATED = 4
    const val REASON_DEVICE_LOST = 5

    data class CrashInfo(
        val summary: String = "",
        val report: String = "",
        val pid: Int = 0,
        val processName: String = "",
        val parameters: JSONObject = JSONObject(),
    )

    data class ScriptSnapshot(
        val name: String,
        val loadedAt: Long,
        val ageMs: Long,
        val lastError: String = "",
        val lastLogLevel: String = "",
        val lastLogMessage: String = "",
    )

    data class ExitDetails(
        val type: String,
        val reasonName: String,
        val summary: String,
        val crash: CrashInfo,
        val isCrash: Boolean,
        val record: Record,
    )

    fun detachReasonName(reason: Int): String = when (reason) {
        REASON_APPLICATION_REQUESTED -> "application_requested"
        REASON_PROCESS_REPLACED -> "process_replaced"
        REASON_PROCESS_TERMINATED -> "process_terminated"
        REASON_CONNECTION_TERMINATED -> "connection_terminated"
        REASON_DEVICE_LOST -> "device_lost"
        else -> "unknown($reason)"
    }

    fun isCrashDetach(reason: Int, summary: String): Boolean =
        reason == REASON_PROCESS_TERMINATED && summary.isNotBlank()

    fun parseCrashInfo(crashJson: String): CrashInfo {
        val o = runCatching { JSONObject(crashJson) }.getOrNull() ?: return CrashInfo()
        val summary = if (o.isNull("crash")) "" else o.optString("crash", "")
        val report = if (o.isNull("crashReport")) "" else o.optString("crashReport", "")
        val processName = if (o.isNull("crashProcessName")) "" else o.optString("crashProcessName", "")
        val pid = o.optInt("crashPid", 0)
        val params = o.optJSONObject("crashParameters") ?: JSONObject()
        return CrashInfo(
            summary = summary.trim(),
            report = report.trim(),
            pid = pid,
            processName = processName.trim(),
            parameters = params,
        )
    }

    /**
     * Builds a [Record] with type CRASH/EXIT and full diagnostic context in `extra`.
     * [targetAlive] is the best-effort process check right after detach (null = unknown).
     */
    fun buildRecord(
        pkg: String,
        pid: Int,
        sessionId: Long,
        sessionCreatedAt: Long,
        now: Long,
        reason: Int,
        crashJson: String,
        source: String,
        scripts: List<ScriptSnapshot>,
        lastError: String = "",
        targetAlive: Boolean? = null,
        logcat: String = "",
    ): ExitDetails {
        val crash = parseCrashInfo(crashJson)
        val isCrash = isCrashDetach(reason, crash.summary)
        val reasonName = if (source == SOURCE_WATCHER_PROCESS_GONE && reason == 0) {
            "process_gone"
        } else {
            when (source) {
                SOURCE_WATCHER_PROCESS_GONE -> "process_gone"
                SOURCE_WATCHER_SESSION_DEAD -> "session_dead"
                else -> detachReasonName(reason)
            }
        }
        val type = if (isCrash) TYPE_CRASH else TYPE_EXIT
        val uptimeMs = if (sessionCreatedAt > 0 && now >= sessionCreatedAt) now - sessionCreatedAt else 0L
        val summary = when {
            isCrash -> "目标进程崩溃：" + cap(crash.summary, MAX_SUMMARY_CHARS)
            reasonName == "process_gone" -> "目标进程已退出（进程消失）"
            reasonName == "session_dead" -> "Frida 会话已失效（连接断开）"
            reason == REASON_PROCESS_TERMINATED -> "目标进程已退出（process_terminated）"
            reason == REASON_APPLICATION_REQUESTED -> "会话断开（application_requested）"
            reason == REASON_PROCESS_REPLACED -> "进程被替换（process_replaced）"
            reason == REASON_CONNECTION_TERMINATED -> "Frida 连接断开（connection_terminated）"
            reason == REASON_DEVICE_LOST -> "设备连接丢失（device_lost）"
            else -> "会话结束（${detachReasonName(reason)}）"
        }

        val scriptArray = JSONArray()
        for (s in scripts) {
            scriptArray.put(JSONObject().apply {
                put("name", s.name)
                put("loadedAt", s.loadedAt)
                put("ageMs", s.ageMs)
                if (s.lastError.isNotBlank()) put("lastError", cap(s.lastError, MAX_SCRIPT_FIELD_CHARS))
                if (s.lastLogLevel.isNotBlank()) put("lastLogLevel", s.lastLogLevel)
                if (s.lastLogMessage.isNotBlank()) put("lastLogMessage", cap(s.lastLogMessage, MAX_SCRIPT_FIELD_CHARS))
            })
        }
        val extra = JSONObject().apply {
            put("event", if (isCrash) "crash" else "exit")
            put("reason", reason)
            put("reasonName", reasonName)
            put("source", source)
            put("isCrash", isCrash)
            put("sessionId", sessionId)
            put("sessionCreatedAt", sessionCreatedAt)
            put("sessionUptimeMs", uptimeMs)
            put("scriptCount", scripts.size)
            put("scripts", scriptArray)
            if (crash.summary.isNotBlank()) put("crashSummary", cap(crash.summary, MAX_SUMMARY_CHARS))
            if (crash.report.isNotBlank()) put("crashReport", cap(crash.report, MAX_REPORT_CHARS))
            if (crash.pid > 0) put("crashPid", crash.pid)
            if (crash.processName.isNotBlank()) put("crashProcessName", crash.processName)
            if (crash.parameters.length() > 0) {
                put("crashParameters", truncateJsonObject(crash.parameters, MAX_PARAM_CHARS))
            }
            if (lastError.isNotBlank()) put("lastError", cap(lastError, MAX_LAST_ERROR_CHARS))
            targetAlive?.let { put("targetAliveAtDetach", it) }
            if (logcat.isNotBlank()) put("logcat", cap(logcat, MAX_LOGCAT_CHARS))
            put("recordedAt", now)
        }
        val record = Record(
            pkg = pkg,
            pid = pid,
            time = now,
            type = type,
            subType = reasonName,
            result = summary,
            stack = if (isCrash && crash.report.isNotBlank()) cap(crash.report, MAX_REPORT_CHARS) else "",
            extra = extra.toString(),
        )
        return ExitDetails(type, reasonName, summary, crash, isCrash, record)
    }

    fun truncateJsonObject(obj: JSONObject, maxChars: Int): JSONObject {
        val text = obj.toString()
        if (text.length <= maxChars) return JSONObject(text)
        // Keep a valid JSON object even after truncation: store the raw text snippet under `truncated`.
        return JSONObject().apply {
            put("truncated", true)
            put("raw", text.take(maxChars))
        }
    }

    private fun cap(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max) + "…(truncated, ${s.length - max} chars omitted)"
}
