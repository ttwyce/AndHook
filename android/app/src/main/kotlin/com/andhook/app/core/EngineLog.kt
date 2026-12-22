package com.andhook.app.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Engine / script log. Keeps the last [capacity] lines in memory, appends to
 * `logs/engine-<date>.log`, and forwards every line to [sink] (RecordSink +
 * EventChannel) when set.
 */
class EngineLog(private val dir: File, private val capacity: Int = 2000) {
    data class Line(
        val id: Long,
        val ts: Long,
        val pkg: String,
        val script: String,
        val level: String,
        val message: String,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "id" to id, "ts" to ts, "pkg" to pkg, "script" to script,
            "level" to level, "message" to message,
        )
    }

    private val lock = Any()
    private val ring = ArrayDeque<Line>()
    private var seq = 0L
    private val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.US)

    @Volatile
    var sink: ((Line) -> Unit)? = null

    init {
        dir.mkdirs()
    }

    fun log(level: String, message: String, pkg: String = "", script: String = ""): Line {
        val normalized = LogLevels.normalize(level)
        val line = synchronized(lock) {
            seq += 1
            Line(seq, System.currentTimeMillis(), pkg, script, normalized, message).also {
                ring.addLast(it)
                while (ring.size > capacity) ring.removeFirst()
            }
        }
        runCatching { appendFile(line) }
        runCatching { sink?.invoke(line) }
        return line
    }

    fun info(message: String, pkg: String = "", script: String = "") = log("info", message, pkg, script)
    fun warn(message: String, pkg: String = "", script: String = "") = log("warn", message, pkg, script)
    fun error(message: String, pkg: String = "", script: String = "") = log("error", message, pkg, script)

    /**
     * Returns the most recent [maxLines] persisted lines across daily log files,
     * oldest first. Falls back to the in-memory ring when no file exists yet.
     */
    fun exportText(maxLines: Int = 1500): String {
        val n = maxLines.coerceIn(1, 5000)
        val files = dir.listFiles { f ->
            f.isFile && f.name.startsWith("engine-") && f.name.endsWith(".log")
        }?.sortedBy { it.name } ?: emptyList()
        val tail = ArrayDeque<String>()
        for (f in files) {
            runCatching {
                f.forEachLine { raw ->
                    tail.addLast(raw)
                    while (tail.size > n) tail.removeFirst()
                }
            }
        }
        if (tail.isEmpty()) {
            synchronized(lock) {
                for (line in ring) {
                    tail.addLast(formatLine(line))
                    while (tail.size > n) tail.removeFirst()
                }
            }
        }
        return tail.joinToString("\n")
    }

    fun query(pkg: String? = null, script: String? = null, since: Long = 0L, limit: Int = 100): List<Line> {
        synchronized(lock) {
            val out = ArrayList<Line>()
            for (line in ring) {
                if (pkg != null && pkg.isNotEmpty() && line.pkg != pkg) continue
                if (script != null && script.isNotEmpty() && line.script != script) continue
                if (since > 0 && line.ts < since) continue
                out.add(line)
            }
            val n = limit.coerceIn(1, 1000)
            return if (out.size > n) out.subList(out.size - n, out.size).toList() else out
        }
    }

    private fun formatLine(line: Line): String {
        val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(line.ts))
        return "$ts ${line.level.uppercase()} ${if (line.pkg.isNotEmpty()) "[${line.pkg}] " else ""}${line.message}"
    }

    private fun appendFile(line: Line) {
        val day = dayFormat.format(Date(line.ts))
        val f = File(dir, "engine-$day.log")
        f.appendText(formatLine(line) + "\n")
    }

    /** Keeps only the most recent 7 daily files (audit retention rule, DESIGN §5.6). */
    fun pruneOldFiles(keepDays: Int = 7) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("engine-") } ?: return
        val cutoff = System.currentTimeMillis() - keepDays * 24L * 3600_000L
        for (f in files) {
            if (f.lastModified() < cutoff) runCatching { f.delete() }
        }
    }
}