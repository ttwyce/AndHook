package com.andhook.app.core

import org.json.JSONObject

/** Filter / pagination parameters for record queries (UI 记录中心 + MCP record_list). */
data class RecordQuery(
    val pkg: String? = null,
    val type: String? = null,
    val keyword: String? = null,
    val since: Long? = null,
    val until: Long? = null,
    val marked: Boolean? = null,
    /** Filter by read/unread state; null = any. */
    val read: Boolean? = null,
    val script: String? = null,
    val afterId: Long? = null,
    /** Only records with id > minId (forward cursor from MCP `afterId`). */
    val minId: Long? = null,
    val limit: Int = 100,
    val offset: Int = 0,
    val orderDesc: Boolean = true,
) {
    fun normalized(): RecordQuery = copy(
        pkg = pkg?.trim()?.takeIf { it.isNotEmpty() },
        type = type?.trim()?.takeIf { it.isNotEmpty() },
        keyword = keyword?.trim()?.takeIf { it.isNotEmpty() },
        script = script?.trim()?.takeIf { it.isNotEmpty() },
        limit = limit.coerceIn(1, 500),
        offset = offset.coerceAtLeast(0),
    )

    companion object {
        fun fromJson(o: JSONObject): RecordQuery = RecordQuery(
            pkg = o.str("pkg").ifBlank { null },
            type = o.str("type").ifBlank { null },
            keyword = o.str("keyword").ifBlank { null },
            since = if (o.has("since") && !o.isNull("since")) o.long("since", 0L) else null,
            until = if (o.has("until") && !o.isNull("until")) o.long("until", 0L) else null,
            marked = if (o.has("marked") && !o.isNull("marked")) o.bool("marked") else null,
            read = if (o.has("read") && !o.isNull("read")) o.bool("read") else null,
            script = o.str("script").ifBlank { null },
            afterId = if (o.has("afterId") && !o.isNull("afterId")) o.long("afterId", 0L)
                else if (o.has("beforeId") && !o.isNull("beforeId")) o.long("beforeId", 0L) else null,
            minId = if (o.has("minId") && !o.isNull("minId")) o.long("minId", 0L) else null,
            limit = o.int("limit", 100),
            offset = o.int("offset", 0),
            orderDesc = o.bool("desc", true),
        ).normalized()
    }
}

/**
 * Pure SQL builder for [RecordSink] — separated from android.database so it can be
 * unit tested on the JVM without SQLite (DESIGN §3.7).
 */
object RecordSql {
    const val TABLE = "records"
    const val LOGS_TABLE = "logs"
    const val COLUMNS =
        "id, pkg, pid, time, type, sub_type, class_name, method_name, field_name, params, result, stack, extra, script, marked, read"

    const val CREATE_RECORDS = """
        CREATE TABLE IF NOT EXISTS records (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            pkg TEXT NOT NULL DEFAULT '',
            pid INTEGER NOT NULL DEFAULT 0,
            time INTEGER NOT NULL DEFAULT 0,
            type TEXT NOT NULL DEFAULT '',
            sub_type TEXT NOT NULL DEFAULT '',
            class_name TEXT NOT NULL DEFAULT '',
            method_name TEXT NOT NULL DEFAULT '',
            field_name TEXT NOT NULL DEFAULT '',
            params TEXT NOT NULL DEFAULT '',
            result TEXT NOT NULL DEFAULT '',
            stack TEXT NOT NULL DEFAULT '',
            extra TEXT NOT NULL DEFAULT '',
            script TEXT NOT NULL DEFAULT '',
            marked INTEGER NOT NULL DEFAULT 0,
            read INTEGER NOT NULL DEFAULT 0
        )
    """

    const val LOG_COLUMNS = "id, ts, pkg, session_id, pid, script, source, level, message, extra"
    const val LOG_SESSIONS_TABLE = "log_sessions"

    const val CREATE_LOGS = """
        CREATE TABLE IF NOT EXISTS logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            ts INTEGER NOT NULL DEFAULT 0,
            pkg TEXT NOT NULL DEFAULT '',
            session_id INTEGER NOT NULL DEFAULT 0,
            pid INTEGER NOT NULL DEFAULT 0,
            script TEXT NOT NULL DEFAULT '',
            source TEXT NOT NULL DEFAULT 'script',
            level TEXT NOT NULL DEFAULT 'info',
            message TEXT NOT NULL DEFAULT '',
            extra TEXT NOT NULL DEFAULT ''
        )
    """

    const val CREATE_LOG_SESSIONS = """
        CREATE TABLE IF NOT EXISTS log_sessions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            pkg TEXT NOT NULL DEFAULT '',
            pid INTEGER NOT NULL DEFAULT 0,
            process_name TEXT NOT NULL DEFAULT '',
            frida_session_id INTEGER NOT NULL DEFAULT 0,
            started_at INTEGER NOT NULL DEFAULT 0,
            ended_at INTEGER NOT NULL DEFAULT 0,
            end_type TEXT NOT NULL DEFAULT 'RUNNING',
            end_reason TEXT NOT NULL DEFAULT '',
            crash_record_id INTEGER NOT NULL DEFAULT 0,
            scripts TEXT NOT NULL DEFAULT ''
        )
    """

    val INDEXES = listOf(
        "CREATE INDEX IF NOT EXISTS idx_records_pkg_time ON records(pkg, time)",
        "CREATE INDEX IF NOT EXISTS idx_records_pkg_type ON records(pkg, type)",
        "CREATE INDEX IF NOT EXISTS idx_records_time ON records(time)",
        "CREATE INDEX IF NOT EXISTS idx_logs_ts ON logs(ts)",
        "CREATE INDEX IF NOT EXISTS idx_logs_pkg_session_id ON logs(pkg, session_id, id)",
        "CREATE INDEX IF NOT EXISTS idx_log_sessions_pkg_time ON log_sessions(pkg, started_at)",
    )

    data class Sql(val sql: String, val args: List<String>)

    fun escapeLike(raw: String): String =
        raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    fun where(q: RecordQuery): Sql {
        val n = q.normalized()
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        n.pkg?.let { parts.add("pkg = ?"); args.add(it) }
        n.type?.let { raw ->
            val types = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (types.size == 1) {
                parts.add("type = ?")
                args.add(types[0])
            } else if (types.size > 1) {
                parts.add("type IN (" + types.joinToString(",") { "?" } + ")")
                args.addAll(types)
            }
        }
        n.script?.let { parts.add("script = ?"); args.add(it) }
        n.keyword?.let { kw ->
            val like = "%${escapeLike(kw)}%"
            parts.add("(class_name LIKE ? ESCAPE '\\' OR method_name LIKE ? ESCAPE '\\' OR field_name LIKE ? ESCAPE '\\' OR sub_type LIKE ? ESCAPE '\\' OR result LIKE ? ESCAPE '\\' OR params LIKE ? ESCAPE '\\' OR extra LIKE ? ESCAPE '\\')")
            repeat(7) { args.add(like) }
        }
        n.since?.let { parts.add("time >= ?"); args.add(it.toString()) }
        n.until?.let { parts.add("time <= ?"); args.add(it.toString()) }
        n.marked?.let { parts.add("marked = ?"); args.add(if (it) "1" else "0") }
        n.read?.let { parts.add("read = ?"); args.add(if (it) "1" else "0") }
        n.afterId?.let {
            if (n.orderDesc) {
                parts.add("id < ?")
            } else {
                parts.add("id > ?")
            }
            args.add(it.toString())
        }
        n.minId?.let { parts.add("id > ?"); args.add(it.toString()) }
        if (parts.isEmpty()) return Sql("1=1", emptyList())
        return Sql(parts.joinToString(" AND "), args)
    }

    fun select(q: RecordQuery): Sql {
        val n = q.normalized()
        val w = where(n)
        val order = if (n.orderDesc) "id DESC" else "id ASC"
        val sql = "SELECT $COLUMNS FROM $TABLE WHERE ${w.sql} ORDER BY $order LIMIT ? OFFSET ?"
        return Sql(sql, w.args + n.limit.toString() + n.offset.toString())
    }

    fun count(q: RecordQuery): Sql {
        val w = where(q)
        return Sql("SELECT COUNT(*) FROM $TABLE WHERE ${w.sql}", w.args)
    }

    fun statsByType(pkg: String?): Sql {
        return if (pkg.isNullOrBlank()) {
            Sql("SELECT type, COUNT(*) AS n FROM $TABLE GROUP BY type ORDER BY n DESC", emptyList())
        } else {
            Sql("SELECT type, COUNT(*) AS n FROM $TABLE WHERE pkg = ? GROUP BY type ORDER BY n DESC", listOf(pkg))
        }
    }

    fun statsByPkg(): Sql =
        Sql("SELECT pkg, COUNT(*) AS n FROM $TABLE GROUP BY pkg ORDER BY n DESC", emptyList())

    /** Approximate on-disk size (utf-8 bytes) of a package's records for the ring-buffer cap. */
    fun sizeOf(pkg: String): Sql = Sql(
        "SELECT COALESCE(SUM(LENGTH(params) + LENGTH(result) + LENGTH(stack) + LENGTH(extra) + " +
            "LENGTH(class_name) + LENGTH(method_name) + 64), 0) FROM $TABLE WHERE pkg = ?",
        listOf(pkg),
    )

    fun sizeAll(): Sql = Sql(
        "SELECT COALESCE(SUM(LENGTH(params) + LENGTH(result) + LENGTH(stack) + LENGTH(extra) + " +
            "LENGTH(class_name) + LENGTH(method_name) + 64), 0) FROM $TABLE",
        emptyList(),
    )

    /** Oldest records of a package to trim when the per-package cap is exceeded. */
    fun oldestIds(pkg: String, limit: Int): Sql =
        Sql("SELECT id FROM $TABLE WHERE pkg = ? ORDER BY id ASC LIMIT ?", listOf(pkg, limit.coerceAtLeast(1).toString()))

    fun deleteByIds(count: Int): Sql = Sql(
        "DELETE FROM $TABLE WHERE id IN (" + List(count.coerceAtLeast(1)) { "?" }.joinToString(",") + ")",
        emptyList(),
    )

    fun clear(pkg: String?): Sql =
        if (pkg.isNullOrBlank()) Sql("DELETE FROM $TABLE", emptyList())
        else Sql("DELETE FROM $TABLE WHERE pkg = ?", listOf(pkg))

    /** Delete all records matching the same filters used by list/export (ignores paging cursors). */
    fun deleteMatching(q: RecordQuery): Sql {
        val w = where(q.copy(afterId = null, minId = null, offset = 0))
        return Sql("DELETE FROM $TABLE WHERE ${w.sql}", w.args)
    }

    /**
     * Shared WHERE builder for logs (list / count / export / delete). Newest-first
     * list queries use [beforeId] as a backward cursor (id < beforeId).
     */
    fun logFilterWhere(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
    ): Sql {
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        if (!pkg.isNullOrBlank()) {
            parts.add("pkg = ?")
            args.add(pkg)
        }
        if (sessionId != null) {
            parts.add("session_id = ?")
            args.add(sessionId.toString())
        }
        if (!script.isNullOrBlank()) {
            parts.add("script = ?")
            args.add(script)
        }
        if (!source.isNullOrBlank()) {
            parts.add("source = ?")
            args.add(source.trim().lowercase())
        }
        if (!level.isNullOrBlank()) {
            parts.add("level = ?")
            args.add(LogLevels.normalize(level))
        }
        if (!keyword.isNullOrBlank()) {
            val like = "%${escapeLike(keyword.trim())}%"
            parts.add("(message LIKE ? ESCAPE '\\' OR script LIKE ? ESCAPE '\\' OR extra LIKE ? ESCAPE '\\')")
            repeat(3) { args.add(like) }
        }
        if (since > 0) {
            parts.add("ts >= ?")
            args.add(since.toString())
        }
        if (beforeId > 0) {
            parts.add("id < ?")
            args.add(beforeId.toString())
        }
        val where = if (parts.isEmpty()) "1=1" else parts.joinToString(" AND ")
        return Sql(where, args)
    }

    fun logsQuery(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
        limit: Int = 200,
    ): Sql {
        val w = logFilterWhere(pkg, sessionId, script, source, level, keyword, since, beforeId)
        val n = limit.coerceIn(1, 1000)
        return Sql(
            "SELECT $LOG_COLUMNS FROM $LOGS_TABLE WHERE ${w.sql} ORDER BY id DESC LIMIT ?",
            w.args + n.toString(),
        )
    }

    fun logsCount(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
    ): Sql {
        // The pagination cursor must not shrink the total shown for the current filter scope.
        val w = logFilterWhere(pkg, sessionId, script, source, level, keyword, since, 0L)
        return Sql("SELECT COUNT(*) FROM $LOGS_TABLE WHERE ${w.sql}", w.args)
    }

    fun logsExportQuery(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        limit: Int = 50_000,
    ): Sql {
        val w = logFilterWhere(pkg, sessionId, script, source, level, keyword)
        val n = limit.coerceIn(1, 100_000)
        return Sql(
            "SELECT $LOG_COLUMNS FROM $LOGS_TABLE WHERE ${w.sql} ORDER BY id ASC LIMIT ?",
            w.args + n.toString(),
        )
    }

    fun logsDeleteWhere(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        beforeId: Long = 0L,
    ): Sql {
        val w = logFilterWhere(pkg, sessionId, script, source, level, keyword, 0L, beforeId)
        return Sql("DELETE FROM $LOGS_TABLE WHERE ${w.sql}", w.args)
    }

    fun logsDeleteIds(pkg: String, ids: List<Long>): Sql {
        val marks = ids.joinToString(",") { "?" }
        return Sql(
            "DELETE FROM $LOGS_TABLE WHERE pkg = ? AND id IN ($marks)",
            listOf(pkg) + ids.map { it.toString() },
        )
    }

    fun logSessionsQuery(pkg: String, limit: Int = 100, offset: Int = 0): Sql = Sql(
        "SELECT s.id, s.pkg, s.pid, s.process_name, s.frida_session_id, s.started_at, s.ended_at, " +
            "s.end_type, s.end_reason, s.crash_record_id, s.scripts, " +
            "COALESCE(SUM(CASE WHEN l.level = 'debug' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN l.level = 'info' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN l.level = 'warn' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN l.level = 'error' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN l.level = 'fatal' THEN 1 ELSE 0 END), 0), " +
            "COUNT(l.id) " +
            "FROM $LOG_SESSIONS_TABLE s LEFT JOIN $LOGS_TABLE l ON l.session_id = s.id AND l.pkg = s.pkg " +
            "WHERE s.pkg = ? GROUP BY s.id " +
            "ORDER BY CASE WHEN s.end_type = 'RUNNING' THEN 0 ELSE 1 END, s.started_at DESC, s.id DESC " +
            "LIMIT ? OFFSET ?",
        listOf(pkg, limit.coerceIn(1, 500).toString(), offset.coerceAtLeast(0).toString()),
    )

    fun legacyLogStats(pkg: String): Sql = Sql(
        "SELECT COALESCE(MIN(ts), 0), COALESCE(MAX(ts), 0), " +
            "COALESCE(SUM(CASE WHEN level = 'debug' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN level = 'info' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN level = 'warn' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN level = 'error' THEN 1 ELSE 0 END), 0), " +
            "COALESCE(SUM(CASE WHEN level = 'fatal' THEN 1 ELSE 0 END), 0), " +
            "COUNT(*) FROM $LOGS_TABLE WHERE pkg = ? AND session_id = 0",
        listOf(pkg),
    )

    const val RUNNING_SESSIONS = """
        SELECT id, pkg, pid, started_at FROM log_sessions WHERE end_type = 'RUNNING'
    """

    fun recoverRunningSessions(now: Long): Sql = Sql(
        "UPDATE log_sessions SET ended_at = ?, end_type = 'SERVICE_RESTART', end_reason = 'service_restart' " +
            "WHERE end_type = 'RUNNING'",
        listOf(now.toString()),
    )

    fun updateSessionScripts(id: Long, scriptsJson: String): Sql =
        Sql("UPDATE log_sessions SET scripts = ? WHERE id = ?", listOf(scriptsJson, id.toString()))

    fun finishSession(
        id: Long,
        endType: String,
        endReason: String,
        endedAt: Long,
        crashRecordId: Long,
    ): Sql = Sql(
        "UPDATE log_sessions SET ended_at = ?, end_type = ?, end_reason = ?, crash_record_id = ? " +
            "WHERE id = ? AND end_type = 'RUNNING'",
        listOf(endedAt.toString(), endType, endReason.take(500), crashRecordId.toString(), id.toString()),
    )

    fun deleteSession(pkg: String, id: Long): Sql =
        Sql("DELETE FROM $LOG_SESSIONS_TABLE WHERE pkg = ? AND id = ?", listOf(pkg, id.toString()))

    fun deleteLogsForSession(pkg: String, sessionId: Long): Sql =
        Sql("DELETE FROM $LOGS_TABLE WHERE pkg = ? AND session_id = ?", listOf(pkg, sessionId.toString()))

    fun updateState(marked: Boolean?, read: Boolean?, idCount: Int): Sql {
        val sets = ArrayList<String>()
        if (marked != null) sets.add("marked = ?")
        if (read != null) sets.add("read = ?")
        if (sets.isEmpty()) return Sql("SELECT 1", emptyList())
        return Sql(
            "UPDATE $TABLE SET ${sets.joinToString(", ")} WHERE id IN (" +
                List(idCount.coerceAtLeast(1)) { "?" }.joinToString(",") + ")",
            emptyList(),
        )
    }
}