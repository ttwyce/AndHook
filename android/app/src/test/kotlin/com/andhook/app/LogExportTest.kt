package com.andhook.app

import com.andhook.app.core.LogEntry
import com.andhook.app.core.LogExport
import com.andhook.app.core.LogLevels
import com.andhook.app.core.LogSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogExportTest {
    @Test fun normalizesAllAliases() {
        assertEquals("debug", LogLevels.normalize("trace"))
        assertEquals("debug", LogLevels.normalize("VERBOSE"))
        assertEquals("info", LogLevels.normalize(null))
        assertEquals("info", LogLevels.normalize("notice"))
        assertEquals("warn", LogLevels.normalize("warning"))
        assertEquals("error", LogLevels.normalize("exception"))
        assertEquals("error", LogLevels.normalize("SEVERE"))
        assertEquals("fatal", LogLevels.normalize("critical"))
        assertEquals("fatal", LogLevels.normalize("assert"))
        assertEquals("fatal", LogLevels.normalize("wtf"))
        assertEquals(listOf("debug", "info", "warn", "error", "fatal"), LogLevels.ALL)
    }

    @Test fun fileNamesAreSafeAndDescriptive() {
        assertTrue(Regex("""andhook-com\.demo\.app-session-12-\d{8}-\d{6}\.txt""")
            .matches(LogExport.fileName("com.demo.app", 12L, "txt", 1700000000000L)))
        assertTrue(Regex("""andhook-com\.demo\.app-all-\d{8}-\d{6}\.jsonl""")
            .matches(LogExport.fileName("com.demo.app", null, "jsonl", 1700000000000L)))
        val weird = LogExport.fileName("../../a b:c", 1L, "txt", 1700000000000L)
        assertFalse(weird.contains("/"))
        assertFalse(weird.contains(" "))
        assertTrue(weird.startsWith("andhook-"))
    }

    @Test fun formatsSessionTxtWithMetadataAndContinuationLines() {
        val session = LogSession(
            id = 7, pkg = "com.demo.app", pid = 42, processName = "com.demo.app:push",
            startedAt = 1700000000000L, endedAt = 1700000010000L, endType = "CRASH",
            endReason = "signal 11", crashRecordId = 3, scripts = listOf("a.js", "b.js"),
        )
        val entries = listOf(
            LogEntry(id = 1, ts = 1700000001000L, pkg = "com.demo.app", sessionId = 7, pid = 42,
                script = "a.js", source = "script", level = "warn", message = "line1\nline2"),
            LogEntry(id = 2, ts = 1700000002000L, pkg = "com.demo.app", sessionId = 7, pid = 42,
                source = "session", level = "fatal", message = "crashed"),
        )
        val txt = LogExport.formatTxt("Demo App", "com.demo.app", session, entries, 1700000020000L)
        assertTrue(txt.contains("AndHook Session Log"))
        assertTrue(txt.contains("App: Demo App (com.demo.app)"))
        assertTrue(txt.contains("Session: #7  PID: 42  Process: com.demo.app:push"))
        assertTrue(txt.contains("Ended:") && txt.contains("(CRASH: signal 11)"))
        assertTrue(txt.contains("Scripts: a.js, b.js"))
        assertTrue(txt.contains("Crash record: #3"))
        assertTrue(txt.contains("WARN  [script:a.js] line1\n    line2"))
        assertTrue(txt.contains("FATAL [session] crashed"))
    }

    @Test fun formatsAppTxtOnceAndMarksSessionIds() {
        val entries = listOf(LogEntry(id = 1, ts = 1700000001000L, pkg = "com.demo.app",
            sessionId = 5, level = "info", script = "x.js", message = "hello"))
        val txt = LogExport.formatTxt("", "com.demo.app", null, entries, 1700000020000L)
        assertTrue(txt.contains("AndHook App Logs"))
        assertTrue(txt.contains("App: com.demo.app (com.demo.app)"))
        assertTrue(txt.contains("Logs: 1"))
        assertEquals(1, Regex("^Logs: ", RegexOption.MULTILINE).findAll(txt).count())
        assertTrue(txt.contains("hello"))
        assertTrue(txt.contains("INFO"))
        assertTrue(txt.contains("s#5"))
    }

    @Test fun formatsJsonlWithStructuredExtraWhenPossible() {
        val entries = listOf(
            LogEntry(id = 9, ts = 1700000001000L, pkg = "com.a", sessionId = 2, pid = 8,
                script = "a.js", source = "script", level = "error", message = "bad",
                extra = "{\"line\":3}"),
            LogEntry(id = 10, ts = 1700000002000L, pkg = "com.a", level = "info", message = "plain",
                extra = "not-json"),
        )
        val out = LogExport.formatJsonl(entries).trim().split('\n')
        assertEquals(2, out.size)
        val first = JSONObject(out[0])
        assertEquals(9L, first.getLong("id"))
        assertEquals(2L, first.getLong("sessionId"))
        assertEquals("error", first.getString("level"))
        assertEquals(3, first.getJSONObject("extra").getInt("line"))
        val second = JSONObject(out[1])
        assertEquals("not-json", second.getString("extra"))
        assertFalse(second.has("sessionId") && second.getLong("sessionId") != 0L)
    }

    @Test fun parsesScriptSnapshotsTolerantly() {
        assertEquals(listOf("a.js", "b.js"), LogExport.parseScripts("[\" a.js \",\"\",\"b.js\"]"))
        assertTrue(LogExport.parseScripts("").isEmpty())
        assertTrue(LogExport.parseScripts("not json").isEmpty())
        assertEquals(listOf("x.js"), LogExport.parseScripts("[\"x.js\",null,3]"))
    }
}
