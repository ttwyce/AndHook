package com.andhook.app.core

/**
 * Normalized log levels shared by script messages, session lifecycle events and
 * engine logs. Trace/verbose are folded into debug, fatal/critical into fatal.
 */
object LogLevels {
    const val DEBUG = "debug"
    const val INFO = "info"
    const val WARN = "warn"
    const val ERROR = "error"
    const val FATAL = "fatal"

    val ALL = listOf(DEBUG, INFO, WARN, ERROR, FATAL)

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "debug", "verbose", "trace" -> DEBUG
        "warn", "warning" -> WARN
        "error", "exception", "severe" -> ERROR
        "fatal", "critical", "assert", "wtf" -> FATAL
        else -> INFO
    }
}

/** One persisted app/session log line (`logs` table). */
data class LogEntry(
    val id: Long = 0L,
    val ts: Long = 0L,
    val pkg: String = "",
    val sessionId: Long = 0L,
    val pid: Int = 0,
    val script: String = "",
    val source: String = "script",
    val level: String = LogLevels.INFO,
    val message: String = "",
    val extra: String = "",
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id,
        "ts" to ts,
        "pkg" to pkg,
        "sessionId" to sessionId,
        "pid" to pid,
        "script" to script,
        "source" to source,
        "level" to level,
        "message" to message,
        "extra" to extra,
    )
}

/** One injection session (`log_sessions` table), including aggregated level counts. */
data class LogSession(
    val id: Long = 0L,
    val pkg: String = "",
    val pid: Int = 0,
    val processName: String = "",
    val fridaSessionId: Long = 0L,
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val endType: String = END_RUNNING,
    val endReason: String = "",
    val crashRecordId: Long = 0L,
    val scripts: List<String> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
) {
    val active: Boolean get() = endType == END_RUNNING

    fun toMap(): Map<String, Any?> {
        val countMap = LinkedHashMap<String, Any?>()
        for (k in LogLevels.ALL) countMap[k] = counts[k] ?: 0
        countMap["total"] = counts["total"] ?: LogLevels.ALL.sumOf { counts[it] ?: 0 }
        return linkedMapOf(
            "id" to id,
            "pkg" to pkg,
            "pid" to pid,
            "processName" to processName,
            "fridaSessionId" to fridaSessionId,
            "startedAt" to startedAt,
            "endedAt" to endedAt,
            "endType" to endType,
            "endReason" to endReason,
            "crashRecordId" to crashRecordId,
            "active" to active,
            "scripts" to scripts,
            "counts" to countMap,
        )
    }

    companion object {
        const val END_RUNNING = "RUNNING"
        const val END_EXIT = "EXIT"
        const val END_CRASH = "CRASH"
        const val END_DETACHED = "DETACHED"
        const val END_SERVICE_RESTART = "SERVICE_RESTART"
        const val END_LEGACY = "LEGACY"
    }
}
