package com.andhook.app

import com.andhook.app.core.RecordQuery
import com.andhook.app.core.RecordSql
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordQueryTest {

    @Test
    fun emptyQueryMatchesEverything() {
        val w = RecordSql.where(RecordQuery())
        assertEquals("1=1", w.sql)
        assertTrue(w.args.isEmpty())
    }

    @Test
    fun whereClauseAssemblesFiltersAndArgsInOrder() {
        val q = RecordQuery(
            pkg = "com.demo.app",
            type = "HOOK_RESULT",
            keyword = "login",
            since = 100L,
            until = 200L,
            marked = true,
            script = "a.js",
            limit = 50,
            offset = 10,
        )
        val w = RecordSql.where(q)
        val parts = w.sql.split(" AND ")
        assertEquals("pkg = ?", parts[0])
        assertEquals("type = ?", parts[1])
        assertEquals("script = ?", parts[2])
        assertTrue(parts[3].startsWith("(") && parts[3].contains("class_name LIKE ?"))
        assertEquals("time >= ?", parts[4])
        assertEquals("time <= ?", parts[5])
        assertEquals("marked = ?", parts[6])
        assertEquals(
            listOf("com.demo.app", "HOOK_RESULT", "a.js") + List(6) { "%login%" } + listOf("100", "200", "1"),
            w.args,
        )
    }

    @Test
    fun keywordLikeWildcardsAreEscaped() {
        val w = RecordSql.where(RecordQuery(keyword = "50%_off\\x"))
        assertEquals("%50\\%\\_off\\\\x%", w.args[0])
        assertTrue(w.sql.contains("ESCAPE '\\'"))
    }

    @Test
    fun commaSeparatedTypesBecomeInClause() {
        val w = RecordSql.where(RecordQuery(type = "HOOK_RESULT, RECORD_RETURN , ERROR"))
        assertEquals("type IN (?,?,?)", w.sql)
        assertEquals(listOf("HOOK_RESULT", "RECORD_RETURN", "ERROR"), w.args)
    }

    @Test
    fun afterIdUsesCursorDirection() {
        val desc = RecordSql.where(RecordQuery(afterId = 99L, orderDesc = true))
        assertEquals("id < ?", desc.sql)
        assertEquals(listOf("99"), desc.args)

        val asc = RecordSql.where(RecordQuery(afterId = 99L, orderDesc = false))
        assertEquals("id > ?", asc.sql)
        assertEquals(listOf("99"), asc.args)
    }

    @Test
    fun beforeIdAliasAndMinIdCursors() {
        val q = RecordQuery.fromJson(JSONObject().put("beforeId", 42L).put("limit", 20))
        assertEquals(42L, q.afterId)
        val w = RecordSql.where(q)
        assertEquals("id < ?", w.sql)
        assertEquals(listOf("42"), w.args)

        val q2 = RecordQuery.fromJson(JSONObject().put("minId", 7L).put("desc", false))
        assertEquals(7L, q2.minId)
        assertFalse(q2.orderDesc)
        assertEquals("id > ?", RecordSql.where(q2).sql)
        assertEquals(listOf("7"), RecordSql.where(q2).args)
    }

    @Test
    fun selectOrdersAndPaginatesWithClampedLimits() {
        val sql = RecordSql.select(RecordQuery(pkg = "com.a", limit = 0, offset = -5))
        assertTrue(sql.sql.startsWith("SELECT ${RecordSql.COLUMNS} FROM records WHERE pkg = ? ORDER BY id DESC LIMIT ? OFFSET ?"))
        assertEquals(listOf("com.a", "1", "0"), sql.args)

        val big = RecordSql.select(RecordQuery(limit = 9999, offset = 20, orderDesc = false))
        assertTrue(big.sql.contains("ORDER BY id ASC LIMIT ? OFFSET ?"))
        assertEquals(listOf("500", "20"), big.args)
    }

    @Test
    fun countAndStatsQueries() {
        val c = RecordSql.count(RecordQuery(pkg = "com.a", type = "LOG"))
        assertEquals("SELECT COUNT(*) FROM records WHERE pkg = ? AND type = ?", c.sql)
        assertEquals(listOf("com.a", "LOG"), c.args)

        assertFalse(RecordSql.statsByType(null).sql.contains("WHERE"))
        assertEquals("SELECT type, COUNT(*) AS n FROM records WHERE pkg = ? GROUP BY type ORDER BY n DESC", RecordSql.statsByType("com.a").sql)
        assertTrue(RecordSql.statsByPkg().sql.contains("GROUP BY pkg"))
    }

    @Test
    fun logsQuerySupportsBeforeIdCursor() {
        val q = RecordSql.logsQuery(
            pkg = "com.demo.app", script = "a.js", level = "error", since = 100L, beforeId = 15400L, limit = 3,
        )
        assertEquals(
            "SELECT id, ts, pkg, script, level, message FROM logs WHERE pkg = ? AND script = ? AND level = ? AND ts >= ? AND id < ? ORDER BY id DESC LIMIT ?",
            q.sql,
        )
        assertEquals(listOf("com.demo.app", "a.js", "error", "100", "15400", "3"), q.args)

        val noCursor = RecordSql.logsQuery(limit = 20)
        assertEquals("SELECT id, ts, pkg, script, level, message FROM logs WHERE 1=1 ORDER BY id DESC LIMIT ?", noCursor.sql)
        assertEquals(listOf("20"), noCursor.args)

        val clamped = RecordSql.logsQuery(pkg = "com.a", beforeId = 5L, limit = 99999)
        assertEquals(listOf("com.a", "5", "1000"), clamped.args)
    }

    @Test
    fun sizeTrimDeleteAndUpdateStatements() {
        val size = RecordSql.sizeOf("com.a")
        assertTrue(size.sql.startsWith("SELECT COALESCE(SUM(LENGTH(params)"))
        assertEquals(listOf("com.a"), size.args)
        assertFalse(RecordSql.sizeAll().sql.contains("WHERE"))

        val oldest = RecordSql.oldestIds("com.a", 0)
        assertTrue(oldest.sql.endsWith("ORDER BY id ASC LIMIT ?"))
        assertEquals(listOf("com.a", "1"), oldest.args)

        val del = RecordSql.deleteByIds(3)
        assertEquals("DELETE FROM records WHERE id IN (?,?,?)", del.sql)

        assertEquals("DELETE FROM records", RecordSql.clear(null).sql)
        assertEquals("DELETE FROM records WHERE pkg = ?", RecordSql.clear("com.a").sql)

        val upd = RecordSql.updateState(marked = true, read = null, idCount = 2)
        assertEquals("UPDATE records SET marked = ? WHERE id IN (?,?)", upd.sql)
        assertEquals("SELECT 1", RecordSql.updateState(marked = null, read = null, idCount = 2).sql)
    }

    @Test
    fun queryParsesFromJsonWithDefaults() {
        val q = RecordQuery.fromJson(JSONObject("""{"pkg":" com.a ","keyword":"  ","limit":999,"marked":false,"afterId":5}"""))
        assertEquals("com.a", q.pkg)
        assertNull(q.keyword)
        assertEquals(500, q.limit)
        assertEquals(false, q.marked)
        assertEquals(5L, q.afterId)
        assertTrue(q.orderDesc)

        val empty = RecordQuery.fromJson(JSONObject())
        assertNull(empty.pkg)
        assertNull(empty.marked)
        assertEquals(100, empty.limit)
    }
}