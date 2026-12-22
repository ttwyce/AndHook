package com.andhook.app.frida

import com.andhook.app.core.frida.SessionExit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionExitTest {

    @Test
    fun crashRecordCarriesFullFridaCrashInfoAndScriptContext() {
        val crashJson = """
            {"reason":3,"crash":"SIGSEGV (signal 11)","crashPid":12345,
             "crashProcessName":"com.target.app","crashReport":"#00 pc 00001234 libfoo.so",
             "crashParameters":{"signal":11,"address":"0x0","fatal":true}}
        """.trimIndent()
        val details = SessionExit.buildRecord(
            pkg = "com.target.app",
            pid = 4321,
            sessionId = 99L,
            sessionCreatedAt = 1_000L,
            now = 3_500L,
            reason = 3,
            crashJson = crashJson,
            source = SessionExit.SOURCE_FRIDA_DETACH,
            scripts = listOf(
                SessionExit.ScriptSnapshot("a.js", loadedAt = 2_000L, ageMs = 1_500L, lastError = "boom", lastLogLevel = "error", lastLogMessage = "last line"),
                SessionExit.ScriptSnapshot("b.js", loadedAt = 2_500L, ageMs = 1_000L),
            ),
            lastError = "previous error",
            targetAlive = false,
            logcat = "F DEBUG: pid: 4321 >>> com.target.app <<<",
        )
        assertTrue(details.isCrash)
        assertEquals("CRASH", details.record.type)
        assertEquals("process_terminated", details.record.subType)
        assertTrue(details.record.result.contains("SIGSEGV"))
        assertTrue(details.record.stack.contains("libfoo.so"))
        assertEquals(4321, details.record.pid)
        assertEquals("com.target.app", details.record.pkg)
        val extra = JSONObject(details.record.extra)
        assertEquals("crash", extra.getString("event"))
        assertEquals("frida_detach", extra.getString("source"))
        assertEquals(3, extra.getInt("reason"))
        assertEquals("process_terminated", extra.getString("reasonName"))
        assertTrue(extra.getBoolean("isCrash"))
        assertEquals(12345, extra.getInt("crashPid"))
        assertEquals("com.target.app", extra.getString("crashProcessName"))
        assertEquals("SIGSEGV (signal 11)", extra.getString("crashSummary"))
        assertEquals(11, extra.getJSONObject("crashParameters").getInt("signal"))
        assertEquals("0x0", extra.getJSONObject("crashParameters").getString("address"))
        assertTrue(extra.getJSONObject("crashParameters").getBoolean("fatal"))
        assertEquals(99L, extra.getLong("sessionId"))
        assertEquals(2_500L, extra.getLong("sessionUptimeMs"))
        assertEquals(2, extra.getInt("scriptCount"))
        val scripts = extra.getJSONArray("scripts")
        assertEquals("a.js", scripts.getJSONObject(0).getString("name"))
        assertEquals(1_000L, scripts.getJSONObject(1).getLong("ageMs"))
        assertEquals("boom", scripts.getJSONObject(0).getString("lastError"))
        assertEquals("previous error", extra.getString("lastError"))
        assertFalse(extra.getBoolean("targetAliveAtDetach"))
        assertTrue(extra.getString("logcat").contains("pid: 4321"))
    }

    @Test
    fun processTerminatedWithoutCrashSummaryIsExit() {
        val details = SessionExit.buildRecord(
            pkg = "com.target.app", pid = 10, sessionId = 1, sessionCreatedAt = 1000, now = 2000,
            reason = 3, crashJson = "{}", source = SessionExit.SOURCE_FRIDA_DETACH, scripts = emptyList(),
        )
        assertFalse(details.isCrash)
        assertEquals("EXIT", details.record.type)
        assertEquals("process_terminated", details.record.subType)
        assertTrue(details.record.result.contains("进程已退出"))
        assertEquals("", details.record.stack)
        val extra = JSONObject(details.record.extra)
        assertEquals("exit", extra.getString("event"))
        assertFalse(extra.getBoolean("isCrash"))
    }

    @Test
    fun connectionTerminatedIsNeverClassifiedAsCrash() {
        assertFalse(SessionExit.isCrashDetach(4, "SIGSEGV"))
        val details = SessionExit.buildRecord(
            pkg = "com.target.app", pid = 10, sessionId = 1, sessionCreatedAt = 1000, now = 2000,
            reason = 4, crashJson = """{"crash":"SIGSEGV"}""",
            source = SessionExit.SOURCE_FRIDA_DETACH, scripts = emptyList(),
        )
        assertEquals("EXIT", details.record.type)
        assertEquals("connection_terminated", details.record.subType)
        assertTrue(details.record.result.contains("Frida 连接断开"))
    }

    @Test
    fun watcherProcessGoneAndDeadSessionSourcesAreRecordedAsExit() {
        val gone = SessionExit.buildRecord(
            pkg = "com.a", pid = 7, sessionId = 2, sessionCreatedAt = 1000, now = 5000,
            reason = 3, crashJson = "{}", source = SessionExit.SOURCE_WATCHER_PROCESS_GONE, scripts = emptyList(),
        )
        assertEquals("EXIT", gone.record.type)
        assertEquals("process_gone", gone.record.subType)
        assertEquals("watcher_process_gone", JSONObject(gone.record.extra).getString("source"))
        assertEquals("目标进程已退出（进程消失）", gone.record.result)

        val dead = SessionExit.buildRecord(
            pkg = "com.a", pid = 7, sessionId = 2, sessionCreatedAt = 1000, now = 5000,
            reason = 4, crashJson = "{}", source = SessionExit.SOURCE_WATCHER_SESSION_DEAD, scripts = emptyList(),
        )
        assertEquals("EXIT", dead.record.type)
        assertEquals("session_dead", dead.record.subType)
        assertTrue(dead.record.result.contains("会话已失效"))
    }

    @Test
    fun longCrashReportAndLogcatAreTruncated() {
        val longReport = "R".repeat(20_000)
        val longLogcat = "L".repeat(10_000)
        val details = SessionExit.buildRecord(
            pkg = "com.a", pid = 1, sessionId = 1, sessionCreatedAt = 1000, now = 2000,
            reason = 3,
            crashJson = JSONObject().put("crash", "SIGABRT").put("crashReport", longReport).toString(),
            source = SessionExit.SOURCE_FRIDA_DETACH, scripts = emptyList(), logcat = longLogcat,
        )
        val extra = JSONObject(details.record.extra)
        assertTrue(extra.getString("crashReport").contains("truncated"))
        assertTrue(extra.getString("crashReport").length < 17_000)
        assertTrue(extra.getString("logcat").contains("truncated"))
        assertTrue(extra.getString("logcat").length < 9_000)
        assertTrue(details.record.stack.length < 17_000)
    }

    @Test
    fun malformedCrashJsonFallsBackToEmptyCrashInfo() {
        val info = SessionExit.parseCrashInfo("not-json")
        assertEquals("", info.summary)
        assertEquals("", info.report)
        assertEquals(0, info.pid)
        assertEquals("", info.processName)
        assertEquals(0, info.parameters.length())
        // A null crash summary in JSON is treated as empty, not the string "null".
        assertEquals("", SessionExit.parseCrashInfo("""{"crash":null}""").summary)
    }

    @Test
    fun oversizedCrashParametersStayValidJson() {
        val params = JSONObject().put("blob", "x".repeat(5_000))
        val truncated = SessionExit.truncateJsonObject(params, 1_000)
        assertTrue(truncated.getBoolean("truncated"))
        assertTrue(truncated.getString("raw").length == 1_000)
    }

    @Test
    fun detachReasonNamesMatchFridaEnum() {
        assertEquals("application_requested", SessionExit.detachReasonName(1))
        assertEquals("process_replaced", SessionExit.detachReasonName(2))
        assertEquals("process_terminated", SessionExit.detachReasonName(3))
        assertEquals("connection_terminated", SessionExit.detachReasonName(4))
        assertEquals("device_lost", SessionExit.detachReasonName(5))
        assertEquals("unknown(9)", SessionExit.detachReasonName(9))
    }
}
