package com.andhook.app

import com.andhook.app.core.ScriptLog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptLogTest {

    @Test
    fun consoleLogBecomesLogLineOnly() {
        val p = ScriptLog.parse("""{"type":"log","level":"info","payload":"hello from qjs"}""")
        assertNull(p.record)
        assertEquals("hello from qjs", p.log?.message)
        assertEquals("info", p.log?.level)
        assertEquals("debug", ScriptLog.parse("""{"type":"log","level":"trace","payload":"t"}""").log?.level)
        assertEquals("warn", ScriptLog.parse("""{"type":"log","level":"warning","payload":"w"}""").log?.level)
        assertEquals("error", ScriptLog.parse("""{"type":"log","level":"severe","payload":"e"}""").log?.level)
        assertEquals("fatal", ScriptLog.parse("""{"type":"log","level":"wtf","payload":"f"}""").log?.level)

        val warn = ScriptLog.parse("""{"type":"log","level":"warning","payload":"careful"}""")
        assertEquals("warn", warn.log?.level)

        val objPayload = ScriptLog.parse("""{"type":"log","level":"debug","payload":{"a":1}}""")
        assertEquals("{\"a\":1}", objPayload.log?.message)
        assertEquals("debug", objPayload.log?.level)
    }

    @Test
    fun runtimeErrorBecomesErrorRecordAndLog() {
        val raw = """{"type":"error","description":"boom","stack":"Error: boom\n    at <anonymous> (x.js:1)","fileName":"x.js","lineNumber":7,"columnNumber":3}"""
        val p = ScriptLog.parse(raw)
        val rec = p.record!!
        assertEquals("ERROR", rec.type)
        assertEquals("script", rec.subType)
        assertEquals("boom", rec.result)
        assertTrue(rec.stack.contains("Error: boom"))
        val extra = JSONObject(rec.extra)
        assertEquals("x.js", extra.getString("fileName"))
        assertEquals(7, extra.getInt("lineNumber"))
        assertEquals("error", p.log?.level)
        assertTrue(p.log!!.message.contains("boom"))
    }

    @Test
    fun sendHookResultMapsAllRecordFields() {
        val raw = """{"type":"send","payload":{"type":"HOOK_RESULT","className":"com.a.B","methodName":"f","params":[1,"x"],"result":"42","desc":"my hook"}}"""
        val p = ScriptLog.parse(raw)
        assertNull(p.log)
        val rec = p.record!!
        assertEquals("HOOK_RESULT", rec.type)
        assertEquals("com.a.B", rec.className)
        assertEquals("f", rec.methodName)
        assertEquals("[1,\"x\"]", rec.params)
        assertEquals("42", rec.result)
        assertEquals("my hook", JSONObject(rec.extra).getString("desc"))
    }

    @Test
    fun sendDataBytesAreKeptAsBase64InExtra() {
        val raw = """{"type":"send","payload":{"type":"HOOK_PARAM","className":"C","methodName":"m"}}"""
        val bytes = byteArrayOf(0x01, 0x02, 0x03)
        val p = ScriptLog.parse(raw, bytes)
        assertEquals("AQID", JSONObject(p.record!!.extra).getString("dataBase64"))
    }

    @Test
    fun sendStringPayloadIsAlsoLogged() {
        val p = ScriptLog.parse("""{"type":"send","payload":"plain text"}""")
        assertEquals("LOG", p.record?.type)
        assertEquals("plain text", p.record?.result)
        assertEquals("plain text", p.log?.message)
    }

    @Test
    fun sendLogObjectCarriesMessageAndLevel() {
        val p = ScriptLog.parse("""{"type":"send","payload":{"type":"LOG","level":"warn","message":"low battery","subType":"native"}}""")
        assertEquals("LOG", p.record?.type)
        assertEquals("native", p.record?.subType)
        assertEquals("low battery", p.log?.message)
        assertEquals("warn", p.log?.level)
    }

    @Test
    fun sendNetObjectIsRoutedToNetCapture() {
        val p = ScriptLog.parse("""{"type":"send","payload":{"type":"NET","method":"GET","url":"https://example.com/api","body":"abc"}}""")
        assertNull(p.record)
        assertNull(p.log)
        assertNotNull(p.net)
        assertEquals("GET", p.net!!.getString("method"))
        assertEquals("https://example.com/api", p.net!!.getString("url"))
    }

    @Test
    fun rawPayloadWithoutEnvelopeIsAcceptedAndNonJsonFallsBackToLog() {
        val rec = ScriptLog.parse("""{"type":"RECORD_FIELD","className":"X","fieldName":"f","result":"v"}""")
        assertEquals("RECORD_FIELD", rec.record?.type)
        assertEquals("X", rec.record?.className)
        assertEquals("f", rec.record?.fieldName)
        assertEquals("v", rec.record?.result)

        val junk = ScriptLog.parse("not json at all")
        assertEquals("LOG", junk.record?.type)
        assertEquals("info", junk.log?.level)
        assertEquals("not json at all", junk.log?.message)
    }

    @Test
    fun readyProbeLogsWithoutRecordAndFailureCreatesErrorRecord() {
        val ok = ScriptLog.parse("""{"type":"send","payload":{"type":"__AH_READY","stage":"generated","ok":true,"detail":"hooks installed 2/2"}}""")
        assertNull(ok.record)
        assertEquals("info", ok.log?.level)
        assertTrue(ok.log!!.message.contains("hooks installed 2/2"))

        val bad = ScriptLog.parse("""{"type":"send","payload":{"type":"__AH_READY","stage":"generated","ok":false,"detail":"no matching overload: f(java.lang.String)"}}""")
        assertEquals("error", bad.log?.level)
        val rec = bad.record!!
        assertEquals("ERROR", rec.type)
        assertEquals("ready", rec.subType)
        assertTrue(rec.result.contains("no matching overload"))
    }

    @Test
    fun extensionStatusMapsToRecordAndLog() {
        val ok = ScriptLog.parse("""{"type":"send","payload":{"type":"EXT_STATUS","ok":true,"result":"成功安装 8 项"}}""")
        assertEquals("EXT_STATUS", ok.record?.type)
        assertEquals("success", ok.record?.subType)
        assertEquals("成功安装 8 项", ok.record?.result)
        assertEquals("info", ok.log?.level)
        assertTrue(ok.log!!.message.contains("成功安装 8 项"))

        val bad = ScriptLog.parse("""{"type":"send","payload":{"type":"EXT_STATUS","ok":false,"result":"未启用具体扩展 Hook"}}""")
        assertEquals("EXT_STATUS", bad.record?.type)
        assertEquals("failed", bad.record?.subType)
        assertEquals("error", bad.log?.level)
        assertTrue(bad.log!!.message.contains("未启用具体扩展 Hook"))
    }
}
