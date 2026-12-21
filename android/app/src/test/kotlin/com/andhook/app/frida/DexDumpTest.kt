package com.andhook.app.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.frida.DexDumpCollector
import com.andhook.app.core.frida.DexDumpScript
import com.andhook.app.core.frida.DexDumpStore
import com.andhook.app.core.frida.DexHeaderRepair
import com.andhook.app.core.frida.PackerProfiles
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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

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
        assertTrue(js.contains("70 00 00 00 78 56 34 12"))
        assertTrue(js.contains("70 00 00 00 12 34 56 78"))
        assertTrue(js.contains("Java.perform"))
        assertTrue(js.contains("BaseDexClassLoader"))
        assertTrue(js.contains("ah_dex_dump_done"))
        assertTrue(js.contains("ah_dex_dump_error"))
        assertTrue(js.contains("没有响应 Java VM 探测"))
        assertTrue(js.contains("\"job-1\""))
        assertTrue(js.contains("MAX_DEX = ${DexDumpScript.MAX_DEX_BYTES}"))
        assertTrue(js.contains("TOTAL_BUDGET = ${DexDumpScript.SCAN_BUDGET_MS}"))
        assertTrue(js.contains("deep: deep"))
        assertFalse(js.contains("prelude"))
    }

    @Test fun bangcleScriptAddsClassLoaderAppDataAndRepairDiagnostics() {
        val js = DexDumpScript.build("job-b", PackerProfiles.BANGCLE, "com.greenpoint.android.mc10086.activity")
        assertTrue(js.contains("var PKG = \"com.greenpoint.android.mc10086.activity\""))
        assertTrue(js.contains("Java.enumerateLoadedClasses"))
        assertTrue(js.contains("dalvik.system.InMemoryDexClassLoader"))
        assertTrue(js.contains("collectAppDataDexPaths"))
        assertTrue(js.contains("appDataDexFiles"))
        assertTrue(js.contains("mappedDexPaths"))
        assertTrue(js.contains("retryWithRepair"))
        assertTrue(js.contains("repairAttempts"))
        assertTrue(js.contains("rejectHeader"))
        assertTrue(js.contains("javaReady"))
        assertTrue(js.contains("artReady"))
        assertTrue(js.contains("javaGateTimedOut"))
        assertTrue(js.contains("JAVA_GATE_MS = ${DexDumpScript.JAVA_GATE_MS}"))
        assertTrue(js.contains("beginScan"))
        assertTrue(js.contains("setTimeout(function () { beginScan(collected); }, 0)"))
        assertTrue(js.contains("sendCandidate(hitPtr, realSize, true, 'repair')"))
        assertTrue(js.contains("deep = true"))
    }

    @Test fun statsLineIncludesJavaVmGateDiagnostics() {
        val line = DexDumpStore.statsLine(mapOf(
            "javaReady" to true,
            "artReady" to false,
            "javaGateTimedOut" to true,
            "ranges" to 0,
        ))
        assertTrue(line.contains("javaReady=true"))
        assertTrue(line.contains("artReady=false"))
        assertTrue(line.contains("javaGateTimedOut=true"))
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
        assertTrue((r.stats["firstInvalid"] as String).contains("parse failed"))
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

    @Test fun headerRepairRestoresWipedMagicAndChecksum() {
        val original = buildDex()
        val damaged = original.copyOf()
        // Wipe magic/version, header_size, endian tag, string_ids_off, file_size and checksum/signature.
        for (i in 0 until 8) damaged[i] = 0
        for (i in 8 until 12) damaged[i] = 0
        for (i in 12 until 32) damaged[i] = 0
        val buf = java.nio.ByteBuffer.wrap(damaged).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x20, 0)
        buf.putInt(0x24, 0)
        buf.putInt(0x28, 0)

        val repaired = DexHeaderRepair.repair(damaged)
        assertNotNull(repaired)
        val bytes = repaired!!
        assertEquals(original.size, bytes.size)
        assertEquals("dex\n035\u0000", String(bytes, 0, 8, Charsets.US_ASCII))
        val parsed = DexParser.parse(bytes)
        assertEquals(2, parsed.classes.size)
        assertEquals(4, parsed.methodCount)

        // Checksum must match Adler-32 over bytes[12..], signature SHA-1 over bytes[32..].
        val b2 = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val storedChecksum = b2.getInt(8)
        val adler = java.util.zip.Adler32().apply { update(bytes, 12, bytes.size - 12) }
        assertEquals(adler.value.toInt(), storedChecksum)
        val sha = java.security.MessageDigest.getInstance("SHA-1").digest(bytes.copyOfRange(32, bytes.size))
        assertTrue(sha.contentEquals(bytes.copyOfRange(12, 32)))
        // Truncated garbage cannot be repaired.
        assertEquals(null, DexHeaderRepair.repair(ByteArray(32)))
    }

    @Test fun collectorRepairsDeepCandidateBeforeSaving() {
        val dir = tmpDir("collector-deep")
        val collector = DexDumpCollector(jobId = "jobdeep", pkg = "com.demo.one", pid = 99, tempDir = dir)
        val damaged = buildDex().copyOf()
        for (i in 0 until 8) damaged[i] = 0
        val msg = sendMsg(JSONObject().put("type", "ah_dex_dump").put("jobId", "jobdeep")
            .put("address", "0x2000").put("size", damaged.size).put("deep", true))
        collector.onRawMessage(msg, damaged)
        val bad = ByteArray(200) { 0x41 }
        collector.onRawMessage(sendMsg(JSONObject().put("type", "ah_dex_dump").put("jobId", "jobdeep")
            .put("address", "0x3000").put("size", bad.size).put("deep", true)), bad)
        collector.onRawMessage(doneMsg("jobdeep", JSONObject().put("deepCandidates", 2)), null)
        assertTrue(collector.awaitDone(1000))
        val r = collector.finish()
        assertTrue(r.ok)
        assertEquals(1, r.files.size)
        assertEquals(1, r.stats["repaired"])
        assertEquals(2, r.files[0].classes)
        assertEquals(4, r.files[0].methods)
        assertEquals("dex\n035\u0000", String(File(r.files[0].tempPath).readBytes(), 0, 8, Charsets.US_ASCII))
        // One repaired candidate plus one garbage candidate rejected by repair.
        assertEquals(1, r.stats["invalidDex"])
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

    @Test fun storeMarksAutoDumpSourceAndDefaultsLegacyBatchesToManual() {
        val root = tmpDir("store-src")
        val export = tmpDir("export-src")
        val store = DexDumpStore(root, export)
        val tmp = tmpDir("save-src")
        val dexBytes = buildDex()
        val dexFile = File(tmp, "dex_1.dex").apply { writeBytes(dexBytes) }
        val result = DexDumpCollector.DumpResult(
            jobId = "j", pkg = "com.demo.one", pid = 42, ok = true, error = "",
            durationMs = 123, stats = mapOf("saved" to 1),
            files = listOf(DexDumpCollector.DumpFile(dexFile.absolutePath, dexBytes.size.toLong(),
                DexDumpCollector.md5Hex(dexBytes), 2, 4, "0x1000")),
            tempDir = tmp.absolutePath,
        )
        val saved = store.saveDump("com.demo.one", result, "auto")
        assertEquals("auto", saved["source"])
        val batch = saved["batch"] as Map<*, *>
        assertEquals("auto", batch["source"])
        val listed = store.list("com.demo.one")
        val listedBatch = (listed["batches"] as List<*>)[0] as Map<*, *>
        assertEquals("auto", listedBatch["source"])
        val zip = store.zipBatch("com.demo.one", batch["id"] as String)
        ZipFile(zip).use { z ->
            val meta = JSONObject(String(z.getInputStream(z.getEntry("meta.json")).readBytes(), Charsets.UTF_8))
            assertEquals("auto", meta.optString("source"))
        }
        // Manual default and legacy meta without source.
        val manualTmp = tmpDir("save-manual")
        val manualFile = File(manualTmp, "dex_1.dex").apply { writeBytes(dexBytes) }
        val manualRes = result.copy(files = listOf(DexDumpCollector.DumpFile(
            manualFile.absolutePath, dexBytes.size.toLong(), DexDumpCollector.md5Hex(dexBytes), 2, 4, "0x1000")),
            tempDir = manualTmp.absolutePath)
        val manual = store.saveDump("com.demo.two", manualRes)
        assertEquals("manual", manual["source"])
        // Remove source from batch meta and verify list() backfills manual.
        val metaFile = File(root, "com.demo.two/" + ((manual["batch"] as Map<*, *>)["id"] as String) + "/meta.json")
        val metaObj = JSONObject(metaFile.readText()).apply { remove("source") }
        metaFile.writeText(metaObj.toString())
        val legacy = (store.list("com.demo.two")["batches"] as List<*>)[0] as Map<*, *>
        assertEquals("manual", legacy["source"])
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

        // Partial results received before a timeout/error must still be saved.
        val partialTmp = tmpDir("partial-run")
        val dexBytes = buildDex()
        val partialFile = File(partialTmp, "dex_1.dex").apply { writeBytes(dexBytes) }
        val partial = DexDumpCollector.DumpResult(
            "j", "com.demo.one", 1, false, "扫描超时", 12,
            mapOf("timedOut" to true, "saved" to 1),
            listOf(DexDumpCollector.DumpFile(partialFile.absolutePath, dexBytes.size.toLong(),
                DexDumpCollector.md5Hex(dexBytes), 2, 4, "0x1000")),
            partialTmp.absolutePath,
        )
        val partialSaved = store.saveDump("com.demo.one", partial)
        assertEquals(1, partialSaved["saved"])
        assertTrue((partialSaved["message"] as String).contains("部分"))
        assertTrue((partialSaved["warning"] as String).contains("扫描超时"))
        assertFalse(partialTmp.exists())
    }

    private fun makeApk(name: String, entries: Map<String, ByteArray>): File {
        val f = File(tmpDir("apk"), name)
        ZipOutputStream(f.outputStream()).use { z ->
            for ((k, v) in entries) {
                z.putNextEntry(ZipEntry(k)); z.write(v); z.closeEntry()
            }
        }
        return f
    }

    @Test fun packerProfilesDetectBangcleAndOtherPackers() {
        val bang = makeApk("bang.apk", mapOf("lib/arm64-v8a/libDexHelper.so" to byteArrayOf(1)))
        val det = PackerProfiles.detect(listOf(bang))
        assertNotNull(det)
        assertEquals(PackerProfiles.BANGCLE, det!!.packer)
        assertEquals("梆梆加固企业版", det.label)
        assertTrue(det.evidence.any { it.contains("libDexHelper.so") })
        assertEquals(PackerProfiles.BANGCLE, PackerProfiles.resolveId(PackerProfiles.AUTO, det))
        assertEquals(PackerProfiles.QIHOO, PackerProfiles.resolveId("360", det))

        val free = makeApk("free.apk", mapOf("lib/armeabi/libSecShell.so" to byteArrayOf(1)))
        val freeDet = PackerProfiles.detect(listOf(free))
        assertEquals(PackerProfiles.BANGCLE, freeDet?.packer)
        assertEquals("梆梆加固", freeDet?.label)

        val q = makeApk("q.apk", mapOf("lib/arm64-v8a/libjiagu_a64.so" to byteArrayOf(1)))
        assertEquals(PackerProfiles.QIHOO, PackerProfiles.detect(listOf(q))?.packer)

        val manifestOnly = makeApk("m.apk", mapOf("AndroidManifest.xml" to "xx com.secneo.apkwrapper.H yy".toByteArray()))
        assertEquals("梆梆加固企业版", PackerProfiles.detect(listOf(manifestOnly))?.label)

        val plain = makeApk("plain.apk", mapOf("classes.dex" to byteArrayOf(1)))
        assertEquals(null, PackerProfiles.detect(listOf(plain)))
        assertEquals(PackerProfiles.SELF, PackerProfiles.resolveId(PackerProfiles.AUTO, null))
    }

    @Test fun bangcleScriptAddsCorruptMagicPassAndLongerBudget() {
        val base = DexDumpScript.build("job-a")
        assertTrue(base.contains("var BANGCLE = false;"))
        assertTrue(base.contains("TOTAL_BUDGET = 40000;"))
        assertFalse(base.contains("var PROFILE = \"bangcle\";"))

        val js = DexDumpScript.build("job-b", PackerProfiles.BANGCLE)
        assertTrue(js.contains("var PROFILE = \"bangcle\";"))
        assertTrue(js.contains("var BANGCLE = true;"))
        assertTrue(js.contains("corruptMagic: true"))
        assertTrue(js.contains("64 65 78 0a"))
        assertTrue(js.contains("TOTAL_BUDGET = ${DexDumpScript.BANGCLE_SCAN_BUDGET_MS};"))
        assertTrue(js.contains("STANDARD_BUDGET = ${DexDumpScript.BANGCLE_STANDARD_BUDGET_MS};"))
        assertTrue(js.contains(".test(lower")) // vdex/odex priority
    }

    @Test fun analyzeFlagsShellDexAndExtractedMethods() {
        val shellClass = DexParser.DexClass(
            "Lcom/secneo/apkwrapper/H;", "android.app.Application", 1,
            listOf(
                DexParser.DexMethod("a", "()V", 0, 0, hasCode = false),
                DexParser.DexMethod("nativeOne", "()V", 0x100, 1, hasCode = false),
                DexParser.DexMethod("hasCode", "()V", 0, 2, hasCode = true),
            ),
            emptyList(),
        )
        val shellDex = DexParser.DexFile(listOf(shellClass), 3, 5)
        val a = PackerProfiles.analyze(PackerProfiles.BANGCLE, shellDex)
        assertTrue(a.shell)
        assertEquals(1, a.shellClasses)
        assertEquals(1, a.stubMethods)

        val bizClass = DexParser.DexClass("Lcom/demo/App;", "android.app.Application", 1, emptyList(), emptyList())
        val biz = PackerProfiles.analyze(PackerProfiles.BANGCLE, DexParser.DexFile(listOf(bizClass), 0, 1))
        assertFalse(biz.shell)
        assertEquals(0, biz.stubMethods)
    }

    @Test fun collectorRecordsShellAndStubMetadata() {
        val dir = tmpDir("collector-shell")
        val shellClass = DexParser.DexClass(
            "Lcom/secneo/apkwrapper/H;", "android.app.Application", 1,
            listOf(DexParser.DexMethod("a", "()V", 0, 0, hasCode = false)), emptyList(),
        )
        val parsed = DexParser.DexFile(listOf(shellClass), 1, 1)
        val collector = DexDumpCollector(
            "jobs", "com.demo.one", 1, dir,
            parseDex = { parsed }, packer = PackerProfiles.BANGCLE,
        )
        collector.onRawMessage(dumpMsg("jobs", "0x1000", 5), "shell".toByteArray())
        collector.onRawMessage(doneMsg("jobs"), null)
        val r = collector.finish()
        assertEquals(PackerProfiles.BANGCLE, r.packer)
        assertEquals(1, r.files.size)
        assertTrue(r.files[0].shell)
        assertEquals(1, r.files[0].stubMethods)
        assertEquals(1, r.stats["shellDexes"])
        assertEquals(1, r.stats["stubMethods"])

        val store = DexDumpStore(tmpDir("root-s"), tmpDir("exp-s"))
        val saved = store.saveDump("com.demo.one", r)
        val batch = saved["batch"] as Map<*, *>
        assertEquals(PackerProfiles.BANGCLE, batch["packer"])
        assertEquals("梆梆", batch["packerLabel"])
        val dex = (batch["dexes"] as List<*>)[0] as Map<*, *>
        assertEquals(true, dex["shell"])
        assertEquals(1, dex["stubMethods"])
        assertTrue((saved["message"] as String).contains("疑似被抽取"))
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
