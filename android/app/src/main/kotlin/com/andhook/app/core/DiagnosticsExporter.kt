package com.andhook.app.core

import com.andhook.app.core.model.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds the plain-text diagnostics bundle shared from the in-app log page.
 * Pure JVM code so the format/redaction contract is unit-tested without Android.
 */
object DiagnosticsExporter {
    const val REPORT_VERSION = 1

    private val BEARER = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{6,}")
    private val TOKEN_FIELD = Regex(
        "(?i)([\"']?(?:mcpToken|mcp_token|token|password)[\"']?\\s*[:=]\\s*[\"']?)([^\"'\\s,}]+)"
    )

    /** Safe settings snapshot for diagnostics — never includes the MCP token. */
    fun sanitizedSettings(s: Settings): Map<String, Any?> = linkedMapOf(
        "injectMode" to s.injectMode,
        "host" to s.host,
        "port" to s.port,
        "embeddedPort" to s.embeddedPort,
        "autostart" to s.autostart,
        "autoAttach" to s.autoAttach,
        "autoRelaunch" to s.autoRelaunch,
        "spawnRelaunch" to s.spawnRelaunch,
        "autoAttachSubprocess" to s.autoAttachSubprocess,
        "prelude" to s.prelude,
        "maxRecordsMb" to s.maxRecordsMb,
        "recordStack" to s.recordStack,
        "recordBase64" to s.recordBase64,
        "recordHex" to s.recordHex,
        "redact" to s.redact,
        "fuseThreshold" to s.fuseThreshold,
        "mcpEnabled" to s.mcpEnabled,
        "mcpPort" to s.mcpPort,
        "mcpLan" to s.mcpLan,
        "mcpTokenConfigured" to s.mcpToken.isNotBlank(),
        "theme" to s.theme,
        "locale" to s.locale,
    )

    fun redact(text: String): String {
        val noBearer = BEARER.replace(text, "$1***")
        return TOKEN_FIELD.replace(noBearer, "$1***")
    }

    fun buildReport(
        generatedAt: Long,
        appVersion: String,
        device: Map<String, Any?>,
        status: Map<String, Any?>,
        settings: Map<String, Any?>,
        diagnostics: Map<String, Any?>,
        apps: List<Map<String, Any?>>,
        processMatch: List<Map<String, Any?>>,
        processes: List<Map<String, Any?>>,
        engineLog: String,
        scriptLogs: List<Map<String, Any?>>,
        errors: List<Map<String, Any?>>,
    ): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(generatedAt))
        val sb = StringBuilder()
        sb.append("AndHook 诊断报告\n")
        sb.append("reportVersion: $REPORT_VERSION\n")
        sb.append("exportedAt: $stamp\n")
        sb.append("appVersion: ${appVersion.ifBlank { "-" }}\n")

        appendSection(sb, "设备与应用", pretty(device))
        appendSection(sb, "引擎状态", pretty(status))
        appendSection(sb, "设置（已脱敏）", pretty(settings))
        appendSection(sb, "运行诊断", pretty(diagnostics))
        appendSection(sb, "应用配置与进程匹配", pretty(apps))
        appendSection(sb, "进程匹配摘要", pretty(processMatch))
        appendSection(sb, "进程列表", pretty(processes))
        appendSection(sb, "引擎日志", engineLog.trimEnd().ifEmpty { "(empty)" })
        appendSection(sb, "最近脚本日志", pretty(scriptLogs))
        appendSection(sb, "最近错误记录", pretty(errors))
        return redact(sb.toString())
    }

    private fun appendSection(sb: StringBuilder, title: String, body: String) {
        sb.append("\n===== [").append(title).append("] =====\n")
        sb.append(body).append('\n')
    }

    private fun pretty(value: Any?): String = when (value) {
        null -> "null"
        is Map<*, *> -> runCatching { JSONObject(value as Map<*, *>).toString(2) }.getOrElse { value.toString() }
        is Collection<*> -> runCatching { JSONArray(value as Collection<*>).toString(2) }.getOrElse { value.toString() }
        else -> value.toString()
    }
}
