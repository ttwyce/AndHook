package com.andhook.app.core

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.andhook.app.core.model.Record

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

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = createSchema(db)
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(RecordSql.CREATE_RECORDS)
        db.execSQL(RecordSql.CREATE_LOGS)
        for (idx in RecordSql.INDEXES) db.execSQL(idx)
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
        if (pkg.isNullOrBlank()) {
            total = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records", emptyList()))
            marked = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE marked = 1", emptyList()))
        } else {
            total = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ?", listOf(pkg)))
            marked = queryLong(RecordSql.Sql("SELECT COUNT(*) FROM records WHERE pkg = ? AND marked = 1", listOf(pkg)))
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

    // ---- Logs (console.log / send text lines) ------------------------------

    @Synchronized
    fun insertLog(pkg: String, script: String, level: String, message: String, ts: Long = System.currentTimeMillis()): Long {
        val cv = ContentValues().apply {
            put("ts", ts)
            put("pkg", pkg)
            put("script", script)
            put("level", level)
            put("message", message)
        }
        return db.insert(RecordSql.LOGS_TABLE, null, cv)
    }

    @Synchronized
    fun queryLogs(
        pkg: String? = null,
        script: String? = null,
        level: String? = null,
        since: Long = 0L,
        limit: Int = 200,
    ): List<Map<String, Any?>> {
        val parts = ArrayList<String>()
        val args = ArrayList<String>()
        if (!pkg.isNullOrBlank()) {
            parts.add("pkg = ?")
            args.add(pkg)
        }
        if (!script.isNullOrBlank()) {
            parts.add("script = ?")
            args.add(script)
        }
        if (!level.isNullOrBlank()) {
            parts.add("level = ?")
            args.add(level)
        }
        if (since > 0) {
            parts.add("ts >= ?")
            args.add(since.toString())
        }
        val where = if (parts.isEmpty()) "1=1" else parts.joinToString(" AND ")
        val n = limit.coerceIn(1, 1000)
        args.add(n.toString())
        val out = ArrayList<Map<String, Any?>>()
        db.rawQuery(
            "SELECT id, ts, pkg, script, level, message FROM logs WHERE $where ORDER BY id DESC LIMIT ?",
            args.toTypedArray(),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    mapOf(
                        "id" to c.getLong(0), "ts" to c.getLong(1), "pkg" to c.getString(2),
                        "script" to c.getString(3), "level" to c.getString(4), "message" to c.getString(5),
                    )
                )
            }
        }
        out.reverse()
        return out
    }

    @Synchronized
    fun pruneLogs(keepDays: Int = 7): Int {
        val cutoff = System.currentTimeMillis() - keepDays * 24L * 3600_000L
        return db.delete(RecordSql.LOGS_TABLE, "ts < ?", arrayOf(cutoff.toString()))
    }

    @Synchronized
    fun clearLogs(): Int = db.delete(RecordSql.LOGS_TABLE, null, null)

    @Synchronized
    fun close() {
        runCatching { helper.close() }
    }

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
        const val DB_VERSION = 1
    }
}