package com.andhook.app.core

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.andhook.app.core.model.Record
import org.json.JSONArray
import org.json.JSONObject

/**
 * SQLite persistence for records + script logs (`andhook.db`, DESIGN §3.7).
 *
 * - per-package ring buffer: when a package's records exceed `maxRecordsMb`, the
 *   oldest rows are deleted in chunks;
 * - all public methods are synchronized (callers: facade executor and frida callback threads).
 */
class RecordSink(
    context: Context,
    private val maxBytesProvider: () -> Long = { 20L * 1024 * 1024 },
) {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            runCatching { db.enableWriteAheadLogging() }
        }

        override fun onCreate(db: SQLiteDatabase) = createSchema(db)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) migrateLogsV2(db)
            createSchema(db)
        }
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(RecordSql.CREATE_RECORDS)
        db.execSQL(RecordSql.CREATE_LOGS)
        db.execSQL(RecordSql.CREATE_LOG_SESSIONS)
        for (idx in RecordSql.INDEXES) db.execSQL(idx)
    }

    /** v1 -> v2: add session/source columns to logs and create log_sessions, preserving old rows. */
    private fun migrateLogsV2(db: SQLiteDatabase) {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info(${RecordSql.LOGS_TABLE})", null).use { c ->
            while (c.moveToNext()) cols.add(c.getString(1) ?: "")
        }
        if ("session_id" !in cols) db.execSQL("ALTER TABLE logs ADD COLUMN session_id INTEGER NOT NULL DEFAULT 0")
        if ("pid" !in cols) db.execSQL("ALTER TABLE logs ADD COLUMN pid INTEGER NOT NULL DEFAULT 0")
        if ("source" !in cols) db.execSQL("ALTER TABLE logs ADD COLUMN source TEXT NOT NULL DEFAULT 'script'")
        if ("extra" !in cols) db.execSQL("ALTER TABLE logs ADD COLUMN extra TEXT NOT NULL DEFAULT ''")
        db.execSQL(RecordSql.CREATE_LOG_SESSIONS)
    }

    private val db: SQLiteDatabase get() = helper.writableDatabase

    // ---- Records ----------------------------------------------------------

    @Synchronized
    fun insert(record: Record): Record {
        if (record.time == 0L) record.time = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("pkg", record.pkg)
            put("pid", record.pid)
            put("time", record.time)
            put("type", record.type)
            put("sub_type", record.subType)
            put("class_name", record.className)
            put("method_name", record.methodName)
            put("field_name", record.fieldName)
            put("params", record.params)
            put("result", record.result)
            put("stack", record.stack)
            put("extra", record.extra)
            put("script", record.script)
            put("marked", if (record.marked) 1 else 0)
            put("read", if (record.read) 1 else 0)
        }
        val id = db.insert(RecordSql.TABLE, null, cv)
        record.id = if (id > 0) id else 0L
        if (record.pkg.isNotEmpty()) enforceCap(record.pkg)
        return record
    }

    private fun enforceCap(pkg: String) {
        val cap = maxBytesProvider()
        if (cap <= 0) return
        var size = queryLong(RecordSql.sizeOf(pkg))
        var guard = 0
        while (size > cap && guard++ < 50) {
            val ids = queryIds(RecordSql.oldestIds(pkg, 200))
            if (ids.isEmpty()) break
            deleteIds(ids)
            size = queryLong(RecordSql.sizeOf(pkg))
        }
    }

    @Synchronized
    fun list(query: RecordQuery): List<Record> {
        val sql = RecordSql.select(query)
        val out = ArrayList<Record>()
        db.rawQuery(sql.sql, sql.args.toTypedArray()).use { c ->
            while (c.moveToNext()) out.add(fromCursor(c))
        }
        return out
    }

    @Synchronized
    fun count(query: RecordQuery): Long = queryLong(RecordSql.count(query))

    @Synchronized
    fun get(id: Long): Record? {
        db.rawQuery("SELECT ${RecordSql.COLUMNS} FROM records WHERE id = ?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) fromCursor(c) else null
        }
    }

    @Synchronized
    fun stats(pkg: String? = null): Map<String, Any?> {
        val total: Long
        val marked: Long
        val unread: Long
        val unreadAudit: Long
        if (pkg.isNullOrBlank()) {
            total = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records", emptyList()))
            marked = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE marked = 1", emptyList()))
            unread = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE read = 0", emptyList()))
            unreadAudit = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE read = 0 AND type IN ('CRASH','EXIT','ERROR')", emptyList()))
        } else {
            total = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ?", listOf(pkg)))
            marked = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ? AND marked = 1", listOf(pkg)))
            unread = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ? AND read = 0", listOf(pkg)))
            unreadAudit = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ? AND read = 0 AND type IN ('CRASH','EXIT','ERROR')", listOf(pkg)))
        }
        val byType = LinkedHashMap<String, Long>()
        db.rawQuery(RecordSql.statsByType(pkg).sql, RecordSql.statsByType(pkg).args.toTypedArray()).use { c ->
            while (c.moveToNext()) byType[c.getString(0)] = c.getLong(1)
        }
        val byPkg = LinkedHashMap<String, Long>()
        if (pkg.isNullOrBlank()) {
            db.rawQuery(RecordSql.statsByPkg().sql, null).use { c ->
                while (c.moveToNext()) byPkg[c.getString(0)] = c.getLong(1)
            }
        }
        val sizeBytes = if (pkg.isNullOrBlank()) queryLong(RecordSql.sizeAll()) else queryLong(RecordSql.sizeOf(pkg))
        return mapOf(
            "total" to total,
            "marked" to marked,
            "unread" to unread,
            "unreadAudit" to unreadAudit,
            "byType" to byType,
            "byPkg" to byPkg,
            "sizeBytes" to sizeBytes,
            "maxBytes" to maxBytesProvider(),
        )
    }

    @Synchronized
    fun setState(ids: List<Long>, marked: Boolean? = null, read: Boolean? = null): Int {
        if (ids.isEmpty() || (marked == null && read == null)) return 0
        val cv = ContentValues()
        if (marked != null) cv.put("marked", if (marked) 1 else 0)
        if (read != null) cv.put("read", if (read) 1 else 0)
        val where = "id IN (" + ids.joinToString(",") { "?" } + ")"
        return db.update(RecordSql.TABLE, cv, where, ids.map { it.toString() }.toTypedArray())
    }

    @Synchronized
    fun markAllRead(pkg: String? = null): Int {
        val cv = ContentValues().apply { put("read", 1) }
        return if (pkg.isNullOrBlank()) {
            db.update(RecordSql.TABLE, cv, "read = 0", null)
        } else {
            db.update(RecordSql.TABLE, cv, "read = 0 AND pkg = ?", arrayOf(pkg))
        }
    }

    @Synchronized
    fun delete(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        return deleteIds(ids)
    }

    @Synchronized
    fun deleteWhere(pkg: String? = null, type: String? = null, before: Long? = null): Int {
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        if (!pkg.isNullOrBlank()) {
            parts.add("pkg = ?")
            args.add(pkg)
        }
        if (!type.isNullOrBlank()) {
            parts.add("type = ?")
            args.add(type)
        }
        if (before != null && before > 0) {
            parts.add("time < ?")
            args.add(before.toString())
        }
        val where = if (parts.isEmpty()) "1=1" else parts.joinToString(" AND ")
        return db.delete(RecordSql.TABLE, where, args.toTypedArray())
    }

    /** Deletes all records matching the full query filter (used by the audit page's filtered clear). */
    @Synchronized
    fun deleteMatching(query: RecordQuery): Int {
        val sql = RecordSql.deleteMatching(query)
        return db.delete(RecordSql.TABLE, sql.sql.removePrefix("DELETE FROM ${RecordSql.TABLE} WHERE "), sql.args.toTypedArray())
    }

    @Synchronized
    fun clear(pkg: String? = null): Int {
        return if (pkg.isNullOrBlank()) {
            db.delete(RecordSql.TABLE, null, null)
        } else {
            db.delete(RecordSql.TABLE, "pkg = ?", arrayOf(pkg))
        }
    }

    /** Serializes matching records as a JSON array (chunks of 500 to bound memory). */
    @Synchronized
    fun exportJson(query: RecordQuery): String {
        val sb = StringBuilder("[")
        var offset = 0
        var first = true
        while (true) {
            val chunk = list(query.copy(limit = 500, offset = offset))
            if (chunk.isEmpty()) break
            for (r in chunk) {
                if (!first) sb.append(',')
                first = false
                sb.append(r.toJson().toString())
            }
            offset += chunk.size
            if (chunk.size < 500) break
        }
        sb.append(']')
        return sb.toString()
    }

    @Synchronized
    fun exportJsonl(query: RecordQuery): String {
        val sb = StringBuilder()
        var offset = 0
        while (true) {
            val chunk = list(query.copy(limit = 500, offset = offset))
            if (chunk.isEmpty()) break
            for (r in chunk) sb.append(r.toJson().toString()).append('\n')
            offset += chunk.size
            if (chunk.size < 500) break
        }
        return sb.toString()
    }

    // ---- Logs (session/script/engine lines + injection sessions) -------------

    @Synchronized
    fun insertLog(
        pkg: String,
        script: String,
        level: String,
        message: String,
        ts: Long = System.currentTimeMillis(),
        sessionId: Long = 0L,
        pid: Int = 0,
        source: String = "script",
        extra: String = "",
    ): Long {
        val cv = ContentValues().apply {
            put("ts", ts)
            put("pkg", pkg)
            put("session_id", sessionId.coerceAtLeast(0L))
            put("pid", pid.coerceAtLeast(0))
            put("script", script)
            put("source", source.ifBlank { "script" })
            put("level", LogLevels.normalize(level))
            put("message", message)
            put("extra", extra)
        }
        return db.insert(RecordSql.LOGS_TABLE, null, cv)
    }

    @Synchronized
    fun createLogSession(
        pkg: String,
        pid: Int,
        processName: String,
        fridaSessionId: Long,
        startedAt: Long = System.currentTimeMillis(),
    ): Long {
        val cv = ContentValues().apply {
            put("pkg", pkg)
            put("pid", pid)
            put("process_name", processName)
            put("frida_session_id", fridaSessionId)
            put("started_at", startedAt)
            put("ended_at", 0L)
            put("end_type", LogSession.END_RUNNING)
            put("end_reason", "")
            put("crash_record_id", 0L)
            put("scripts", "[]")
        }
        val id = db.insert(RecordSql.LOG_SESSIONS_TABLE, null, cv)
        return if (id > 0) id else 0L
    }

    @Synchronized
    fun updateLogSessionScripts(sessionId: Long, scripts: List<String>) {
        if (sessionId <= 0) return
        val arr = JSONArray()
        for (name in scripts) arr.put(name)
        db.update(
            RecordSql.LOG_SESSIONS_TABLE,
            ContentValues().apply { put("scripts", arr.toString()) },
            "id = ?",
            arrayOf(sessionId.toString()),
        )
    }

    @Synchronized
    fun finishLogSession(
        sessionId: Long,
        endType: String,
        endReason: String,
        endedAt: Long = System.currentTimeMillis(),
        crashRecordId: Long = 0L,
    ) {
        if (sessionId <= 0) return
        val q = RecordSql.finishSession(sessionId, endType, endReason, endedAt, crashRecordId)
        db.execSQL(q.sql, q.args.toTypedArray())
    }

    /** Marks sessions left RUNNING by a previous process as SERVICE_RESTART and appends an end log. */
    @Synchronized
    fun recoverStaleLogSessions(now: Long = System.currentTimeMillis()): Int {
        val rows = ArrayList<Triple<Long, String, Int>>()
        db.rawQuery(RecordSql.RUNNING_SESSIONS, null).use { c ->
            while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getString(1) ?: "", c.getInt(2)))
        }
        if (rows.isEmpty()) return 0
        val upd = RecordSql.recoverRunningSessions(now)
        db.beginTransaction()
        try {
            db.execSQL(upd.sql, upd.args.toTypedArray())
            for ((id, pkg, pid) in rows) {
                val extra = JSONObject().apply {
                    put("event", "session_end")
                    put("type", LogSession.END_SERVICE_RESTART)
                    put("reason", "service_restart")
                }.toString()
                insertLog(
                    pkg = pkg,
                    script = "",
                    level = LogLevels.WARN,
                    message = "服务重启，会话 #$id 自动结束",
                    ts = now,
                    sessionId = id,
                    pid = pid,
                    source = "session",
                    extra = extra,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return rows.size
    }

    @Synchronized
    fun getLogSession(sessionId: Long): LogSession? {
        if (sessionId <= 0) return null
        db.rawQuery(
            "SELECT id, pkg, pid, process_name, frida_session_id, started_at, ended_at, end_type, " +
                "end_reason, crash_record_id, scripts FROM ${RecordSql.LOG_SESSIONS_TABLE} WHERE id = ?",
            arrayOf(sessionId.toString()),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return LogSession(
                id = c.getLong(0),
                pkg = c.getString(1) ?: "",
                pid = c.getInt(2),
                processName = c.getString(3) ?: "",
                fridaSessionId = c.getLong(4),
                startedAt = c.getLong(5),
                endedAt = c.getLong(6),
                endType = c.getString(7) ?: LogSession.END_RUNNING,
                endReason = c.getString(8) ?: "",
                crashRecordId = c.getLong(9),
                scripts = LogExport.parseScripts(c.getString(10) ?: ""),
            )
        }
    }

    @Synchronized
    fun queryLogSessions(pkg: String, limit: Int = 100): List<Map<String, Any?>> {
        val out = ArrayList<LogSession>()
        val q = RecordSql.logSessionsQuery(pkg, limit)
        db.rawQuery(q.sql, q.args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val counts = linkedMapOf(
                    LogLevels.DEBUG to c.getInt(11),
                    LogLevels.INFO to c.getInt(12),
                    LogLevels.WARN to c.getInt(13),
                    LogLevels.ERROR to c.getInt(14),
                    LogLevels.FATAL to c.getInt(15),
                    "total" to c.getInt(16),
                )
                out.add(
                    LogSession(
                        id = c.getLong(0),
                        pkg = c.getString(1) ?: pkg,
                        pid = c.getInt(2),
                        processName = c.getString(3) ?: "",
                        fridaSessionId = c.getLong(4),
                        startedAt = c.getLong(5),
                        endedAt = c.getLong(6),
                        endType = c.getString(7) ?: LogSession.END_RUNNING,
                        endReason = c.getString(8) ?: "",
                        crashRecordId = c.getLong(9),
                        scripts = LogExport.parseScripts(c.getString(10) ?: ""),
                        counts = counts,
                    )
                )
            }
        }
        // Legacy rows (session_id=0) get a synthetic bucket so old logs remain accessible.
        val lq = RecordSql.legacyLogStats(pkg)
        db.rawQuery(lq.sql, lq.args.toTypedArray()).use { c ->
            if (c.moveToFirst() && c.getInt(7) > 0) {
                out.add(
                    LogSession(
                        id = 0L,
                        pkg = pkg,
                        pid = 0,
                        startedAt = c.getLong(0),
                        endedAt = c.getLong(1),
                        endType = LogSession.END_LEGACY,
                        endReason = "历史日志（未关联会话）",
                        counts = linkedMapOf(
                            LogLevels.DEBUG to c.getInt(2),
                            LogLevels.INFO to c.getInt(3),
                            LogLevels.WARN to c.getInt(4),
                            LogLevels.ERROR to c.getInt(5),
                            LogLevels.FATAL to c.getInt(6),
                            "total" to c.getInt(7),
                        ),
                    )
                )
            }
        }
        out.sortWith(
            compareByDescending<LogSession> { it.active }
                .thenByDescending { it.startedAt }
                .thenByDescending { it.id }
        )
        return out.map { it.toMap() }
    }

    @Synchronized
    fun queryLogs(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
        limit: Int = 200,
    ): List<Map<String, Any?>> {
        val q = RecordSql.logsQuery(pkg, sessionId, script, source, level, keyword, since, beforeId, limit)
        val out = ArrayList<Map<String, Any?>>()
        db.rawQuery(q.sql, q.args.toTypedArray()).use { c ->
            while (c.moveToNext()) out.add(logEntryFromCursor(c).toMap())
        }
        return out
    }

    @Synchronized
    fun countLogs(
        pkg: String? = null,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
    ): Int {
        val q = RecordSql.logsCount(pkg, sessionId, script, source, level, keyword, since, beforeId)
        db.rawQuery(q.sql, q.args.toTypedArray()).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun deleteLogs(
        pkg: String,
        sessionId: Long? = null,
        ids: List<Long> = emptyList(),
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        beforeId: Long = 0L,
    ): Int {
        require(pkg.isNotBlank()) { "pkg required" }
        if (ids.isNotEmpty()) {
            val q = RecordSql.logsDeleteIds(pkg, ids)
            val where = q.sql.substringAfter("WHERE ")
            return db.delete(RecordSql.LOGS_TABLE, where, q.args.toTypedArray())
        }
        val w = RecordSql.logFilterWhere(pkg, sessionId, script, source, level, keyword, 0L, beforeId)
        return db.delete(RecordSql.LOGS_TABLE, w.sql, w.args.toTypedArray())
    }

    /** Deletes a finished session and its logs; records (CRASH/EXIT audit) are intentionally untouched. */
    @Synchronized
    fun deleteLogSession(pkg: String, sessionId: Long): Map<String, Any?> {
        require(pkg.isNotBlank() && sessionId > 0) { "pkg and sessionId required" }
        db.beginTransaction()
        try {
            val logs = db.delete(RecordSql.LOGS_TABLE, "pkg = ? AND session_id = ?", arrayOf(pkg, sessionId.toString()))
            val sessions = db.delete(RecordSql.LOG_SESSIONS_TABLE, "pkg = ? AND id = ?", arrayOf(pkg, sessionId.toString()))
            db.setTransactionSuccessful()
            return mapOf("ok" to true, "deletedLogs" to logs, "deletedSession" to (sessions > 0))
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Per-app clear: deletes this package's logs and finished log sessions, never other apps
     * or records. RUNNING sessions stay selectable so an active injection keeps its identity
     * and continues receiving logs after the clear.
     */
    @Synchronized
    fun clearLogs(pkg: String): Map<String, Any?> {
        require(pkg.isNotBlank()) { "pkg required" }
        db.beginTransaction()
        try {
            val logs = db.delete(RecordSql.LOGS_TABLE, "pkg = ?", arrayOf(pkg))
            val sessions = db.delete(
                RecordSql.LOG_SESSIONS_TABLE,
                "pkg = ? AND end_type != ?",
                arrayOf(pkg, LogSession.END_RUNNING),
            )
            db.setTransactionSuccessful()
            return mapOf("ok" to true, "deleted" to logs, "deletedSessions" to sessions)
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun exportLogs(
        pkg: String,
        appName: String,
        sessionId: Long? = null,
        script: String? = null,
        source: String? = null,
        level: String? = null,
        keyword: String? = null,
        format: String = "txt",
        now: Long = System.currentTimeMillis(),
    ): Map<String, Any?> {
        require(pkg.isNotBlank()) { "pkg required" }
        val fmt = if (format.trim().lowercase() == "jsonl") "jsonl" else "txt"
        val q = RecordSql.logsExportQuery(pkg, sessionId, script, source, level, keyword)
        val entries = ArrayList<LogEntry>()
        db.rawQuery(q.sql, q.args.toTypedArray()).use { c ->
            while (c.moveToNext()) entries.add(logEntryFromCursor(c))
        }
        val session = when {
            sessionId == null -> null
            sessionId == 0L -> LogSession(
                id = 0L,
                pkg = pkg,
                endType = LogSession.END_LEGACY,
                endReason = "历史日志（未关联会话）",
                scripts = emptyList(),
            )
            else -> getLogSession(sessionId)
        }
        val content = if (fmt == "jsonl") {
            LogExport.formatJsonl(entries)
        } else {
            LogExport.formatTxt(appName, pkg, session, entries, now)
        }
        return mapOf(
            "ok" to true,
            "format" to fmt,
            "content" to content,
            "count" to entries.size,
            "filename" to LogExport.fileName(pkg, sessionId, fmt, now),
            "truncated" to (entries.size >= 50_000),
            "session" to session?.toMap(),
        )
    }

    @Synchronized
    fun pruneLogs(keepDays: Int = 7): Int {
        val cutoff = System.currentTimeMillis() - keepDays * 24L * 3600_000L
        val logs = db.delete(RecordSql.LOGS_TABLE, "ts < ?", arrayOf(cutoff.toString()))
        db.delete(
            RecordSql.LOG_SESSIONS_TABLE,
            "end_type != ? AND started_at < ?",
            arrayOf(LogSession.END_RUNNING, cutoff.toString()),
        )
        return logs
    }

    @Synchronized
    fun close() {
        runCatching { helper.close() }
    }

    private fun logEntryFromCursor(c: Cursor): LogEntry = LogEntry(
        id = c.getLong(0),
        ts = c.getLong(1),
        pkg = c.getString(2) ?: "",
        sessionId = c.getLong(3),
        pid = c.getInt(4),
        script = c.getString(5) ?: "",
        source = c.getString(6) ?: "script",
        level = LogLevels.normalize(c.getString(7)),
        message = c.getString(8) ?: "",
        extra = c.getString(9) ?: "",
    )

    // ---- internals ----------------------------------------------------------

    private fun deleteIds(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        val where = "id IN (" + ids.joinToString(",") { "?" } + ")"
        return db.delete(RecordSql.TABLE, where, ids.map { it.toString() }.toTypedArray())
    }

    private fun queryIds(sql: RecordSql.Sql): List<Long> {
        val ids = ArrayList<Long>()
        db.rawQuery(sql.sql, sql.args.toTypedArray()).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        return ids
    }

    private fun queryLong(sql: RecordSql.Sql): Long {
        db.rawQuery(sql.sql, sql.args.toTypedArray()).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    private fun fromCursor(c: Cursor): Record = Record(
        id = c.getLong(0),
        pkg = c.getString(1) ?: "",
        pid = c.getInt(2),
        time = c.getLong(3),
        type = c.getString(4) ?: "",
        subType = c.getString(5) ?: "",
        className = c.getString(6) ?: "",
        methodName = c.getString(7) ?: "",
        fieldName = c.getString(8) ?: "",
        params = c.getString(9) ?: "",
        result = c.getString(10) ?: "",
        stack = c.getString(11) ?: "",
        extra = c.getString(12) ?: "",
        script = c.getString(13) ?: "",
        marked = c.getInt(14) != 0,
        read = c.getInt(15) != 0,
    )

    companion object {
        const val DB_NAME = "andhook.db"
        const val DB_VERSION = 2
    }
}