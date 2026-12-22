package com.andhook.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Formats session/app log exports as human-readable TXT or structured JSONL. */
object LogExport {
    private fun timeFormat() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private fun stampFormat() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    fun fileName(pkg: String, sessionId: Long?, format: String, now: Long): String {
        val safePkg = pkg.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "app" }
        val scope = if (sessionId != null) "session-$sessionId" else "all"
        val ext = if (format == "jsonl") "jsonl" else "txt"
        return "andhook-${safePkg}-${scope}-${stampFormat().format(Date(now))}.$ext"
    }

    fun formatTxt(
        appName: String,
        pkg: String,
        session: LogSession?,
        entries: List<LogEntry>,
        exportedAt: Long,
    ): String {
        val df = timeFormat()
        val sb = StringBuilder()
        if (session != null) {
            sb.appendLine("AndHook Session Log")
            sb.appendLine("App: ${appName.ifBlank { pkg }} ($pkg)")
            val sid = if (session.id > 0) "#${session.id}" else "历史日志（未关联会话）"
            sb.appendLine("Session: $sid  PID: ${session.pid}" + if (session.processName.isNotBlank()) "  Process: ${session.processName}" else "")
            sb.appendLine("Started: ${fmt(df, session.startedAt)}")
            if (session.endedAt > 0) {
                sb.appendLine("Ended: ${fmt(df, session.endedAt)}  (${session.endType}${if (session.endReason.isNotBlank()) ": ${session.endReason}" else ""})")
            } else if (session.active) {
                sb.appendLine("Ended: (running)")
            }
            if (session.scripts.isNotEmpty()) sb.appendLine("Scripts: ${session.scripts.joinToString(", ")}")
            if (session.crashRecordId > 0) sb.appendLine("Crash record: #${session.crashRecordId}")
        } else {
            sb.appendLine("AndHook App Logs")
            sb.appendLine("App: ${appName.ifBlank { pkg }} ($pkg)")
            sb.appendLine("Exported: ${fmt(df, exportedAt)}")
        }
        sb.appendLine("Logs: ${entries.size}")
        sb.appendLine("----------------------------------------")
        for (e in entries) {
            val src = when {
                e.source.isNotBlank() && e.script.isNotBlank() -> "${e.source}:${e.script}"
                e.script.isNotBlank() -> e.script
                e.source.isNotBlank() -> e.source
                else -> "-"
            }
            val sid = if (session == null && e.sessionId > 0) " s#${e.sessionId}" else ""
            val prefix = "${fmt(df, e.ts)} ${e.level.uppercase().padEnd(5)} [$src$sid] "
            val lines = e.message.split('\n')
            sb.append(prefix).appendLine(lines.firstOrNull().orEmpty())
            for (extraLine in lines.drop(1)) sb.appendLine("    $extraLine")
        }
        return sb.toString()
    }

    fun formatJsonl(entries: List<LogEntry>): String {
        val df = timeFormat()
        val sb = StringBuilder()
        for (e in entries) {
            val o = JSONObject().apply {
                put("id", e.id)
                put("ts", e.ts)
                put("time", fmt(df, e.ts))
                put("pkg", e.pkg)
                put("sessionId", e.sessionId)
                put("pid", e.pid)
                put("script", e.script)
                put("source", e.source)
                put("level", e.level)
                put("message", e.message)
                if (e.extra.isNotBlank()) {
                    val parsed = runCatching { JSONObject(e.extra) }.getOrNull()
                    if (parsed != null) put("extra", parsed) else put("extra", e.extra)
                }
            }
            sb.append(o.toString()).append('\n')
        }
        return sb.toString()
    }

    /** Row map used by `logSessions` script snapshots. */
    fun parseScripts(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<String>()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        for (i in 0 until arr.length()) {
            val raw = arr.opt(i)
            if (raw !is String) continue
            val name = raw.trim()
            if (name.isNotEmpty()) out.add(name)
        }
        return out
    }

    private fun fmt(df: SimpleDateFormat, ts: Long): String =
        if (ts <= 0) "-" else df.format(Date(ts))
}
