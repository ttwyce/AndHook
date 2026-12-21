package com.andhook.app.core.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.toMap
import com.andhook.app.core.hook.DexParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Frida JS source used for one-shot in-memory DEX scanning. */
object DexDumpScript {
    const val MAX_DEX_BYTES = 32 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 96 * 1024 * 1024
    const val MAX_FILES = 40
    const val MAX_RANGE_BYTES = 512L * 1024 * 1024

    fun build(jobId: String): String {
        val id = JSONObject.quote(jobId)
        return """
(function () {
  var jobId = $id;
  var MAX_DEX = $MAX_DEX_BYTES;
  var MAX_TOTAL = $MAX_TOTAL_BYTES;
  var MAX_FILES = $MAX_FILES;
  var MAX_RANGE = $MAX_RANGE_BYTES;
  var stats = {
    ranges: 0, scannedBytes: 0, skippedRanges: 0, skippedLargeRanges: 0,
    found: 0, sent: 0, sentBytes: 0, truncated: 0, invalid: 0, errors: 0
  };
  var seen = {};
  var sentFiles = 0;
  var sentBytes = 0;
  function badTable(off, count, entry, fileSize) {
    if (count === 0) return false;
    return off < 0x70 || off + count * entry > fileSize;
  }
  function isSkippedFile(path) {
    if (!path) return false;
    var p = String(path).toLowerCase();
    return /\.(so|art|oat|vdex|odex|apk|jar|zip|ttf|otf|png|jpe?g|webp|mp4|mp3|db|sqlite)$/.test(p);
  }
  function checkHit(hitPtr, rangeEnd) {
    try {
      if (hitPtr.add(112).compare(rangeEnd) > 0) { stats.invalid++; return; }
      var b4 = hitPtr.add(4).readU8(), b5 = hitPtr.add(5).readU8(), b6 = hitPtr.add(6).readU8();
      if (b4 < 0x30 || b4 > 0x39 || b5 < 0x30 || b5 > 0x39 || b6 < 0x30 || b6 > 0x39) { stats.invalid++; return; }
      var ver = (b4 - 0x30) * 100 + (b5 - 0x30) * 10 + (b6 - 0x30);
      if (ver < 35 || ver > 41) { stats.invalid++; return; }
      var fileSize = hitPtr.add(0x20).readU32();
      var headerSize = hitPtr.add(0x24).readU32();
      var endian = hitPtr.add(0x28).readU32();
      if (endian !== 0x12345678 || headerSize < 0x70 || fileSize < 0x70) { stats.invalid++; return; }
      if (headerSize > fileSize) { stats.invalid++; return; }
      var strSize = hitPtr.add(0x38).readU32(), strOff = hitPtr.add(0x3c).readU32();
      var typeSize = hitPtr.add(0x40).readU32(), typeOff = hitPtr.add(0x44).readU32();
      var protoSize = hitPtr.add(0x48).readU32(), protoOff = hitPtr.add(0x4c).readU32();
      var fieldSize = hitPtr.add(0x50).readU32(), fieldOff = hitPtr.add(0x54).readU32();
      var methodSize = hitPtr.add(0x58).readU32(), methodOff = hitPtr.add(0x5c).readU32();
      var classDefsSize = hitPtr.add(0x60).readU32(), classDefsOff = hitPtr.add(0x64).readU32();
      if (strSize <= 0 || typeSize <= 0 || classDefsSize <= 0) { stats.invalid++; return; }
      if (badTable(strOff, strSize, 4, fileSize) || badTable(typeOff, typeSize, 4, fileSize)) { stats.invalid++; return; }
      if (badTable(protoOff, protoSize, 12, fileSize) || badTable(fieldOff, fieldSize, 8, fileSize)) { stats.invalid++; return; }
      if (badTable(methodOff, methodSize, 8, fileSize) || badTable(classDefsOff, classDefsSize, 32, fileSize)) { stats.invalid++; return; }
      if (fileSize > MAX_DEX) { stats.truncated++; return; }
      if (hitPtr.add(fileSize).compare(rangeEnd) > 0) { stats.invalid++; return; }
      var key = hitPtr.toString() + ':' + fileSize;
      if (seen[key]) return;
      seen[key] = true;
      if (sentFiles >= MAX_FILES || sentBytes + fileSize > MAX_TOTAL) { stats.truncated++; return; }
      var bytes = Memory.readByteArray(hitPtr, fileSize);
      if (!bytes) { stats.errors++; return; }
      send({ type: 'ah_dex_dump', jobId: jobId, address: hitPtr.toString(), size: fileSize }, bytes);
      sentFiles++;
      sentBytes += fileSize;
      stats.sent = sentFiles;
      stats.sentBytes = sentBytes;
    } catch (e) {
      stats.errors++;
    }
  }
  function scanRange(range) {
    var size = range.size;
    if (size < 0x70) return;
    var file = range.file;
    if (file && file.path && isSkippedFile(file.path)) { stats.skippedRanges++; return; }
    if (size > MAX_RANGE) { stats.skippedLargeRanges++; stats.skippedRanges++; return; }
    stats.ranges++;
    stats.scannedBytes += size;
    var hits;
    try {
      hits = Memory.scanSync(range.base, size, '64 65 78 0a 30 ?? ?? 00');
    } catch (e) {
      stats.errors++;
      return;
    }
    var end = range.base.add(size);
    for (var i = 0; i < hits.length; i++) {
      stats.found++;
      checkHit(hits[i].address, end);
    }
  }
  try {
    var ranges = [];
    try { ranges = ranges.concat(Process.enumerateRanges({ protection: 'r--', coalesce: false })); }
    catch (e) { try { ranges = ranges.concat(Process.enumerateRanges('r--')); } catch (_) {} }
    try { ranges = ranges.concat(Process.enumerateRanges({ protection: 'rw-', coalesce: false })); }
    catch (e) { try { ranges = ranges.concat(Process.enumerateRanges('rw-')); } catch (_) {} }
    for (var r = 0; r < ranges.length; r++) scanRange(ranges[r]);
  } catch (e) {
    stats.errors++;
    try { send({ type: 'ah_dex_dump_error', jobId: jobId, error: String(e) + (e && e.stack ? '\n' + e.stack : '') }); } catch (_) {}
    try { send({ type: 'ah_dex_dump_done', jobId: jobId, stats: stats }); } catch (_) {}
    return;
  }
  send({ type: 'ah_dex_dump_done', jobId: jobId, stats: stats });
})();
""".trimIndent()
    }
}

/**
 * Collects binary DEX files sent by [DexDumpScript] over Frida's script-message
 * channel on the GLib callback thread, validates them with [DexParser] and writes
 * deduplicated temp files. `awaitDone` is called from the facade executor.
 */
class DexDumpCollector(
    val jobId: String,
    val pkg: String,
    val pid: Int,
    val tempDir: File,
    private val maxTotalBytes: Long = DexDumpScript.MAX_TOTAL_BYTES.toLong(),
    private val maxFiles: Int = DexDumpScript.MAX_FILES,
    private val parseDex: (ByteArray) -> DexParser.DexFile = { DexParser.parse(it) },
) {
    data class DumpFile(
        val tempPath: String,
        val size: Long,
        val md5: String,
        val classes: Int,
        val methods: Int,
        val address: String,
    )

    data class DumpResult(
        val jobId: String,
        val pkg: String,
        val pid: Int,
        val ok: Boolean,
        val error: String,
        val durationMs: Long,
        val stats: Map<String, Any?>,
        val files: List<DumpFile>,
        val tempDir: String,
    )

    private val lock = Any()
    private val done = CountDownLatch(1)
    private val files = ArrayList<DumpFile>()
    private val hashes = HashSet<String>()
    private var savedBytes = 0L
    private var duplicates = 0
    private var invalidDex = 0
    private var writeErrors = 0
    private var jsStats: JSONObject = JSONObject()
    private val startedAt = System.currentTimeMillis()

    @Volatile
    var error: String = ""
        private set

    @Volatile
    var doneReceived: Boolean = false
        private set

    fun awaitDone(timeoutMs: Long): Boolean = done.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)

    fun fail(message: String) {
        synchronized(lock) {
            if (error.isBlank()) error = message.take(800)
        }
        done.countDown()
    }

    /** Called directly from the Frida GLib callback thread — must never block on the facade executor. */
    fun onRawMessage(message: String, data: ByteArray?) {
        val obj = runCatching { JSONObject(message) }.getOrNull() ?: return
        val topType = obj.optString("type", "")
        if (topType == "error") {
            fail(obj.optString("description", "脱壳脚本执行错误"))
            return
        }
        val payload = obj.optJSONObject("payload") ?: obj
        when (payload.optString("type", "")) {
            "ah_dex_dump" -> onDex(payload, data)
            "ah_dex_dump_error" -> fail(payload.optString("error", "脱壳脚本执行失败"))
            "ah_dex_dump_done" -> {
                synchronized(lock) {
                    jsStats = payload.optJSONObject("stats") ?: JSONObject()
                    doneReceived = true
                }
                done.countDown()
            }
        }
    }

    private fun onDex(payload: JSONObject, data: ByteArray?) {
        if (payload.optString("jobId", "") != jobId) return
        if (data == null || data.isEmpty()) {
            synchronized(lock) { invalidDex++ }
            return
        }
        val address = payload.optString("address", "")
        val md5 = md5Hex(data)
        synchronized(lock) {
            if (md5 in hashes) {
                duplicates++
                return
            }
            if (files.size >= maxFiles || savedBytes + data.size > maxTotalBytes) {
                duplicates++ // count as not saved; JS already tracks truncation
                return
            }
            val parsed = try {
                parseDex(data)
            } catch (t: Throwable) {
                invalidDex++
                return
            }
            try {
                if (!tempDir.exists() && !tempDir.mkdirs()) throw java.io.IOException("无法创建临时目录")
                val out = File(tempDir, "dex_${files.size + 1}.dex")
                out.writeBytes(data)
                files.add(DumpFile(out.absolutePath, data.size.toLong(), md5, parsed.classes.size, parsed.methodCount, address))
                hashes.add(md5)
                savedBytes += data.size
            } catch (t: Throwable) {
                writeErrors++
            }
        }
    }

    fun finish(): DumpResult {
        val stats = LinkedHashMap<String, Any?>()
        synchronized(lock) {
            val keys = jsStats.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                stats[k] = jsStats.opt(k)
            }
            stats["saved"] = files.size
            stats["duplicates"] = duplicates
            stats["invalidDex"] = invalidDex
            stats["writeErrors"] = writeErrors
            stats["savedBytes"] = savedBytes
        }
        val err = error
        return DumpResult(
            jobId = jobId,
            pkg = pkg,
            pid = pid,
            ok = err.isBlank() && doneReceived,
            error = err,
            durationMs = System.currentTimeMillis() - startedAt,
            stats = stats,
            files = synchronized(lock) { files.toList() },
            tempDir = tempDir.absolutePath,
        )
    }

    companion object {
        fun md5Hex(bytes: ByteArray): String {
            val d = MessageDigest.getInstance("MD5").digest(bytes)
            val sb = StringBuilder(d.size * 2)
            for (b in d) sb.append("%02x".format(b.toInt() and 0xFF))
            return sb.toString()
        }
    }
}

/** Persists dumped DEX batches under `<filesDir>/dex_dump/<pkg>/<batchId>/` and reads/parses them. */
class DexDumpStore(private val rootDir: File, private val exportDir: File) {
    private val pkgRe = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val batchRe = Regex("^b[0-9a-z]{4,40}$")
    private val fileRe = Regex("^dex_\\d{1,4}\\.dex$")

    private fun validPkg(pkg: String): String {
        if (!pkgRe.matches(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        return pkg
    }

    private fun batchDir(pkg: String, batchId: String): File {
        if (!batchRe.matches(batchId)) throw CoreException("INVALID_ARGUMENT", "invalid dump batch: $batchId")
        return File(File(rootDir, validPkg(pkg)), batchId)
    }

    fun saveDump(pkg: String, r: DexDumpCollector.DumpResult): Map<String, Any?> {
        validPkg(pkg)
        val tmpDir = File(r.tempDir)
        try {
            if (!r.ok) {
                throw CoreException(
                    "DEX_DUMP_FAILED",
                    r.error.ifBlank { "脱壳失败" },
                    "请确认目标应用正在运行且已成功注入；可查看软件内日志了解详情",
                )
            }
            if (r.files.isEmpty()) {
                return mapOf(
                    "ok" to true,
                    "saved" to 0,
                    "batch" to null,
                    "stats" to r.stats,
                    "durationMs" to r.durationMs,
                    "message" to "扫描完成，但未在内存中找到可导出的 DEX",
                )
            }
            val pkgDir = File(rootDir, pkg)
            if (!pkgDir.exists() && !pkgDir.mkdirs()) throw CoreException("DEX_DUMP_SAVE_FAILED", "无法创建脱壳目录")
            var batchId = "b" + java.lang.Long.toString(System.currentTimeMillis(), 36)
            var suffix = 0
            while (File(pkgDir, batchId).exists()) {
                suffix++
                batchId = "b" + java.lang.Long.toString(System.currentTimeMillis(), 36) + suffix.toString(36)
            }
            val dir = File(pkgDir, batchId)
            if (!dir.mkdirs()) throw CoreException("DEX_DUMP_SAVE_FAILED", "无法创建批次目录")
            try {
                val dexArr = JSONArray()
                for ((idx, f) in r.files.withIndex()) {
                    val src = File(f.tempPath)
                    if (!src.exists()) continue
                    val name = "dex_${idx + 1}.dex"
                    val dst = File(dir, name)
                    if (!src.renameTo(dst)) src.copyTo(dst, overwrite = true)
                    dexArr.put(JSONObject().apply {
                        put("file", name)
                        put("size", f.size)
                        put("md5", f.md5)
                        put("classes", f.classes)
                        put("methods", f.methods)
                        put("address", f.address)
                    })
                }
                val statsObj = JSONObject()
                for ((k, v) in r.stats) statsObj.put(k, v)
                val meta = JSONObject().apply {
                    put("id", batchId)
                    put("pkg", pkg)
                    put("pid", r.pid)
                    put("createdAt", System.currentTimeMillis())
                    put("durationMs", r.durationMs)
                    put("stats", statsObj)
                    put("totalBytes", dexArr.length().let { n -> (0 until n).sumOf { dexArr.getJSONObject(it).optLong("size") } })
                    put("dexes", dexArr)
                }
                File(dir, "meta.json").writeText(meta.toString(2))
                pruneBatches(pkgDir)
                return mapOf(
                    "ok" to true,
                    "saved" to dexArr.length(),
                    "batch" to meta.toMap(),
                    "stats" to r.stats,
                    "durationMs" to r.durationMs,
                    "message" to "已提取 ${dexArr.length()} 个 DEX",
                )
            } catch (t: Throwable) {
                dir.deleteRecursively()
                if (t is CoreException) throw t
                throw CoreException("DEX_DUMP_SAVE_FAILED", t.message ?: "保存脱壳结果失败")
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun pruneBatches(pkgDir: File) {
        val dirs = pkgDir.listFiles { f -> f.isDirectory && batchRe.matches(f.name) } ?: return
        val sorted = dirs.sortedByDescending { readMeta(it)?.optLong("createdAt") ?: it.lastModified() }
        sorted.drop(MAX_BATCHES).forEach { runCatching { it.deleteRecursively() } }
    }

    private fun readMeta(dir: File): JSONObject? {
        val f = File(dir, "meta.json")
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    fun list(pkg: String): Map<String, Any?> {
        val pkgDir = File(rootDir, validPkg(pkg))
        val dirs = pkgDir.listFiles { f -> f.isDirectory && batchRe.matches(f.name) } ?: emptyArray()
        val batches = dirs.mapNotNull { dir ->
            readMeta(dir)?.let { meta ->
                // Only expose files that still exist.
                val dexes = meta.optJSONArray("dexes") ?: JSONArray()
                val kept = JSONArray()
                for (i in 0 until dexes.length()) {
                    val d = dexes.optJSONObject(i) ?: continue
                    val name = d.optString("file")
                    if (fileRe.matches(name) && File(dir, name).isFile) kept.put(d)
                }
                meta.put("dexes", kept)
                meta.toMap()
            }
        }.sortedByDescending { (it["createdAt"] as? Number)?.toLong() ?: 0L }
        return mapOf("pkg" to pkg, "batches" to batches)
    }

    fun parse(pkg: String, batchId: String, file: String, query: String, limit: Int): Map<String, Any?> {
        if (!fileRe.matches(file)) throw CoreException("INVALID_ARGUMENT", "invalid dex file: $file")
        val dir = batchDir(pkg, batchId)
        val dexFile = File(dir, file)
        if (!dexFile.isFile) throw CoreException("DEX_NOT_FOUND", "脱壳文件不存在：$file", "可能已被删除，请重新脱壳")
        val bytes = try {
            dexFile.readBytes()
        } catch (t: Throwable) {
            throw CoreException("DEX_READ_FAILED", t.message ?: "读取脱壳 DEX 失败")
        }
        val dex = try {
            DexParser.parse(bytes)
        } catch (t: Throwable) {
            throw CoreException("DEX_PARSE_FAILED", t.message ?: "invalid dex file")
        }
        return mapOf("ok" to true, "pkg" to pkg, "batch" to batchId, "file" to file) +
            com.andhook.app.core.hook.DexView.classesPayload(dex, query, limit)
    }

    fun delete(pkg: String, batchId: String): Map<String, Any?> {
        val dir = batchDir(pkg, batchId)
        val existed = dir.exists()
        if (existed) dir.deleteRecursively()
        return mapOf("ok" to true, "pkg" to pkg, "batch" to batchId, "deleted" to existed)
    }

    fun zipBatch(pkg: String, batchId: String): File {
        val dir = batchDir(pkg, batchId)
        val meta = readMeta(dir) ?: throw CoreException("DEX_NOT_FOUND", "脱壳批次不存在：$batchId")
        if (!exportDir.exists() && !exportDir.mkdirs()) throw CoreException("DEX_EXPORT_FAILED", "无法创建导出目录")
        val name = "andhook-dump-$pkg-$batchId.zip"
        val out = File(exportDir, name)
        try {
            ZipOutputStream(out.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("meta.json"))
                zos.write(meta.toString(2).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                val dexes = meta.optJSONArray("dexes") ?: JSONArray()
                for (i in 0 until dexes.length()) {
                    val d = dexes.optJSONObject(i) ?: continue
                    val fname = d.optString("file")
                    if (!fileRe.matches(fname)) continue
                    val src = File(dir, fname)
                    if (!src.isFile) continue
                    zos.putNextEntry(ZipEntry(fname))
                    src.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        } catch (t: Throwable) {
            out.delete()
            throw CoreException("DEX_EXPORT_FAILED", t.message ?: "打包脱壳结果失败")
        }
        val old = exportDir.listFiles { f -> f.isFile && f.name.startsWith("andhook-dump-") } ?: emptyArray()
        old.sortedByDescending { it.lastModified() }.drop(MAX_EXPORTS).forEach { runCatching { it.delete() } }
        return out
    }

    companion object {
        const val MAX_BATCHES = 8
        const val MAX_EXPORTS = 5
    }
}
