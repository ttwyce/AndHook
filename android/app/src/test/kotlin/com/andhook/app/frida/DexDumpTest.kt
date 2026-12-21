package com.andhook.app.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.frida.DexDumpCollector
import com.andhook.app.core.frida.DexDumpScript
import com.andhook.app.core.frida.DexDumpStore
import com.andhook.app.core.hook.DexParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipFile

class DexDumpTest {

    private fun tmpDir(name: String): File = Files.createTempDirectory("andhook-$name").toFile()

    private fun sendMsg(payload: JSONObject): String =
        JSONObject().put("type", "send").put("payload", payload).toString()

    private fun dumpMsg(jobId: String, address: String, size: Int): String =
        sendMsg(JSONObject().put("type", "ah_dex_dump").put("jobId", jobId).put("address", address).put("size", size))

    private fun doneMsg(jobId: String, stats: JSONObject = JSONObject()): String =
        sendMsg(JSONObject().put("type", "ah_dex_dump_done").put("jobId", jobId).put("stats", stats))

    @Test fun scriptScansMemoryDexMagicAndEnforcesLimits() {
        val js = DexDumpScript.build("job-1")
        assertTrue(js.contains("Process.enumerateRanges"))
        assertTrue(js.contains("Memory.scanSync"))
        assertTrue(js.contains("64 65 78 0a 30 ?? ?? 00"))
        assertTrue(js.contains("0x12345678"))
        assertTrue(js.contains("ah_dex_dump_done"))
        assertTrue(js.contains("ah_dex_dump_error"))
        assertTrue(js.contains("\"job-1\""))
        assertTrue(js.contains("MAX_DEX = ${DexDumpScript.MAX_DEX_BYTES}"))
        assertFalse(js.contains("Java.perform"))
        assertFalse(js.contains("prelude"))
    }

    @Test fun collectorDeduplicatesValidatesAndWritesTempFiles() {
        val dir = tmpDir("collector")
        val stub = DexParser.DexFile(emptyList(), methodCount = 7, stringCount = 3)
        val collector = DexDumpCollector(
            jobId = "job1", pkg = "com.demo.one", pid = 4321, tempDir = dir,
            parseDex = { bytes -> if (String(bytes) == "good-dex") stub else throw DexParser.DexFormatException("bad") },
        )
        collector.onRawMessage(dumpMsg("job1", "0x1000", 8), "good-dex".toByteArray())
        // same bytes at a different address → duplicate content
        collector.onRawMessage(dumpMsg("job1", "0x2000", 8), "good-dex".toByteArray())
        // parser rejection
        collector.onRawMessage(dumpMsg("job1", "0x3000", 3), "bad".toByteArray())
        // wrong job id is ignored
        collector.onRawMessage(dumpMsg("other", "0x4000", 8), "good-dex".toByteArray())
        // missing binary data counts as invalid
        collector.onRawMessage(dumpMsg("job1", "0x5000", 8), null)
        collector.onRawMessage(doneMsg("job1", JSONObject().put("ranges", 10).put("found", 4).put("scannedBytes", 4096)), null)

        assertTrue(collector.awaitDone(1000))
        val r = collector.finish()
        assertTrue(r.ok)
        assertEquals("", r.error)
        assertEquals(1, r.files.size)
        val f = r.files[0]
        assertEquals(8L, f.size)
        assertEquals(0, f.classes)
        assertEquals(7, f.methods)
        assertEquals(DexDumpCollector.md5Hex("good-dex".toByteArray()), f.md5)
        assertTrue(File(f.tempPath).isFile)
        assertEquals("good-dex", File(f.tempPath).readText())
        assertEquals(1, r.stats["saved"])
        assertEquals(1, r.stats["duplicates"])
        assertEquals(2, r.stats["invalidDex"])
        assertEquals(10, r.stats["ranges"])
        assertEquals(4, r.stats["found"])
    }

    @Test fun collectorFailsOnScriptErrorOrTimeout() {
        val dir = tmpDir("collector-err")
        val c = DexDumpCollector("job2", "com.demo.one", 1, dir)
        c.onRawMessage(JSONObject().put("type", "error").put("description", "ReferenceError: boom").toString(), null)
        assertTrue(c.awaitDone(500))
        val r = c.finish()
        assertFalse(r.ok)
        assertTrue(r.error.contains("ReferenceError"))

        val dir2 = tmpDir("collector-timeout")
        val c2 = DexDumpCollector("job3", "com.demo.one", 1, dir2)
        assertFalse(c2.awaitDone(30))
        c2.fail("timeout")
        val r2 = c2.finish()
        assertFalse(r2.ok)
        assertEquals("timeout", r2.error)
    }

    @Test fun storeSavesListsParsesExportsAndDeletesBatches() {
        val root = tmpDir("store")
        val export = tmpDir("export")
        val store = DexDumpStore(root, export)
        val tmp = tmpDir("save")
        val dexBytes = buildDex()
        val dexFile = File(tmp, "dex_1.dex").apply { writeBytes(dexBytes) }
        val pid = 777
        val result = DexDumpCollector.DumpResult(
            jobId = "j", pkg = "com.demo.one", pid = pid, ok = true, error = "",
            durationMs = 123, stats = mapOf("ranges" to 5, "saved" to 1, "duplicates" to 0),
            files = listOf(DexDumpCollector.DumpFile(dexFile.absolutePath, dexBytes.size.toLong(),
                DexDumpCollector.md5Hex(dexBytes), 2, 4, "0x1000")),
            tempDir = tmp.absolutePath,
        )
        val saved = store.saveDump("com.demo.one", result)
        assertEquals(true, saved["ok"])
        assertEquals(1, saved["saved"])
        val batch = saved["batch"] as Map<*, *>
        assertTrue((batch["id"] as String).startsWith("b"))
        assertEquals(pid, batch["pid"])
        assertFalse("temp dir should be cleaned", tmp.exists())
        val dexes = batch["dexes"] as List<*>
        assertEquals(1, dexes.size)
        assertEquals("dex_1.dex", (dexes[0] as Map<*, *>)["file"])

        val listed = store.list("com.demo.one")
        val batches = listed["batches"] as List<*>
        assertEquals(1, batches.size)
        val listedDexes = (batches[0] as Map<*, *>)["dexes"] as List<*>
        assertEquals("dex_1.dex", (listedDexes[0] as Map<*, *>)["file"])
        assertEquals(2, (listedDexes[0] as Map<*, *>)["classes"])

        val parsed = store.parse("com.demo.one", batch["id"] as String, "dex_1.dex", "helper", 10)
        assertEquals(2, parsed["totalClasses"])
        assertEquals(4, parsed["totalMethods"])
        assertEquals(1, parsed["matched"])
        val classes = parsed["classes"] as List<*>
        assertEquals("com.demo.Helper", (classes[0] as Map<*, *>)["javaName"])

        val zip = store.zipBatch("com.demo.one", batch["id"] as String)
        assertTrue(zip.isFile)
        ZipFile(zip).use { z ->
            assertNotNull(z.getEntry("meta.json"))
            assertNotNull(z.getEntry("dex_1.dex"))
        }

        val deleted = store.delete("com.demo.one", batch["id"] as String)
        assertEquals(true, deleted["deleted"])
        assertEquals(0, (store.list("com.demo.one")["batches"] as List<*>).size)
    }

    @Test fun storeRejectsTraversalAndReportsEmptyRuns() {
        val root = tmpDir("store-bad")
        val export = tmpDir("export-bad")
        val store = DexDumpStore(root, export)
        try {
            store.delete("com.demo.one", "../evil")
            throw AssertionError("expected reject")
        } catch (e: CoreException) {
            assertEquals("INVALID_ARGUMENT", e.code)
        }
        val tmp = tmpDir("empty-run")
        val res = DexDumpCollector.DumpResult("j", "com.demo.one", 1, true, "", 12, emptyMap(), emptyList(), tmp.absolutePath)
        val saved = store.saveDump("com.demo.one", res)
        assertEquals(0, saved["saved"])
        assertEquals(null, saved["batch"])
        assertTrue((saved["message"] as String).contains("未在内存中找到"))
        assertFalse(tmp.exists())

        val failed = DexDumpCollector.DumpResult("j", "com.demo.one", 1, false, "扫描超时", 12, emptyMap(), emptyList(), tmpDir("fail-run").absolutePath)
        try {
            store.saveDump("com.demo.one", failed)
            throw AssertionError("expected failure")
        } catch (e: CoreException) {
            assertEquals("DEX_DUMP_FAILED", e.code)
        }
    }

    /** Tiny structurally valid DEX (same layout as DexParserTest) for store parse round-trip. */
    private fun buildDex(): ByteArray {
        val strings = listOf(
            "Lcom/demo/Test;", "Ljava/lang/Object;", "V", "add", "VII", "I", "count", "Lcom/demo/Helper;",
        )
        val types = listOf(0, 1, 2, 5, 7)
        val bytes = ByteArrayOutputStream()
        repeat(112) { bytes.write(0) }
        val stringDataOff = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            stringDataOff[i] = bytes.size()
            val b = ByteArrayOutputStream(); var x = s.length
            while (true) { if (x and 0x7F.inv() == 0) { b.write(x); break }; b.write((x and 0x7F) or 0x80); x = x ushr 7 }
            b.write(s.toByteArray(Charsets.UTF_8)); b.write(0)
            bytes.write(b.toByteArray())
        }
        while (bytes.size() % 4 != 0) bytes.write(0)
        val typeListOff = bytes.size()
        bytes.write(byteArrayOf(2, 0, 0, 0, 3, 0, 3, 0))
        while (bytes.size() % 4 != 0) bytes.write(0)
        val stringIdsOff = bytes.size()
        for (off in stringDataOff) bytes.write(byteArrayOf(off.toByte(), (off ushr 8).toByte(), (off ushr 16).toByte(), (off ushr 24).toByte()))
        val typeIdsOff = bytes.size()
        for (s in types) bytes.write(byteArrayOf(s.toByte(), 0, 0, 0))
        val protoIdsOff = bytes.size()
        fun u32b(v: Int) { bytes.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())) }
        u32b(2); u32b(2); u32b(0)
        u32b(4); u32b(2); u32b(typeListOff)
        val fieldIdsOff = bytes.size()
        bytes.write(byteArrayOf(0, 0, 3, 0)); u32b(6)
        val methodIdsOff = bytes.size()
        fun method(cls: Int, proto: Int, name: Int) {
            bytes.write(byteArrayOf(cls.toByte(), 0, proto.toByte(), 0)); u32b(name)
        }
        method(0, 0, 3); method(0, 1, 3); method(0, 0, 6); method(4, 0, 3)
        val classDataOff = bytes.size()
        run {
            val d = ByteArrayOutputStream()
            fun u(v: Int) { var x = v; while (true) { if (x and 0x7F.inv() == 0) { d.write(x); break }; d.write((x and 0x7F) or 0x80); x = x ushr 7 } }
            u(0); u(1); u(1); u(1); u(0); u(0x1); u(0); u(0x9); u(0); u(1); u(0x1); u(0)
            bytes.write(d.toByteArray())
        }
        while (bytes.size() % 4 != 0) bytes.write(0)
        val classDefsOff = bytes.size()
        fun classDef(cls: Int, superIdx: Int, dataOff: Int) {
            u32b(cls); u32b(0x1); u32b(superIdx); u32b(0); u32b(0xFFFFFFFF.toInt()); u32b(0); u32b(dataOff); u32b(0)
        }
        classDef(0, 1, classDataOff); classDef(4, 1, 0)
        val raw = bytes.toByteArray()
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        raw[0] = 'd'.code.toByte(); raw[1] = 'e'.code.toByte(); raw[2] = 'x'.code.toByte(); raw[3] = '\n'.code.toByte()
        raw[4] = '0'.code.toByte(); raw[5] = '3'.code.toByte(); raw[6] = '5'.code.toByte(); raw[7] = 0
        buf.putInt(0x20, raw.size); buf.putInt(0x24, 112); buf.putInt(0x28, 0x12345678)
        buf.putInt(0x38, strings.size); buf.putInt(0x3C, stringIdsOff)
        buf.putInt(0x40, types.size); buf.putInt(0x44, typeIdsOff)
        buf.putInt(0x48, 2); buf.putInt(0x4C, protoIdsOff)
        buf.putInt(0x50, 1); buf.putInt(0x54, fieldIdsOff)
        buf.putInt(0x58, 4); buf.putInt(0x5C, methodIdsOff)
        buf.putInt(0x60, 2); buf.putInt(0x64, classDefsOff)
        buf.putInt(0x68, classDataOff); buf.putInt(0x6C, classDataOff + 16)
        return raw
    }
}
