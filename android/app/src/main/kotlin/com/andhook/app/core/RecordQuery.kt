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

    const val CREATE_LOGS = """
        CREATE TABLE IF NOT EXISTS logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            ts INTEGER NOT NULL DEFAULT 0,
            pkg TEXT NOT NULL DEFAULT '',
            script TEXT NOT NULL DEFAULT '',
            level TEXT NOT NULL DEFAULT 'info',
            message TEXT NOT NULL DEFAULT ''
        )
    """

    val INDEXES = listOf(
        "CREATE INDEX IF NOT EXISTS idx_records_pkg_time ON records(pkg, time)",
        "CREATE INDEX IF NOT EXISTS idx_records_pkg_type ON records(pkg, type)",
        "CREATE INDEX IF NOT EXISTS idx_records_time ON records(time)",
        "CREATE INDEX IF NOT EXISTS idx_logs_ts ON logs(ts)",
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

    /** Script/engine log list query; [beforeId] is a backward cursor (id < beforeId). */
    fun logsQuery(
        pkg: String? = null,
        script: String? = null,
        level: String? = null,
        since: Long = 0L,
        beforeId: Long = 0L,
        limit: Int = 200,
    ): Sql {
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
        if (beforeId > 0) {
            parts.add("id < ?")
            args.add(beforeId.toString())
        }
        val where = if (parts.isEmpty()) "1=1" else parts.joinToString(" AND ")
        val n = limit.coerceIn(1, 1000)
        args.add(n.toString())
        return Sql(
            "SELECT id, ts, pkg, script, level, message FROM $LOGS_TABLE WHERE $where ORDER BY id DESC LIMIT ?",
            args,
        )
    }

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