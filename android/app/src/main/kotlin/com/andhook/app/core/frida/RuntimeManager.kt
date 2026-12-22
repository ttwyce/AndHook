package com.andhook.app.core.frida

import android.content.Context
import android.content.Intent
import com.andhook.app.core.ConfigStore
import com.andhook.app.core.CoreException
import com.andhook.app.core.EngineLog
import com.andhook.app.core.EventBus
import com.andhook.app.core.LogLevels
import com.andhook.app.core.LogSession
import com.andhook.app.core.RecordSink
import com.andhook.app.core.ScriptLog
import com.andhook.app.core.toMap
import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.InjectTimingRules
import com.andhook.app.core.model.Record
import com.andhook.app.core.model.Settings
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the injection lifecycle per package (DESIGN §3.6, §6.2–§6.6):
 *
 *  - attach / detach / relaunch
 *  - loads all enabled scripts (user scripts + generated hooks + prelude) into every session
 *  - hot reload on script/hook changes without restarting the target
 *  - routes frida script messages to [RecordSink] / [EngineLog] / [EventBus]
 *  - records detailed CRASH / EXIT audit records (no fuse / crash-based pause)
 *
 * Mutation methods run on the facade executor; native callbacks (message / detached)
 * are marshalled onto it via [post] before touching state. Public readers are
 * synchronized so the status map can be built from any thread.
 */
class RuntimeManager(
    private val context: Context,
    private val engine: FridaEngine,
    private val server: ServerManager,
    private val su: SuManager,
    private val configStore: ConfigStore,
    private val scriptManager: ScriptManager,
    private val recordSink: RecordSink,
    private val engineLog: EngineLog,
    private val eventBus: EventBus,
    private val settingsProvider: () -> Settings,
    private val generatedSource: (AppConfig) -> String,
    private val post: (() -> Unit) -> Unit,
    private val onStatusChanged: () -> Unit,
    private val onInjectSuccess: (pkg: String, pid: Int, scriptCount: Int, mode: String) -> Unit = { _, _, _, _ -> },
) : FridaEngine.EventListener {

    class SessionState(
        val pkg: String,
        val pid: Int,
        val sessionId: Long,
        val createdAt: Long = System.currentTimeMillis(),
    ) {
        val scripts = LinkedHashMap<String, Long>()
        /** script name -> last successful load timestamp (used for crash attribution). */
        val scriptLoadedAt = HashMap<String, Long>()
        /** Local `log_sessions.id` this Frida session is attached to. */
        var logSessionId: Long = 0L
        var logSessionFinished: Boolean = false
    }

    class AppRuntime(val pkg: String) {
        val sessions = LinkedHashMap<Int, SessionState>()
        @Volatile var mainPid: Int = 0
        @Volatile var lastError: String = ""
        /** False when the attached primary PID looks like a packer phantom (no ART), not the zygote child. */
        @Volatile var mainArtLikely: Boolean = true

        val primary: SessionState? get() = sessions[mainPid] ?: sessions.values.firstOrNull()
        val injected: Boolean get() = sessions.isNotEmpty()
        val scriptCount: Int get() = primary?.scripts?.size ?: 0
        val loadedScripts: List<String> get() = primary?.scripts?.keys?.toList() ?: emptyList()
    }

    data class ScriptRef(val pkg: String, val name: String, val pid: Int, val logSessionId: Long = 0L)

    data class Bundle(val name: String, val source: String)

    data class ProcEntry(val pid: Int, val name: String, val uid: Int = -1, val ppid: Int = 0, val threads: Int = 0)

    class Backoff(@Volatile var failures: Int = 0, @Volatile var nextAttemptAt: Long = 0L)

    /** Per-script runtime state exposed to the UI (status pill, last error, log/record counters). */
    class ScriptStatusState {
        val loadedPids = LinkedHashSet<Int>()
        var lastLoadedAt: Long = 0L
        var lastUnloadedAt: Long = 0L
        var lastError: String = ""
        var lastErrorAt: Long = 0L
        var lastLogAt: Long = 0L
        var lastLogLevel: String = ""
        var lastLogMessage: String = ""
        var logCount: Int = 0
        var recordCount: Int = 0
        var lastRecordAt: Long = 0L

        fun snapshot(): Map<String, Any?> {
            val pids = loadedPids.toList()
            val status = when {
                pids.isNotEmpty() && lastError.isBlank() -> "loaded"
                pids.isNotEmpty() -> "error"
                lastError.isNotBlank() -> "failed"
                else -> "idle"
            }
            return mapOf(
                "status" to status,
                "loaded" to pids.isNotEmpty(),
                "loadedPids" to pids,
                "lastLoadedAt" to lastLoadedAt,
                "lastUnloadedAt" to lastUnloadedAt,
                "lastError" to lastError,
                "lastErrorAt" to lastErrorAt,
                "lastLogAt" to lastLogAt,
                "lastLogLevel" to lastLogLevel,
                "lastLogMessage" to lastLogMessage,
                "logCount" to logCount,
                "recordCount" to recordCount,
                "lastRecordAt" to lastRecordAt,
            )
        }

        fun clearLoaded() {
            if (loadedPids.isNotEmpty()) {
                loadedPids.clear()
                lastUnloadedAt = System.currentTimeMillis()
            }
        }
    }

    private class TestCapture {
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    }

    private class DexDumpCapture(val collector: DexDumpCollector, val sessionId: Long)

    private val runtimes = ConcurrentHashMap<String, AppRuntime>()
    private val scriptIndex = HashMap<Long, ScriptRef>()
    private val sessionIndex = HashMap<Long, String>()
    private val scriptStates = HashMap<String, HashMap<String, ScriptStatusState>>()
    private val testCaptures = ConcurrentHashMap<Long, TestCapture>()
    private val dexDumpCaptures = ConcurrentHashMap<Long, DexDumpCapture>()
    private val backoffs = ConcurrentHashMap<String, Backoff>()
    private val lastRelaunchAt = HashMap<String, Long>()
    private var lastFrozenLogKey = ""
    private val procCacheLock = Any()
    private val rootProcRefreshLock = Any()
    @Volatile private var rootProcCacheAt = 0L
    @Volatile private var rootProcCache: List<ProcEntry> = emptyList()
    private val uidCache = ConcurrentHashMap<String, Int>()
    @Volatile private var runtimeSnapshots: Map<String, Map<String, Any?>> = emptyMap()
    @Volatile private var scriptStatusSnapshots: Map<String, Map<String, Map<String, Any?>>> = emptyMap()
    @Volatile private var loadedScriptsSnapshots: Map<String, Set<String>> = emptyMap()
    @Volatile private var attachedPidsSnapshots: Map<String, Set<Int>> = emptyMap()

    /** Optional hook for network capture (M9): (pkg, pid, script, payload). */
    @Volatile
    var netSink: ((String, Int, String, JSONObject) -> Unit)? = null

    init {
        engine.addEventListener(this)
    }

    // ---- FridaEngine.EventListener (frida GLib thread) ----------------------

    override fun onScriptMessage(scriptId: Long, message: String, data: ByteArray?) {
        // Test-run scripts are temporary and captured directly on the frida callback
        // thread so their console output/errors can be returned synchronously.
        val capture = testCaptures[scriptId]
        if (capture != null) {
            capture.lines.add(message)
            return
        }
        val dexCapture = dexDumpCaptures[scriptId]
        if (dexCapture != null) {
            dexCapture.collector.onRawMessage(message, data)
            return
        }
        post { handleScriptMessage(scriptId, message, data) }
    }

    override fun onSessionDetached(sessionId: Long, reason: Int, crashJson: String) {
        // Wake a dump waiting on the facade executor immediately; the facade itself is blocked there.
        failDexCaptures(sessionId, "目标进程已断开")
        post { handleSessionDetached(sessionId, reason, crashJson) }
    }

    private fun failDexCaptures(sessionId: Long, message: String) {
        for ((sid, cap) in dexDumpCaptures.entries.toList()) {
            if (cap.sessionId == sessionId && dexDumpCaptures.remove(sid, cap)) cap.collector.fail(message)
        }
    }

    // ---- message routing ---------------------------------------------------

    @Synchronized
    private fun handleScriptMessage(scriptId: Long, message: String, data: ByteArray?) {
        val ref = scriptIndex[scriptId] ?: return
        val parsed = ScriptLog.parse(message, data)
        val now = System.currentTimeMillis()

        val state = stateOf(ref.pkg, ref.name)
        parsed.log?.let { line ->
            val level = LogLevels.normalize(line.level)
            engineLog.log(level, line.message, ref.pkg, ref.name)
            val session = runtimes[ref.pkg]?.sessions?.get(ref.pid)
            val logSessionId = session?.logSessionId?.takeIf { it > 0 } ?: ref.logSessionId
            val logId = recordSink.insertLog(
                ref.pkg, ref.name, level, line.message, now,
                sessionId = logSessionId, pid = ref.pid, source = "script",
            )
            state.logCount += 1
            state.lastLogAt = now
            state.lastLogLevel = level
            state.lastLogMessage = line.message.take(300)
            eventBus.emit(
                "log",
                mapOf(
                    "id" to logId, "pkg" to ref.pkg, "sessionId" to logSessionId, "pid" to ref.pid,
                    "script" to ref.name, "source" to "script", "level" to level,
                    "message" to line.message, "payload" to line.message, "ts" to now,
                ),
            )
        }
        parsed.record?.let { rec ->
            rec.pkg = ref.pkg
            rec.pid = ref.pid
            rec.script = ref.name
            rec.time = now
            state.recordCount += 1
            state.lastRecordAt = now
            if (rec.type == "ERROR") {
                val detail = rec.result.ifBlank { parsed.log?.message.orEmpty() }.ifBlank { "脚本运行错误" }
                state.lastError = detail.take(600)
                state.lastErrorAt = now
            }
            if (rec.result.length > MAX_FIELD_CHARS) rec.result = rec.result.take(MAX_FIELD_CHARS) + "…"
            if (rec.params.length > MAX_FIELD_CHARS) rec.params = rec.params.take(MAX_FIELD_CHARS) + "…"
            if (rec.stack.length > MAX_FIELD_CHARS) rec.stack = rec.stack.take(MAX_FIELD_CHARS) + "…"
            val saved = recordSink.insert(rec)
            eventBus.emit("record", saved.toMap())
        }
        parsed.net?.let { net ->
            netSink?.invoke(ref.pkg, ref.pid, ref.name, net)
        }
        publishStateSnapshots()
    }

    @Synchronized
    private fun handleSessionDetached(sessionId: Long, reason: Int, crashJson: String) {
        failDexCaptures(sessionId, "目标进程已断开")
        val pkg = sessionIndex.remove(sessionId) ?: return
        val rt = runtimes[pkg] ?: return
        val session = rt.sessions.values.firstOrNull { it.sessionId == sessionId } ?: return
        val exit = recordExitEvent(
            rt, session, reason, crashJson, SessionExit.SOURCE_FRIDA_DETACH,
            captureLogcat = reason == REASON_PROCESS_TERMINATED,
        )
        session.scripts.forEach { (name, sid) ->
            scriptIndex.remove(sid)
            stateOf(pkg, name).loadedPids.remove(session.pid)
        }
        session.scripts.clear()
        session.scriptLoadedAt.clear()
        rt.sessions.remove(session.pid)
        if (rt.mainPid == session.pid) rt.mainPid = rt.sessions.keys.firstOrNull() ?: 0
        runCatching { engine.detach(sessionId) }

        emitExitEvent(pkg, session.pid, reason, exit)
        if (rt.sessions.isEmpty()) {
            rt.lastError = if (exit.details.isCrash) {
                "目标进程崩溃" + if (exit.details.crash.summary.isNotBlank()) "：${exit.details.crash.summary}" else ""
            } else {
                when {
                    reason == REASON_PROCESS_TERMINATED -> "目标进程已退出"
                    reason == REASON_CONNECTION_TERMINATED -> "Frida 连接已断开"
                    reason == REASON_DEVICE_LOST -> "设备连接已丢失"
                    reason == REASON_APPLICATION_REQUESTED -> "会话已断开（application_requested）"
                    reason == REASON_PROCESS_REPLACED -> "目标进程已被替换"
                    else -> SessionExit.detachReasonName(reason)
                }
            }
        }
        if (exit.details.isCrash) {
            val cfg = configStore.getAppConfig(pkg)
            if (settingsProvider().autoRelaunch && cfg?.enabled == true) {
                engineLog.info("auto relaunching $pkg after crash", pkg)
                runCatching { relaunchInternal(pkg) }.onFailure { engineLog.warn("auto relaunch failed: ${it.message}", pkg) }
            }
        }
        notifyChanged()
    }

    private data class ExitRecordResult(val details: SessionExit.ExitDetails, val recordId: Long)

    /** Builds, persists and logs a detailed CRASH/EXIT record. Caller emits events after session cleanup. */
    private fun recordExitEvent(
        rt: AppRuntime,
        session: SessionState,
        reason: Int,
        crashJson: String,
        source: String,
        captureLogcat: Boolean,
    ): ExitRecordResult {
        val now = System.currentTimeMillis()
        val snapshots = session.scripts.keys.map { name ->
            val loadedAt = session.scriptLoadedAt[name] ?: session.createdAt
            val st = scriptStates[rt.pkg]?.get(name)
            SessionExit.ScriptSnapshot(
                name = name,
                loadedAt = loadedAt,
                ageMs = (now - loadedAt).coerceAtLeast(0L),
                lastError = st?.lastError.orEmpty(),
                lastLogLevel = st?.lastLogLevel.orEmpty(),
                lastLogMessage = st?.lastLogMessage.orEmpty(),
            )
        }
        val logcat = if (captureLogcat) captureCrashLogcat(session.pid) else ""
        val details = SessionExit.buildRecord(
            pkg = rt.pkg,
            pid = session.pid,
            sessionId = session.sessionId,
            sessionCreatedAt = session.createdAt,
            now = now,
            reason = reason,
            crashJson = crashJson,
            source = source,
            scripts = snapshots,
            lastError = rt.lastError,
            targetAlive = isPidAlive(session.pid),
            logcat = logcat,
        )
        val saved = runCatching { recordSink.insert(details.record) }
            .onFailure { engineLog.warn("failed to persist ${details.type} record for ${rt.pkg}: ${it.message}", rt.pkg) }
            .getOrNull()
        val recordId = saved?.id ?: 0L
        finishExitSessionLog(session, details, recordId)
        val scriptNames = snapshots.joinToString(",") { it.name }.ifBlank { "(none)" }
        if (details.isCrash) {
            val cinfo = details.crash
            engineLog.error(
                "target CRASH: ${rt.pkg} pid=${session.pid} session=${session.sessionId} " +
                    "reason=${details.reasonName} source=$source uptimeMs=${now - session.createdAt} " +
                    "crashPid=${cinfo.pid} crashProcess=${cinfo.processName.ifBlank { "(unknown)" }} " +
                    "scripts=[$scriptNames] crash=${cinfo.summary} recordId=$recordId",
                rt.pkg,
            )
            if (cinfo.report.isNotBlank()) {
                engineLog.error("crash report for ${rt.pkg} pid=${session.pid}:\n${cinfo.report.take(6000)}", rt.pkg)
            }
            if (logcat.isNotBlank()) {
                engineLog.error("crash logcat for ${rt.pkg} pid=${session.pid}:\n${logcat.take(4000)}", rt.pkg)
            }
        } else {
            engineLog.warn(
                "session EXIT: ${rt.pkg} pid=${session.pid} session=${session.sessionId} " +
                    "reason=${details.reasonName} source=$source uptimeMs=${now - session.createdAt} " +
                    "scripts=[$scriptNames] recordId=$recordId",
                rt.pkg,
            )
            if (logcat.isNotBlank()) {
                engineLog.warn("exit logcat for ${rt.pkg} pid=${session.pid}:\n${logcat.take(4000)}", rt.pkg)
            }
        }
        return ExitRecordResult(details, recordId)
    }

    private fun emitExitEvent(pkg: String, pid: Int, reason: Int, exit: ExitRecordResult) {
        val details = exit.details
        eventBus.emit("record", details.record.toMap())
        eventBus.emit(
            "detached",
            mapOf(
                "pkg" to pkg, "pid" to pid, "reason" to reason, "reasonName" to details.reasonName,
                "crash" to details.crash.summary, "type" to details.type, "crashRecordId" to exit.recordId,
                "source" to details.record.extra.let { runCatching { JSONObject(it).optString("source", "") }.getOrDefault("") },
            ),
        )
    }

    // ---- session log lifecycle ------------------------------------------------

    private fun openLogSession(session: SessionState) {
        if (session.logSessionId > 0) return
        val now = System.currentTimeMillis()
        val procName = runCatching {
            File("/proc/${session.pid}/cmdline").readText().replace("\u0000", " ").trim()
        }.getOrDefault("").take(200).ifBlank { session.pkg }
        val id = runCatching {
            recordSink.createLogSession(session.pkg, session.pid, procName, session.sessionId, now)
        }.onFailure { engineLog.warn("failed to create log session for ${session.pkg}: ${it.message}", session.pkg) }.getOrDefault(0L)
        session.logSessionId = id
        if (id <= 0) return
        val extra = JSONObject().apply {
            put("event", "session_start")
            put("fridaSessionId", session.sessionId)
            put("processName", procName)
        }.toString()
        writeSessionLog(session, LogLevels.INFO, "会话已建立 · PID ${session.pid} · $procName", extra)
    }

    private fun writeSessionLog(
        session: SessionState,
        level: String,
        message: String,
        extra: String = "",
        source: String = "session",
    ) {
        if (session.logSessionId <= 0 || session.logSessionFinished) return
        val now = System.currentTimeMillis()
        val lv = LogLevels.normalize(level)
        runCatching {
            val id = recordSink.insertLog(
                session.pkg, "", lv, message, now,
                sessionId = session.logSessionId, pid = session.pid, source = source, extra = extra,
            )
            eventBus.emit(
                "log",
                mapOf(
                    "id" to id, "pkg" to session.pkg, "sessionId" to session.logSessionId, "pid" to session.pid,
                    "script" to "", "source" to source, "level" to lv,
                    "message" to message, "payload" to message, "ts" to now,
                ),
            )
        }
    }

    private fun syncLogSessionScripts(session: SessionState) {
        if (session.logSessionId <= 0) return
        runCatching { recordSink.updateLogSessionScripts(session.logSessionId, session.scripts.keys.toList()) }
    }

    private fun finishSessionLog(
        session: SessionState,
        endType: String,
        endReason: String,
        crashRecordId: Long = 0L,
        level: String = LogLevels.INFO,
        message: String = "",
        extra: String = "",
    ) {
        if (session.logSessionFinished) return
        session.logSessionFinished = true
        if (session.logSessionId <= 0) return
        val now = System.currentTimeMillis()
        val msg = message.ifBlank { "会话已结束：$endType" + if (endReason.isNotBlank()) " · $endReason" else "" }
        val lv = LogLevels.normalize(level)
        runCatching {
            val id = recordSink.insertLog(
                session.pkg, "", lv, msg, now,
                sessionId = session.logSessionId, pid = session.pid, source = "session", extra = extra,
            )
            eventBus.emit(
                "log",
                mapOf(
                    "id" to id, "pkg" to session.pkg, "sessionId" to session.logSessionId, "pid" to session.pid,
                    "script" to "", "source" to "session", "level" to lv,
                    "message" to msg, "payload" to msg, "ts" to now,
                ),
            )
            recordSink.finishLogSession(session.logSessionId, endType, endReason, now, crashRecordId)
        }.onFailure { engineLog.warn("failed to finish log session ${session.logSessionId}: ${it.message}", session.pkg) }
    }

    private fun finishExitSessionLog(session: SessionState, details: SessionExit.ExitDetails, crashRecordId: Long) {
        val endType = when {
            details.isCrash -> LogSession.END_CRASH
            details.reasonName == "process_gone" || details.reasonName == "process_terminated" -> LogSession.END_EXIT
            else -> LogSession.END_DETACHED
        }
        val endReason = if (details.isCrash) {
            details.crash.summary.take(300).ifBlank { details.reasonName }
        } else {
            details.reasonName
        }
        val level = if (details.isCrash) LogLevels.ERROR else LogLevels.WARN
        val message = when (endType) {
            LogSession.END_CRASH -> "会话结束：目标进程崩溃 · ${details.crash.summary.ifBlank { details.reasonName }}"
            LogSession.END_EXIT -> "会话结束：目标进程退出（${details.reasonName}）"
            else -> "会话结束：${details.reasonName}"
        }
        val extra = JSONObject().apply {
            put("event", "session_end")
            put("type", endType)
            put("reasonName", details.reasonName)
            put("crashRecordId", crashRecordId)
            if (details.isCrash) {
                put("crashSummary", details.crash.summary)
                if (details.crash.pid > 0) put("crashPid", details.crash.pid)
                if (details.crash.processName.isNotBlank()) put("crashProcessName", details.crash.processName)
            }
        }.toString()
        finishSessionLog(session, endType, endReason, crashRecordId, level, message, extra)
    }

    /** Best-effort logcat crash buffer snapshot; failures/timeouts never affect detach handling. */
    private fun captureCrashLogcat(pid: Int): String {
        if (pid <= 0 || !su.isRootAvailable()) return ""
        val r = runCatching { su.run(RootCommands.crashLogcat(), timeoutSec = 2) }.getOrNull() ?: return ""
        if (!r.ok || r.output.isBlank()) return ""
        val lines = r.output.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return ""
        val hit = lines.indexOfFirst { Regex("\\bpid:\\s*$pid\\b").containsMatchIn(it) }
        // Only keep crash-buffer entries that can be attributed to this exact pid; never
        // attach unrelated crashes from other processes to an ordinary exit.
        if (hit < 0) return ""
        return lines.drop(hit).take(100).joinToString("\n").take(8_000)
    }

    private fun isPidAlive(pid: Int): Boolean? {
        if (pid <= 0) return null
        if (File("/proc/$pid").exists()) return true
        if (su.isRootAvailable()) {
            val r = runCatching { su.run(RootCommands.isAlive(pid), timeoutSec = 1) }.getOrNull()
            if (r != null) {
                if (r.ok) return true
                if (r.exitCode > 0) return false
            }
        }
        return null
    }

    // ---- attach / detach ---------------------------------------------------

    @Synchronized
    fun attach(pkg: String, reason: String = "manual", onlyPids: Set<Int>? = null): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        pruneDetachedSessionsLocked(pkg)
        val settings = settingsProvider()
        val cfg = configStore.getAppConfig(pkg)
        val deviceId = server.ensureConnected()
        val includeSub = settings.autoAttachSubprocess && (cfg?.autoAttachSubprocess == true)
        val procs = listProcesses()
        val filter = cfg?.processFilter.orEmpty()
        val matched = ProcessMatch.resolvePids(procs, pkg, includeSub, appUid(pkg), targetLabel(pkg), filter)
        if (matched.isEmpty()) {
            val hasFilter = cfg?.processFilter?.isNotBlank() == true
            if (hasFilter) {
                throw CoreException(
                    "APP_NOT_RUNNING",
                    "$pkg 未找到匹配进程名（过滤：${cfg?.processFilter}）",
                    "请确认过滤的进程名已出现，或到“注入时机”修改进程名过滤",
                )
            }
            throw CoreException("APP_NOT_RUNNING", "$pkg 未在运行", "请先启动目标应用，或在详情页点击“重启应用”")
        }
        val primaryPid = matched.first()
        val scoped = if (onlyPids != null) matched.filter { it in onlyPids } else matched
        if (scoped.isEmpty()) return runtimeMap(pkg)
        val preferredPid = if (primaryPid in scoped) primaryPid else scoped.first()
        // Default auto-attach/UI attach only binds the primary main process. Extra
        // same-name/UID candidates are tried only as a fallback when the preferred
        // one fails; multiple sessions are created only for explicit subprocess
        // injection or a processFilter that intentionally matches several PIDs.
        val explicitMulti = filter.isNotBlank() || includeSub
        val pids = if (explicitMulti) scoped else listOf(preferredPid) + scoped.filter { it != preferredPid }
        val rt = runtimes.computeIfAbsent(pkg) { AppRuntime(pkg) }
        if (!explicitMulti && rt.sessions.containsKey(preferredPid)) {
            return runtimeMap(pkg)
        }
        var lastError: String? = null
        var newSessions = 0
        var frozenSkipped = 0

        for (pid in pids) {
            if (!explicitMulti && newSessions > 0) break
            if (rt.sessions.containsKey(pid)) continue
            if (isFrozenRobust(pid)) {
                if (unfreezeProcess(pid)) {
                    engineLog.info("attach $pkg pid=$pid: unfroze cgroup freezer before attach", pkg)
                    lastFrozenLogKey = ""
                } else {
                    frozenSkipped++
                    lastError = "目标进程被系统冻结（pid=$pid，cgroup.freeze=1）"
                    val key = "$pkg:$pid"
                    if (lastFrozenLogKey != key) {
                        lastFrozenLogKey = key
                        engineLog.warn("attach $pkg pid=$pid deferred: process is frozen by the system; will retry", pkg)
                    }
                    continue
                }
            }
            var sessionId = -1L
            try {
                sessionId = engine.attach(deviceId, pid)
                val session = SessionState(pkg, pid, sessionId)
                rt.sessions[pid] = session
                // Only the preferred (real main) PID may become mainPid. A hardened app can
                // fork a same-named phantom process; letting it win when the main PID fails
                // makes dex dump/UI attach to a process with no ART/Java VM.
                if (pid == preferredPid) rt.mainPid = pid
                sessionIndex[sessionId] = pkg
                openLogSession(session)
                val failures = loadScripts(rt, session, null)
                if (failures > 0 && session.scripts.isEmpty() && hasBundles(pkg)) {
                    throw CoreException("SCRIPT_LOAD_FAILED", "全部脚本加载失败", "查看记录中心的 ERROR 记录了解脚本报错")
                }
                newSessions++
            } catch (t: Throwable) {
                val msg = (t as? CoreException)?.message ?: t.message ?: "attach failed"
                lastError = msg
                if (sessionId >= 0) cleanupSession(rt, sessionId, detachNative = true, endReason = msg.take(200))
                if (isFrozenError(msg)) {
                    frozenSkipped++
                    val key = "$pkg:$pid"
                    if (lastFrozenLogKey != key) {
                        lastFrozenLogKey = key
                        engineLog.warn("attach $pkg pid=$pid deferred: process is frozen by the system; will retry", pkg)
                    }
                    continue
                }
                engineLog.error("attach $pkg pid=$pid failed: $msg", pkg)
                if (isTransientAttachError(msg) || (t as? CoreException)?.code == "SESSION_DEAD") {
                    // Process-start races / frozen processes / slow launches are transient:
                    // retry with backoff instead of fusing an otherwise healthy app.
                    engineLog.warn("transient attach failure for $pkg pid=$pid: $msg; will retry", pkg)
                    continue
                }
            }
        }

        if (newSessions > 0) {
            backoffs.remove(pkg)
            lastFrozenLogKey = ""
            rt.lastError = ""
            // Never leave mainPid=0 when some session attached (e.g. the preferred
            // zygote child failed but a fallback phantom succeeded). Mark a fallback
            // that lacks ART/zygote characteristics so UI and logs can surface it.
            if (rt.mainPid == 0 || !rt.sessions.containsKey(rt.mainPid)) {
                val fallback = orderedDumpSessions(rt).firstOrNull()
                if (fallback != null) {
                    rt.mainPid = fallback.pid
                    if (fallback.pid != preferredPid) {
                        engineLog.warn("attach $pkg preferred pid=$preferredPid unavailable; using fallback pid=${fallback.pid}", pkg)
                    }
                }
            }
            val procMap = runCatching { listProcesses().associateBy { it.pid } }.getOrDefault(emptyMap())
            rt.mainArtLikely = isArtLikelyEntry(rt.mainPid, procMap)
            if (!rt.mainArtLikely) {
                engineLog.warn("attach $pkg main pid=${rt.mainPid} looks like a non-ART phantom process (parent is not zygote); dex dump may fail", pkg)
            }
            engineLog.info(
                "attached $pkg pid=${rt.mainPid} (${rt.sessions.size} session(s), ${rt.scriptCount} script(s)) [$reason]",
                pkg,
            )
            runCatching { onInjectSuccess(pkg, rt.mainPid, rt.scriptCount, reason) }
        } else if (rt.sessions.isEmpty()) {
            val frozenOnly = frozenSkipped > 0 && (lastError == null || isFrozenError(lastError ?: ""))
            val msg = when {
                lastError != null -> lastError
                frozenOnly -> "目标进程被系统冻结"
                else -> "attach failed"
            }
            rt.lastError = msg
            // Publish the failure so the home list can leave the "等待进程" state
            // and show lastError instead of staying stale until manual refresh.
            notifyChanged()
            if (frozenOnly) {
                // Keep retrying quickly so opening the app from launcher injects within ~2s.
                scheduleFrozenBackoff(pkg)
                throw CoreException("APP_FROZEN", msg, "目标进程处于冻结状态，请将其切到前台或重启应用")
            }
            scheduleBackoff(pkg)
            throw CoreException("ATTACH_FAILED", msg, attachHint(msg))
        }
        notifyChanged()
        return runtimeMap(pkg)
    }

    @Synchronized
    fun detach(pkg: String, reason: String = "manual"): Map<String, Any?> =
        detachInternal(pkg, reason, fastDrop = false)

    private fun detachInternal(pkg: String, reason: String, fastDrop: Boolean): Map<String, Any?> {
        val rt = runtimes[pkg] ?: return mapOf("ok" to true, "pkg" to pkg, "detached" to false)
        if (fastDrop) {
            for (session in rt.sessions.values.toList()) {
                sessionIndex.remove(session.sessionId)
                for ((name, sid) in session.scripts) {
                    scriptIndex.remove(sid)
                    stateOf(pkg, name).loadedPids.remove(session.pid)
                }
                session.scripts.clear()
                session.scriptLoadedAt.clear()
                runCatching { engine.dropSession(session.sessionId) }
                finishSessionLog(
                    session, LogSession.END_DETACHED, reason, level = LogLevels.INFO,
                    message = "会话已断开：$reason",
                    extra = JSONObject().put("event", "session_end").put("type", LogSession.END_DETACHED).put("reason", reason).toString(),
                )
            }
            rt.sessions.clear()
            rt.mainPid = 0
        } else {
            for (sid in rt.sessions.values.map { it.sessionId }.toList()) {
                cleanupSession(rt, sid, detachNative = true, endReason = reason)
            }
        }
        runtimes.remove(pkg)
        backoffs.remove(pkg)
        lastFrozenLogKey = ""
        engineLog.info("detached $pkg ($reason)" + if (fastDrop) " [fast]" else "", pkg)
        notifyChanged()
        return mapOf("ok" to true, "pkg" to pkg, "detached" to true)
    }

    /** Watcher hook: a session whose pid vanished without a detach event. */
    @Synchronized
    fun pruneDeadSession(pkg: String, sessionId: Long, reason: String) {
        val rt = runtimes[pkg] ?: return
        val session = rt.sessions.values.firstOrNull { it.sessionId == sessionId } ?: return
        val exit = recordExitEvent(
            rt, session, REASON_PROCESS_TERMINATED, "{}", SessionExit.SOURCE_WATCHER_PROCESS_GONE,
            captureLogcat = true,
        )
        cleanupSession(rt, sessionId, detachNative = true, endType = null)
        engineLog.warn("pruned dead session: $pkg pid=${session.pid} ($reason)", pkg)
        emitExitEvent(pkg, session.pid, REASON_PROCESS_TERMINATED, exit)
        if (rt.sessions.isEmpty()) rt.lastError = "目标进程已退出"
        notifyChanged()
    }

    /** Watcher callback: prunes sessions whose pids are gone or whose frida transport has died. */
    @Synchronized
    fun pruneDeadSessions(alivePids: Set<Int>, nowMs: Long) {
        var changed = false
        for (rt in runtimes.values.toList()) {
            for (s in rt.sessions.values.toList()) {
                if (isSessionDetached(s)) {
                    dropDeadSessionLocked(rt, s, "frida session detached", "Frida 会话已失效，请重新注入目标应用")
                    changed = true
                } else if (shouldPruneSession(s.createdAt, nowMs, s.pid, alivePids)) {
                    pruneDeadSession(rt.pkg, s.sessionId, "pid ${s.pid} gone")
                }
            }
        }
        if (changed) notifyChanged()
    }

    /** Called after the frida-server connection is re-established: old sessions are gone. */
    @Synchronized
    fun resetSessions(reason: String) {
        val serviceStop = reason.contains("service stopped") || reason.contains("已停止")
        val endType = if (serviceStop) LogSession.END_SERVICE_RESTART else LogSession.END_DETACHED
        for (rt in runtimes.values) {
            for (sid in rt.sessions.values.map { it.sessionId }.toList()) {
                sessionIndex.remove(sid)
                val s = rt.sessions.values.firstOrNull { it.sessionId == sid }
                if (s != null) {
                    finishSessionLog(
                        s, endType, reason.ifBlank { "connection_reset" },
                        level = LogLevels.WARN,
                        message = "会话结束：${if (serviceStop) "服务停止" else "连接重置"}" + if (reason.isNotBlank()) "（$reason）" else "",
                        extra = JSONObject().put("event", "session_end").put("type", endType)
                            .put("reason", reason.ifBlank { "connection_reset" }).toString(),
                    )
                }
                s?.scripts?.forEach { (name, scriptId) ->
                    scriptIndex.remove(scriptId)
                    runCatching { engine.destroyScript(scriptId) }
                    stateOf(rt.pkg, name).loadedPids.remove(s?.pid ?: 0)
                }
                rt.sessions.remove(s?.pid)
                runCatching { engine.detach(sid) }
            }
            rt.sessions.clear()
            rt.mainPid = 0
            if (reason.isNotBlank()) rt.lastError = reason
        }
        sessionIndex.clear()
        scriptIndex.clear()
        backoffs.clear()
        publishStateSnapshots()
    }

    private fun cleanupSession(
        rt: AppRuntime,
        sessionId: Long,
        detachNative: Boolean,
        endType: String? = LogSession.END_DETACHED,
        endReason: String = "manual_detach",
    ) {
        sessionIndex.remove(sessionId)
        val session = rt.sessions.values.firstOrNull { it.sessionId == sessionId }
        if (session == null) {
            if (detachNative) runCatching { engine.detach(sessionId) }
            return
        }
        if (endType != null) {
            finishSessionLog(
                session, endType, endReason, level = LogLevels.INFO,
                message = "会话已断开：$endReason",
                extra = JSONObject().put("event", "session_end").put("type", endType).put("reason", endReason).toString(),
            )
        }
        for ((name, sid) in session.scripts) {
            scriptIndex.remove(sid)
            runCatching { engine.destroyScript(sid) }
            stateOf(rt.pkg, name).loadedPids.remove(session.pid)
        }
        session.scripts.clear()
        rt.sessions.remove(session.pid)
        if (rt.mainPid == session.pid) rt.mainPid = rt.sessions.keys.firstOrNull() ?: 0
        if (detachNative) runCatching { engine.detach(sessionId) }
    }

    /** Fast local check: has the native Frida session been detached / its transport closed? */
    private fun isSessionDetached(session: SessionState): Boolean =
        runCatching { engine.sessionIsDetached(session.sessionId) }.getOrDefault(true)

    /** Removes a dead Frida session and publishes the state change; caller handles notifyChanged(). */
    private fun dropDeadSessionLocked(rt: AppRuntime, session: SessionState, detail: String, errorText: String) {
        val exit = recordExitEvent(
            rt, session, REASON_CONNECTION_TERMINATED, "{}", SessionExit.SOURCE_WATCHER_SESSION_DEAD,
            captureLogcat = false,
        )
        cleanupSession(rt, session.sessionId, detachNative = true, endType = null)
        engineLog.warn("pruned dead session: ${rt.pkg} pid=${session.pid} ($detail)", rt.pkg)
        emitExitEvent(rt.pkg, session.pid, REASON_CONNECTION_TERMINATED, exit)
        if (rt.sessions.isEmpty()) rt.lastError = errorText
    }

    /**
     * Drops every session whose underlying frida connection is gone. This closes the
     * gap where frida-core fails with "The connection is closed" but never delivers a
     * detached signal (or the signal handler hasn't run yet), which used to leave
     * `app_pid` reporting attached forever and every script call timing out.
     */
    @Synchronized
    private fun pruneDetachedSessionsLocked(pkg: String? = null): Int {
        var pruned = 0
        for (rt in runtimes.values.toList()) {
            if (pkg != null && rt.pkg != pkg) continue
            for (session in rt.sessions.values.toList()) {
                if (isSessionDetached(session)) {
                    dropDeadSessionLocked(rt, session, "frida session detached", "Frida 会话已失效，请重新注入目标应用")
                    pruned++
                }
            }
        }
        if (pruned > 0) notifyChanged()
        return pruned
    }

    /** Public lock-safe health sweep used by long-running tools (e.g. dex dump). */
    fun pruneDetachedSessionsForPkg(pkg: String): Int = pruneDetachedSessionsLocked(pkg)

    /** Watcher helper: sweep all dead sessions even when no app is enabled. */
    @Synchronized
    fun sweepDetachedSessions(): Int = pruneDetachedSessionsLocked()

    // ---- script loading / hot reload ----------------------------------------

    private fun hasBundles(pkg: String): Boolean = buildBundles(pkg).isNotEmpty()

    private fun buildBundles(pkg: String): List<Bundle> {
        val settings = settingsProvider()
        val out = ArrayList<Bundle>()
        if (ScriptNames.validPkg(pkg)) {
            scriptManager.bundles(pkg, settings.prelude).forEach { out.add(Bundle(it.name, it.source)) }
        }
        val cfg = configStore.getAppConfig(pkg)
        if (cfg != null) {
            val gen = runCatching { generatedSource(cfg) }.getOrNull().orEmpty()
            if (gen.isNotBlank()) {
                val prelude = if (settings.prelude) scriptManager.prelude() else ""
                out.add(Bundle(ScriptNames.GENERATED, scriptManager.compose(prelude, gen)))
            }
        }
        return out
    }

    /** Loads bundles into [session]; returns the number of failed scripts (each failure also emits an ERROR record). */
    private fun loadScripts(rt: AppRuntime, session: SessionState, only: Collection<String>?): Int {
        val bundles = buildBundles(rt.pkg).filter { only == null || it.name in only }
        var failures = 0
        for (b in bundles) {
            session.scripts.remove(b.name)?.let { old ->
                scriptIndex.remove(old)
                runCatching { engine.destroyScript(old) }
                stateOf(rt.pkg, b.name).loadedPids.remove(session.pid)
            }
            session.scriptLoadedAt.remove(b.name)
            val now = System.currentTimeMillis()
            try {
                val sid = engine.loadScript(session.sessionId, b.source, b.name)
                session.scripts[b.name] = sid
                session.scriptLoadedAt[b.name] = now
                scriptIndex[sid] = ScriptRef(rt.pkg, b.name, session.pid, session.logSessionId)
                val st = stateOf(rt.pkg, b.name)
                st.loadedPids.add(session.pid)
                st.lastLoadedAt = now
                st.lastError = ""
                st.lastErrorAt = 0L
                writeSessionLog(
                    session, LogLevels.INFO, "脚本已加载：${b.name}",
                    JSONObject().put("event", "script_loaded").put("script", b.name).toString(),
                )
            } catch (t: Throwable) {
                val raw = t.message ?: "script load failed"
                val msg = raw.take(600)
                val st = stateOf(rt.pkg, b.name)
                st.loadedPids.remove(session.pid)
                st.lastError = msg
                st.lastErrorAt = now
                if (isSessionDeadError(raw) || isSessionDetached(session)) {
                    engineLog.warn("script ${b.name} aborted for ${rt.pkg}: session is dead ($msg)", rt.pkg, b.name)
                    throw CoreException("SESSION_DEAD", "Frida 会话已失效：$msg", "请重新注入目标应用")
                }
                failures++
                engineLog.warn("script ${b.name} failed to load for ${rt.pkg}: $msg", rt.pkg, b.name)
                writeSessionLog(
                    session, LogLevels.ERROR, "脚本加载失败：${b.name} · $msg",
                    JSONObject().put("event", "script_load_failed").put("script", b.name).put("error", msg).toString(),
                )
                // A failed script left enabled would be retried on every reload and
                // can stall the whole script pipeline (e.g. repeated 5s load timeouts).
                val autoDisabled = b.name != ScriptNames.GENERATED && runCatching {
                    scriptManager.setEnabled(rt.pkg, b.name, false)
                }.getOrDefault(false)
                val recordMsg = if (autoDisabled) "$msg（已自动禁用该脚本）" else msg
                if (autoDisabled) {
                    engineLog.warn("script ${b.name} auto-disabled after load failure", rt.pkg, b.name)
                }
                val saved = recordSink.insert(
                    Record(pkg = rt.pkg, pid = session.pid, type = "ERROR", subType = "load", script = b.name, result = recordMsg)
                )
                eventBus.emit("record", saved.toMap())
            }
        }
        // unload scripts that are no longer part of the bundle: full reload drops anything
        // gone; a targeted reload only drops the named script(s) when they vanished
        val wanted = bundles.map { it.name }.toSet()
        for (name in session.scripts.keys.toList()) {
            if (name !in wanted && (only == null || name in only)) {
                session.scripts.remove(name)?.let { old ->
                    scriptIndex.remove(old)
                    runCatching { engine.destroyScript(old) }
                    stateOf(rt.pkg, name).loadedPids.remove(session.pid)
                }
                session.scriptLoadedAt.remove(name)
                writeSessionLog(
                    session, LogLevels.DEBUG, "脚本已卸载：$name",
                    JSONObject().put("event", "script_unloaded").put("script", name).toString(),
                )
            }
        }
        syncLogSessionScripts(session)
        return failures
    }

    /**
     * Hot reload (DESIGN §6.3): re-creates the named scripts (or all when [names] is null)
     * in every live session of [pkg]. No-op when the app is not attached.
     */
    @Synchronized
    fun reloadScripts(pkg: String, names: Collection<String>?): Map<String, Any?> {
        val hadSessions = runtimes[pkg]?.sessions?.isNotEmpty() == true
        val pruned = pruneDetachedSessionsLocked(pkg)
        val rt = runtimes[pkg]
        if (rt == null || rt.sessions.isEmpty()) {
            if (pruned > 0 || hadSessions) {
                throw CoreException("SESSION_DEAD", "Frida 会话连接已断开，已移除失效会话", "请重新注入目标应用")
            }
            return mapOf("ok" to true, "pkg" to pkg, "reloaded" to 0, "failures" to 0, "attached" to false)
        }
        var failures = 0
        var total = 0
        var dead = 0
        for (session in rt.sessions.values.toList()) {
            if (isSessionDetached(session)) {
                dropDeadSessionLocked(rt, session, "frida session detached", "Frida 会话已失效，请重新注入目标应用")
                dead++
                continue
            }
            val expected = buildBundles(pkg).count { names == null || it.name in names }
            try {
                failures += loadScripts(rt, session, names)
                total += expected
            } catch (e: CoreException) {
                if (e.code == "SESSION_DEAD") {
                    dropDeadSessionLocked(rt, session, "connection closed during reload", e.message ?: "Frida 会话已失效")
                    dead++
                    continue
                }
                throw e
            }
        }
        if (rt.sessions.isEmpty()) {
            notifyChanged()
            throw CoreException("SESSION_DEAD", "Frida 会话连接已断开，已移除失效会话", "请重新注入目标应用")
        }
        engineLog.info(
            "hot reload $pkg: scripts=${names?.joinToString(",") ?: "*"} failures=$failures" + if (dead > 0) " deadSessions=$dead" else "",
            pkg,
        )
        notifyChanged()
        return mapOf(
            "ok" to true, "pkg" to pkg, "reloaded" to (total - failures),
            "failures" to failures, "attached" to true, "deadSessions" to dead,
        )
    }

    /** Unloads every script loaded in the live sessions of [pkg] (used when an app config is removed). */
    @Synchronized
    fun unloadAllFromSessions(pkg: String) {
        val rt = runtimes[pkg] ?: return
        for (session in rt.sessions.values) {
            for (name in session.scripts.keys.toList()) {
                session.scripts.remove(name)?.let { sid ->
                    scriptIndex.remove(sid)
                    runCatching { engine.destroyScript(sid) }
                }
                session.scriptLoadedAt.remove(name)
                stateOf(pkg, name).loadedPids.remove(session.pid)
                writeSessionLog(
                    session, LogLevels.DEBUG, "脚本已卸载：$name",
                    JSONObject().put("event", "script_unloaded").put("script", name).toString(),
                )
            }
            syncLogSessionScripts(session)
        }
        notifyChanged()
    }

    /** Removes a script (e.g. deleted/renamed away) from every live session without reloading others. */
    @Synchronized
    fun unloadScriptFromSessions(pkg: String, name: String) {
        val rt = runtimes[pkg] ?: return
        for (session in rt.sessions.values) {
            session.scripts.remove(name)?.let { sid ->
                scriptIndex.remove(sid)
                runCatching { engine.destroyScript(sid) }
            }
            session.scriptLoadedAt.remove(name)
            stateOf(pkg, name).loadedPids.remove(session.pid)
            writeSessionLog(
                session, LogLevels.DEBUG, "脚本已卸载：$name",
                JSONObject().put("event", "script_unloaded").put("script", name).toString(),
            )
            syncLogSessionScripts(session)
        }
        stateOf(pkg, name).lastError = ""
        stateOf(pkg, name).lastErrorAt = 0L
        notifyChanged()
    }

    // ---- relaunch -----------------------------------------------------------

    @Synchronized
    fun relaunch(pkg: String): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val now = System.currentTimeMillis()
        if (shouldCoalesceRelaunch(lastRelaunchAt[pkg] ?: 0L, now)) {
            engineLog.info("ignored duplicate relaunch for $pkg", pkg)
            return runtimeMap(pkg) + ("debounced" to true)
        }
        lastRelaunchAt[pkg] = now
        // Relaunch kills the target anyway: drop old sessions without waiting on
        // graceful script unload / detach so a stuck session cannot hit the 60s MCP
        // timeout, then force-stop + launch below.
        detachInternal(pkg, "relaunch", fastDrop = true)
        // Frida spawn injects before the app's Application starts. Some hardened
        // apps treat that as tampering and exit immediately, so safe launch
        // (cold start through the system launcher, then watcher attach) is the
        // default. Spawn stays opt-in for users who need very early scripts.
        val spawnRelaunch = settingsProvider().spawnRelaunch
        if (spawnRelaunch) {
            val deviceId = runCatching { server.ensureConnected() }.getOrNull()
            if (deviceId != null) {
                val pid = try {
                    launchSuspended(pkg, deviceId)
                } catch (t: Throwable) {
                    engineLog.warn(
                        "spawn launch unavailable for $pkg: ${t.message ?: t.javaClass.simpleName}; falling back to root launch",
                        pkg,
                    )
                    0
                }
                if (pid > 0) {
                    val result = injectSpawnedAndResume(pkg, deviceId, pid)
                    Thread.sleep(SPAWN_HEALTH_MS)
                    val alive = runCatching { listProcesses().any { it.pid == pid } }.getOrDefault(true)
                    if (alive) return result
                    engineLog.warn(
                        "spawned $pkg pid=$pid exited within ${SPAWN_HEALTH_MS}ms (likely spawn/anti-injection incompatibility); falling back to safe launch",
                        pkg,
                    )
                    detach(pkg, "spawn-exited")
                }
            }
        }
        relaunchInternal(pkg)
        return mapOf("ok" to true, "pkg" to pkg, "spawn" to false)
    }

    /** Force-stops [pkg] and asks frida-server to launch it suspended (same flow as `frida -f`). */
    private fun launchSuspended(pkg: String, deviceId: Long): Int {
        if (su.isRootAvailable()) {
            su.run(RootCommands.forceStop(pkg), timeoutSec = 10)
            runCatching { Thread.sleep(250) }
        }
        return engine.spawn(deviceId, pkg)
    }

    /** Attaches and loads scripts into a suspended spawned process, then resumes it. */
    private fun injectSpawnedAndResume(pkg: String, deviceId: Long, pid: Int): Map<String, Any?> {
        val rt = runtimes.computeIfAbsent(pkg) { AppRuntime(pkg) }
        rt.lastError = ""
        var sid = -1L
        var error: String? = null
        try {
            sid = engine.attach(deviceId, pid)
            val session = SessionState(pkg, pid, sid)
            rt.sessions[pid] = session
            rt.mainPid = pid
            sessionIndex[sid] = pkg
            openLogSession(session)
            val failures = loadScripts(rt, session, null)
            if (failures > 0 && session.scripts.isEmpty() && hasBundles(pkg)) {
                error = "全部脚本加载失败"
            }
        } catch (t: Throwable) {
            error = (t as? CoreException)?.message ?: t.message ?: "attach failed"
        }
        // Always let the app run, even if attaching or script loading failed.
        try {
            engine.resume(deviceId, pid)
        } catch (t: Throwable) {
            engineLog.warn("resume $pkg pid=$pid failed: ${t.message}", pkg)
            if (error == null) error = "resume failed: ${t.message ?: "unknown"}"
        }
        if (error != null) {
            if (sid >= 0) cleanupSession(rt, sid, detachNative = true, endReason = error.take(200))
            rt.lastError = error
            engineLog.error("spawn attach $pkg pid=$pid failed: $error", pkg)
            notifyChanged()
            throw CoreException("ATTACH_FAILED", error, attachHint(error))
        }
        backoffs.remove(pkg)
        rt.lastError = ""
        engineLog.info(
            "spawned $pkg pid=$pid and injected before resume (${rt.sessions.size} session(s), ${rt.scriptCount} script(s)) [spawn]",
            pkg,
        )
        runCatching { onInjectSuccess(pkg, pid, rt.scriptCount, "spawn") }
        notifyChanged()
        return mapOf("ok" to true, "pkg" to pkg, "pid" to pid, "spawn" to true)
    }

    private fun relaunchInternal(pkg: String) {
        if (su.isRootAvailable()) {
            su.run(RootCommands.forceStop(pkg), timeoutSec = 10)
            runCatching { Thread.sleep(350) }
            val r = su.run(RootCommands.launchApp(pkg), timeoutSec = 10)
            if (r.ok) {
                engineLog.info("relaunched $pkg via root shell", pkg)
                return
            }
            engineLog.warn("root launch failed for $pkg: ${(r.output + r.error).take(200)}", pkg)
        }
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw CoreException("LAUNCH_FAILED", "cannot find a launcher activity for $pkg", "请在设备上手动启动该应用")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (t: Throwable) {
            throw CoreException("LAUNCH_FAILED", t.message ?: "launch failed", "无 root 时请手动切换到目标应用")
        }
    }

    // ---- per-app config toggles ---------------------------------------------

    /**
     * Config-only toggle, intentionally lock-free so a long native attach or
     * script reload cannot stall the UI switch. HookFacade schedules the actual
     * attach/detach on the watcher worker and emits status when it completes.
     */
    fun setAppEnabled(pkg: String, enabled: Boolean, label: String = ""): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val prev = configStore.getAppConfig(pkg) ?: newAppConfig(pkg, label)
        val next = prev.copy(enabled = enabled, appName = prev.appName.ifBlank { label.ifBlank { pkg } })
        configStore.saveAppConfig(next)
        if (enabled) backoffs.remove(pkg)
        engineLog.info("app $pkg enabled=$enabled")
        onStatusChanged()
        return snapshotMap(pkg)
    }

    private fun newAppConfig(pkg: String, label: String = ""): AppConfig = AppConfig(
        pkg = pkg,
        appName = label.ifBlank { targetLabel(pkg) }.ifBlank { pkg },
        autoDexDump = settingsProvider().autoDexDumpDefault,
    )

    fun setAppAutoDexDump(pkg: String, enabled: Boolean): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val prev = configStore.getAppConfig(pkg) ?: newAppConfig(pkg)
        val next = prev.copy(autoDexDump = enabled)
        configStore.saveAppConfig(next)
        engineLog.info("auto dex dump for $pkg: enabled=$enabled")
        onStatusChanged()
        return snapshotMap(pkg) + ("config" to next.toJson().toMap())
    }

    fun setAppAutoAttach(pkg: String, autoAttach: Boolean, autoAttachSubprocess: Boolean? = null): Map<String, Any?> {
        val prev = configStore.getAppConfig(pkg) ?: newAppConfig(pkg)
        val next = prev.copy(
            autoAttach = autoAttach,
            autoAttachSubprocess = autoAttachSubprocess ?: prev.autoAttachSubprocess,
        )
        configStore.saveAppConfig(next)
        onStatusChanged()
        return snapshotMap(pkg)
    }

    fun setAppInjectTiming(pkg: String, delaySec: Int, processFilter: String): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val prev = configStore.getAppConfig(pkg) ?: newAppConfig(pkg)
        val next = prev.copy(
            injectDelaySec = InjectTimingRules.normalizeDelay(delaySec),
            processFilter = InjectTimingRules.normalizeFilter(processFilter),
        )
        configStore.saveAppConfig(next)
        backoffs.remove(pkg)
        engineLog.info(
            "inject timing for $pkg: delay=${next.injectDelaySec}s, filter=${next.processFilter.ifBlank { "(default)" }}"
        )
        onStatusChanged()
        return snapshotMap(pkg) + ("config" to next.toJson().toMap())
    }

    // ---- per-script runtime status / test run --------------------------------

    private fun stateOf(pkg: String, name: String): ScriptStatusState =
        scriptStates.getOrPut(pkg) { HashMap() }.getOrPut(name) { ScriptStatusState() }

    @Synchronized
    fun scriptStatus(pkg: String, name: String): Map<String, Any?> = stateOf(pkg, name).snapshot()

    @Synchronized
    fun scriptStatuses(pkg: String): Map<String, Map<String, Any?>> =
        scriptStates[pkg]?.mapValues { it.value.snapshot() } ?: emptyMap()

    @Synchronized
    fun forgetScriptStatus(pkg: String, name: String) {
        scriptStates[pkg]?.remove(name)
        publishStateSnapshots()
    }

    /**
     * Heuristic: a real Android app process is forked by zygote; a packer's
     * same-named phantom fork has the app process as parent. Unknown metadata is
     * treated as "possibly ART" so we only flag a phantom when there is evidence.
     */
    private fun isArtLikelyEntry(pid: Int, procs: Map<Int, ProcEntry>): Boolean {
        val meta = procs[pid]
        var ppid = meta?.ppid ?: 0
        var threads = meta?.threads ?: 0
        if (meta == null) {
            val pm = readProcMeta(pid.toString())
            ppid = pm.second
            threads = pm.third
        }
        if (ppid > 1) {
            val parent = procs[ppid]
            if (parent != null) {
                return parent.name.contains("zygote", ignoreCase = true)
            }
            val cmd = runCatching { File("/proc/$ppid/cmdline").readBytes() }.getOrNull()
            if (cmd != null && cmd.isNotEmpty()) {
                val parentName = String(cmd, Charsets.UTF_8).substringBefore('\u0000')
                if (parentName.isNotBlank()) return parentName.contains("zygote", ignoreCase = true)
            }
        }
        if (threads >= 16) return true
        if (threads > 0) return false
        return true
    }

    private fun orderedDumpSessions(rt: AppRuntime): List<SessionState> {
        val list = rt.sessions.values.toList()
        if (list.size <= 1) return list
        val procs = runCatching { listProcesses().associateBy { it.pid } }.getOrDefault(emptyMap())
        val art = list.associate { it.pid to isArtLikelyEntry(it.pid, procs) }
        val threads = list.associate { it.pid to
            ((procs[it.pid]?.threads ?: 0).takeIf { n -> n > 0 } ?: readProcMeta(it.pid.toString()).third)
        }
        return list.sortedWith(
            compareByDescending<SessionState> { it.pid == rt.mainPid }
                .thenByDescending { art[it.pid] == true }
                .thenByDescending { threads[it.pid] ?: 0 }
                .thenBy { it.pid }
        )
    }

    private fun isNoJavaVmDumpError(error: String): Boolean {
        val e = error.lowercase()
        return e.contains("java vm") || e.contains("java 桥") || e.contains("幽灵进程")
    }

    /**
     * One-shot in-memory DEX dump: attaches when needed, picks the session most
     * likely to be the real ART main process (not a packer's same-named phantom
     * process), unfreezes cached targets when root is available, loads a temporary
     * Frida scanner script (never persisted) on that session, receives validated
     * DEX bytes as binary messages, and returns deduplicated temp files.
     */
    fun dumpDexMemory(pkg: String, timeoutMs: Long = 50_000L, packer: String = PackerProfiles.AUTO): DexDumpCollector.DumpResult {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val resolvedPacker = if (packer.isBlank() || packer == PackerProfiles.AUTO) {
            PackerProfiles.resolveId(packer, PackerProfiles.detect(PackerProfiles.installedApks(context, pkg)))
        } else {
            PackerProfiles.resolveId(packer, null)
        }
        pruneDetachedSessionsForPkg(pkg)
        var rt = runtimes[pkg]
        if (rt == null || rt.sessions.isEmpty()) {
            attach(pkg, "dex-dump")
            rt = runtimes[pkg]
        }
        val sessions = rt?.let { orderedDumpSessions(it) }.orEmpty()
        if (sessions.isEmpty()) {
            throw CoreException("APP_NOT_RUNNING", "$pkg 没有可用的注入会话", "请先启动目标应用，或到详情页点击“重启应用”")
        }
        var last: DexDumpCollector.DumpResult? = null
        var frozenPid = -1
        for ((idx, session) in sessions.withIndex()) {
            if (isFrozenRobust(session.pid)) {
                if (unfreezeProcess(session.pid)) {
                    engineLog.info("dex dump $pkg pid=${session.pid}: unfroze cgroup freezer before dump", pkg)
                } else {
                    frozenPid = session.pid
                    engineLog.warn(
                        "dex dump $pkg pid=${session.pid} deferred: target is frozen by the system (cgroup.freeze=1)",
                        pkg,
                    )
                    continue
                }
            }
            val watchdog = startUnfreezeWatchdog(session.pid)
            val result = try {
                runDexDumpOnSession(pkg, session, resolvedPacker, timeoutMs)
            } finally {
                watchdog?.stop()
            }
            if (result.ok || !isNoJavaVmDumpError(result.error) || idx == sessions.lastIndex) return result
            last = result
            engineLog.warn(
                "dex dump $pkg pid=${session.pid} has no usable Java VM (${result.error.take(160)}); trying another session",
                pkg,
            )
        }
        if (frozenPid > 0) {
            throw CoreException(
                "APP_FROZEN",
                "目标进程被系统冻结（pid=$frozenPid，cgroup.freeze=1）",
                "请将目标应用切回前台后重试，或确认 root 授权后由 AndHook 自动解冻",
            )
        }
        return last ?: throw CoreException("APP_NOT_RUNNING", "$pkg 没有可用的注入会话", "请先启动目标应用，或到详情页点击“重启应用”")
    }

    private class UnfreezeWatchdog(private val running: AtomicBoolean, private val thread: Thread) {
        fun stop() {
            running.set(false)
            thread.interrupt()
        }
    }

    /** Periodically clears cgroup.freeze (root) while a dump runs, countering AMS re-freezing a cached app. */
    private fun startUnfreezeWatchdog(pid: Int): UnfreezeWatchdog? {
        if (!su.isRootAvailable()) return null
        val running = AtomicBoolean(true)
        val thread = Thread {
            while (running.get()) {
                runCatching { su.run(RootCommands.unfreezePid(pid), timeoutSec = 2) }
                try {
                    Thread.sleep(1_500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            name = "andhook-unfreeze-$pid"
            start()
        }
        return UnfreezeWatchdog(running, thread)
    }

    private fun runDexDumpOnSession(
        pkg: String,
        session: SessionState,
        resolvedPacker: String,
        timeoutMs: Long,
    ): DexDumpCollector.DumpResult {
        val jobId = "d" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
            java.lang.Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x100, 0xFFFF))
        val tempDir = File(File(context.filesDir, "dex_dump_tmp"), jobId)
        runCatching { tempDir.deleteRecursively() }
        if (!tempDir.mkdirs()) {
            throw CoreException("DEX_DUMP_FAILED", "无法创建脱壳临时目录")
        }
        val collector = DexDumpCollector(jobId, pkg, session.pid, tempDir, packer = resolvedPacker)
        var scriptId = -1L
        try {
            val rawScript = DexDumpScript.build(jobId, resolvedPacker, pkg)
            // Always inject the Java bridge prelude for the internal dump script: the
            // Java-VM round-trip gate and classloader/app-data discovery depend on it.
            val scriptSource = scriptManager.compose(scriptManager.prelude(), rawScript)
            engine.loadScript(session.sessionId, scriptSource, "dex-dump:$jobId") { id ->
                scriptId = id
                dexDumpCaptures[id] = DexDumpCapture(collector, session.sessionId)
            }
            val timeout = timeoutMs.coerceIn(5_000L, 180_000L)
            val finished = collector.awaitDone(timeout)
            if (!finished) {
                collector.fail("扫描超时（${timeout / 1000} 秒），目标内存可能过大，请重试")
            } else if (collector.error.isBlank() && !collector.doneReceived) {
                collector.fail("脱壳脚本提前结束")
            }
        } catch (t: Throwable) {
            collector.fail((t as? CoreException)?.message ?: t.message ?: "无法加载脱壳脚本")
        } finally {
            if (scriptId >= 0L) {
                dexDumpCaptures.remove(scriptId)
                runCatching { engine.destroyScript(scriptId) }
            }
        }
        val result = collector.finish()
        engineLog.info(
            "dex dump $pkg pid=${session.pid} packer=$resolvedPacker: ok=${result.ok} files=${result.files.size} " +
                "durationMs=${result.durationMs} stats={${DexDumpStore.statsLine(result.stats)}} " +
                "error=${result.error.take(200)}",
            pkg,
        )
        if (!result.ok) runCatching { tempDir.deleteRecursively() }
        return result
    }

    /**
     * One-shot trial run of unsaved editor code against the live target sessions:
     * attaches first when needed, loads the script as a temporary Frida script (never
     * persisted), captures console/send/errors for [holdMs], then destroys it.
     * Static syntax errors are returned as `{ok:false, stage:"syntax"}` without
     * touching the target.
     */
    @Synchronized
    fun testRunScript(pkg: String, rawName: String, code: String, holdMs: Long = 700L): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        if (code.isBlank()) throw CoreException("EMPTY_CODE", "脚本内容为空")
        val syntax = JsSyntaxCheck.check(code)
        if (!syntax.ok) {
            return mapOf(
                "ok" to false, "stage" to "syntax", "error" to syntax.error,
                "line" to syntax.line, "column" to syntax.column,
                "loadedPids" to emptyList<Int>(), "logs" to emptyList<Any>(), "errors" to listOf(
                    mapOf("kind" to "syntax", "message" to syntax.error)
                ),
            )
        }
        val displayName = rawName.takeIf { it.isNotBlank() } ?: "test.js"
        val pruned = pruneDetachedSessionsLocked(pkg)
        var rt = runtimes[pkg]
        if (rt == null || rt.sessions.isEmpty()) {
            try {
                attach(pkg, "test")
            } catch (t: Throwable) {
                val ce = t as? CoreException
                val dead = pruned > 0 || ce?.code == "SESSION_DEAD"
                return mapOf(
                    "ok" to false, "stage" to "attach",
                    "code" to if (dead) "SESSION_DEAD" else (ce?.code ?: "ATTACH_FAILED"),
                    "error" to (ce?.message ?: t.message ?: "注入失败"),
                    "hint" to if (dead) "Frida 会话已失效，请重新注入目标应用" else (ce?.hint ?: ""),
                )
            }
            rt = runtimes[pkg]
        }
        if (rt == null || rt.sessions.isEmpty()) {
            return mapOf("ok" to false, "stage" to "attach", "error" to "没有可用的目标会话")
        }
        val settings = settingsProvider()
        val prelude = if (settings.prelude) scriptManager.prelude() else ""
        val source = scriptManager.compose(prelude, code)
        val loads = ArrayList<Pair<SessionState, Long>>()
        val captures = ArrayList<TestCapture>()
        var firstLoadError = ""
        var firstLoadCode = ""
        var dropped = false
        try {
            for (session in rt.sessions.values.toList()) {
                if (isSessionDetached(session)) {
                    dropDeadSessionLocked(rt, session, "frida session detached", "Frida 会话已失效，请重新注入目标应用")
                    dropped = true
                    continue
                }
                val cap = TestCapture()
                try {
                    val sid = engine.loadScript(session.sessionId, source, "test:$displayName") { id ->
                        testCaptures[id] = cap
                    }
                    loads.add(session to sid)
                    captures.add(cap)
                } catch (t: Throwable) {
                    val raw = t.message ?: "script load failed"
                    if (isSessionDeadError(raw) || isSessionDetached(session)) {
                        dropDeadSessionLocked(rt, session, "connection closed during test run", "Frida 会话已失效，请重新注入目标应用")
                        dropped = true
                        if (firstLoadError.isBlank()) {
                            firstLoadError = "Frida 会话已失效：${raw.take(600)}"
                            firstLoadCode = "SESSION_DEAD"
                        }
                        continue
                    }
                    if (firstLoadError.isBlank()) firstLoadError = raw.take(600)
                }
            }
            if (dropped) notifyChanged()
            if (loads.isEmpty()) {
                return mapOf(
                    "ok" to false, "stage" to "load",
                    "code" to firstLoadCode.ifBlank { "LOAD_FAILED" },
                    "error" to firstLoadError.ifBlank { "脚本加载失败" },
                    "hint" to if (firstLoadCode == "SESSION_DEAD") "Frida 会话已失效，请重新注入目标应用" else "",
                    "loadedPids" to emptyList<Int>(),
                )
            }
            try {
                Thread.sleep(holdMs.coerceIn(100L, 3000L))
            } catch (_: InterruptedException) {
            }
        } finally {
            for ((_, sid) in loads) {
                testCaptures.remove(sid)
                runCatching { engine.destroyScript(sid) }
            }
        }
        val logs = ArrayList<Map<String, Any?>>()
        val errors = ArrayList<Map<String, Any?>>()
        for (cap in captures) {
            val snapshot = synchronized(cap.lines) { cap.lines.toList() }
            for (raw in snapshot) {
                val parsed = ScriptLog.parse(raw, null)
                parsed.log?.let { line ->
                    if (line.message.startsWith("[AndHook] prelude:") && line.level != "error") return@let
                    logs.add(mapOf("level" to line.level, "message" to line.message))
                    if (line.level == "error" && parsed.record?.type != "ERROR") {
                        errors.add(mapOf("kind" to "log", "message" to line.message))
                    }
                }
                parsed.record?.let { rec ->
                    val title = listOf(rec.className, rec.methodName).filter { it.isNotBlank() }.joinToString("#")
                    if (rec.type == "ERROR") {
                        val detail = rec.result.ifBlank { "脚本运行错误" }
                        errors.add(mapOf("kind" to "error", "message" to detail, "stack" to rec.stack.take(1000)))
                        if (parsed.log?.level != "error") {
                            logs.add(mapOf("level" to "error", "message" to "[ERROR] $detail"))
                        }
                    } else {
                        val summary = rec.result.ifBlank { rec.params }
                        val text = ("[${rec.type}] " + (if (title.isNotBlank()) "$title " else "") + summary).trim()
                        logs.add(mapOf("level" to "info", "message" to text))
                    }
                }
            }
        }
        val ok = errors.isEmpty()
        val result = LinkedHashMap<String, Any?>()
        result["ok"] = ok
        result["stage"] = "done"
        result["loadedPids"] = loads.map { it.first.pid }
        result["logs"] = logs.takeLast(100)
        result["errors"] = errors.take(20)
        result["messageCount"] = logs.size
        if (firstLoadError.isNotBlank()) result["warning"] = firstLoadError
        return result
    }

    // ---- read side ------------------------------------------------------------

    private fun buildRuntimeMap(pkg: String): Map<String, Any?> {
        val rt = runtimes[pkg]
        return mapOf(
            "pkg" to pkg,
            "pid" to (rt?.mainPid ?: 0),
            "injected" to (rt?.injected == true),
            "scriptCount" to (rt?.scriptCount ?: 0),
            "loadedScripts" to (rt?.loadedScripts ?: emptyList<String>()),
            "lastError" to (rt?.lastError ?: ""),
            "mainArtLikely" to (rt?.mainArtLikely != false),
            "sessions" to (rt?.sessions?.values?.map {
                mapOf("pid" to it.pid, "sessionId" to it.sessionId, "scripts" to it.scripts.keys.toList())
            } ?: emptyList<Any>()),
        )
    }

    private fun emptyRuntimeMap(pkg: String): Map<String, Any?> = mapOf(
        "pkg" to pkg,
        "pid" to 0,
        "injected" to false,
        "scriptCount" to 0,
        "loadedScripts" to emptyList<String>(),
        "lastError" to "",
        "mainArtLikely" to true,
        "sessions" to emptyList<Any>(),
    )

    /**
     * Rebuilds immutable read snapshots while the caller holds the lifecycle monitor.
     * UI/status reads use these snapshots so they never block behind a native attach
     * or a 600ms watcher process scan.
     */
    private fun publishStateSnapshots() {
        val rtMap = LinkedHashMap<String, Map<String, Any?>>()
        val pkgs = LinkedHashSet<String>()
        pkgs.addAll(runtimes.keys)
        for (pkg in pkgs) rtMap[pkg] = buildRuntimeMap(pkg)
        val scriptMap = HashMap<String, Map<String, Map<String, Any?>>>()
        for ((pkg, states) in scriptStates) {
            scriptMap[pkg] = states.mapValues { it.value.snapshot() }
        }
        val loadedMap = HashMap<String, Set<String>>()
        val pidsMap = HashMap<String, Set<Int>>()
        for ((pkg, rt) in runtimes) {
            loadedMap[pkg] = rt.sessions.values.flatMap { it.scripts.keys }.toSet()
            pidsMap[pkg] = rt.sessions.keys.toSet()
        }
        runtimeSnapshots = rtMap
        scriptStatusSnapshots = scriptMap
        loadedScriptsSnapshots = loadedMap
        attachedPidsSnapshots = pidsMap
    }

    private fun notifyChanged() {
        publishStateSnapshots()
        onStatusChanged()
    }

    /** Non-blocking runtime state for list/detail UI rows. */
    fun snapshotMap(pkg: String): Map<String, Any?> = runtimeSnapshots[pkg] ?: emptyRuntimeMap(pkg)

    /** Non-blocking runtime list for status polling; includes enabled apps with no session yet. */
    fun runtimesSnapshot(): List<Map<String, Any?>> {
        val out = LinkedHashMap<String, Map<String, Any?>>()
        runtimeSnapshots.forEach { (pkg, map) -> out[pkg] = map }
        for (cfg in configStore.listAppConfigs()) {
            if (cfg.enabled && !out.containsKey(cfg.pkg)) out[cfg.pkg] = snapshotMap(cfg.pkg)
        }
        return out.values.toList()
    }

    fun scriptStatusSnapshot(pkg: String, name: String): Map<String, Any?> =
        scriptStatusSnapshots[pkg]?.get(name) ?: ScriptStatusState().snapshot()

    fun scriptStatusesSnapshot(pkg: String): Map<String, Map<String, Any?>> =
        scriptStatusSnapshots[pkg] ?: emptyMap()

    fun loadedScriptNamesSnapshot(pkg: String): Set<String> = loadedScriptsSnapshots[pkg] ?: emptySet()

    fun sessionPidsSnapshot(pkg: String): Set<Int> = attachedPidsSnapshots[pkg] ?: emptySet()

    @Synchronized
    fun getRuntime(pkg: String): AppRuntime? = runtimes[pkg]

    fun enabledAppConfigs(): List<AppConfig> = configStore.listAppConfigs().filter { it.enabled }

    fun resetBackoff(pkg: String) {
        backoffs.remove(pkg)
    }

    fun backoffState(pkg: String): Backoff = backoffs[pkg] ?: Backoff()

    private fun scheduleBackoff(pkg: String) {
        val b = backoffs.computeIfAbsent(pkg) { Backoff() }
        b.failures += 1
        val delays = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L)
        val delay = delays[(b.failures - 1).coerceIn(0, delays.size - 1)]
        b.nextAttemptAt = System.currentTimeMillis() + delay
    }

    /** Frozen apps are expected to recover quickly once the user brings them to foreground. */
    private fun scheduleFrozenBackoff(pkg: String) {
        val b = backoffs.computeIfAbsent(pkg) { Backoff() }
        b.nextAttemptAt = System.currentTimeMillis() + 2_000L
    }

    @Synchronized
    fun runtimeMap(pkg: String): Map<String, Any?> = buildRuntimeMap(pkg)

    @Synchronized
    fun sessionPids(pkg: String): Set<Int> = runtimes[pkg]?.sessions?.keys?.toSet() ?: emptySet()

    @Synchronized
    fun runtimesMap(): List<Map<String, Any?>> {
        val pkgs = LinkedHashSet<String>()
        pkgs.addAll(runtimes.keys)
        configStore.listAppConfigs().filter { it.enabled }.forEach { pkgs.add(it.pkg) }
        return pkgs.map { runtimeMap(it) }
    }

    @Synchronized
    fun loadedScriptNames(pkg: String): Set<String> = runtimes[pkg]?.sessions?.values?.flatMap { it.scripts.keys }?.toSet() ?: emptySet()

    // ---- process discovery ------------------------------------------------------

    fun listProcesses(): List<ProcEntry> {
        val fromProc = readProcProcesses()
        // On older Android versions /proc is readable and gives exact cmdline+metadata.
        // Android 16 may expose only a handful of own pids, so require several other
        // processes with PPid metadata before trusting /proc as the full table.
        val readableOthers = fromProc.count { it.pid != android.os.Process.myPid() && it.ppid > 0 }
        if (readableOthers >= 5) return fromProc
        // Fast path for hidepid devices: once the root table is warm, do not pay for
        // a Frida enumerateProcesses RPC on every 600ms watcher tick.
        cachedRootProcesses()?.let { return it }
        val fromRoot = listProcessesViaRoot()
        if (fromRoot.isNotEmpty()) return fromRoot
        val info = server.serverInfo
        if (info.connected && info.deviceId >= 0) {
            val fromFrida = runCatching {
                engine.enumerateProcesses(info.deviceId).map {
                    val meta = readProcMeta(it.pid.toString())
                    ProcEntry(it.pid, it.name, meta.first, meta.second, meta.third)
                }
            }.getOrNull()
            if (!fromFrida.isNullOrEmpty()) return fromFrida
        }
        return fromProc
    }

    /** Parses `ps -A -o PID,PPID,UID,ARGS` (or NAME fallback) into ProcEntry rows. */
    private fun parseProcTable(text: String): List<ProcEntry> {
        val out = ArrayList<ProcEntry>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"), limit = 4)
            if (parts.size < 4) continue
            val pid = parts[0].toIntOrNull() ?: continue
            val ppid = parts[1].toIntOrNull() ?: 0
            val uid = parts[2].toIntOrNull() ?: -1
            val name = parts[3].trim()
            if (pid <= 0 || name.isEmpty()) continue
            out.add(ProcEntry(pid, name, uid, ppid, 0))
        }
        return out
    }

    /** Parses default `ps -A` output by locating PID/PPID/NAME columns in the header. */
    private fun parseDefaultProcTable(text: String): List<ProcEntry> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size < 2) return emptyList()
        val header = lines.first().split(Regex("\\s+"))
        val pidIdx = header.indexOfFirst { it.equals("PID", ignoreCase = true) }
        val ppidIdx = header.indexOfFirst { it.equals("PPID", ignoreCase = true) }
        val nameIdx = header.indexOfFirst { it.equals("NAME", ignoreCase = true) }
        if (pidIdx < 0 || ppidIdx < 0 || nameIdx < 0) return emptyList()
        val out = ArrayList<ProcEntry>()
        for (line in lines.drop(1)) {
            val parts = line.split(Regex("\\s+"))
            if (parts.size <= maxOf(pidIdx, ppidIdx, nameIdx)) continue
            val pid = parts[pidIdx].toIntOrNull() ?: continue
            val ppid = parts[ppidIdx].toIntOrNull() ?: 0
            val name = parts.drop(nameIdx).joinToString(" ").trim()
            if (pid <= 0 || name.isEmpty()) continue
            out.add(ProcEntry(pid, name, -1, ppid, 0))
        }
        return out
    }

    /**
     * Root process table for Android 16 where an app uid cannot read other pids'
     * /proc metadata. Cached briefly so the 600ms watcher does not spawn su every tick.
     */
    private fun cachedRootProcesses(): List<ProcEntry>? {
        val now = System.currentTimeMillis()
        return if (rootProcCacheAt > 0 && now - rootProcCacheAt < 1_000L && rootProcCache.isNotEmpty()) rootProcCache else null
    }

    /**
     * Root process table for Android 16 where an app uid cannot read other pids'
     * /proc metadata. Cached briefly so the 600ms watcher does not spawn su every tick.
     * Intentionally does not take the RuntimeManager lifecycle monitor.
     */
    private fun listProcessesViaRoot(): List<ProcEntry> {
        cachedRootProcesses()?.let { return it }
        if (!su.isRootAvailable()) return emptyList()
        synchronized(rootProcRefreshLock) {
            cachedRootProcesses()?.let { return it }
            var out = emptyList<ProcEntry>()
            val full = runCatching { su.run(RootCommands.listProcesses(), timeoutSec = 4) }.getOrNull()
            if (full?.ok == true) out = parseProcTable(full.output)
            if (out.isEmpty()) {
                val byName = runCatching { su.run(RootCommands.listProcessesByName(), timeoutSec = 4) }.getOrNull()
                if (byName?.ok == true) out = parseProcTable(byName.output)
            }
            if (out.isEmpty()) {
                val dflt = runCatching { su.run(RootCommands.listProcessesDefault(), timeoutSec = 4) }.getOrNull()
                if (dflt?.ok == true) out = parseDefaultProcTable(dflt.output)
            }
            rootProcCacheAt = System.currentTimeMillis()
            rootProcCache = out
            return out
        }
    }

    private fun readProcProcesses(): List<ProcEntry> {
        val out = ArrayList<ProcEntry>()
        val names = File("/proc").list() ?: return out
        for (n in names) {
            val pid = n.toIntOrNull() ?: continue
            val bytes = runCatching { File("/proc/$n/cmdline").readBytes() }.getOrNull() ?: continue
            if (bytes.isEmpty()) continue
            val name = String(bytes, Charsets.UTF_8).substringBefore('\u0000').trim()
            if (name.isNotEmpty()) {
                val meta = readProcMeta(n)
                out.add(ProcEntry(pid, name, meta.first, meta.second, meta.third))
            }
        }
        return out
    }

    /** Returns (uid, ppid, threads) from /proc/<pid>/status; missing values are -1/0. */
    private fun readProcMeta(pid: String): Triple<Int, Int, Int> {
        val status = runCatching { File("/proc/$pid/status").readText() }.getOrNull() ?: return Triple(-1, 0, 0)
        var uid = -1
        var ppid = 0
        var threads = 0
        for (line in status.lineSequence()) {
            when {
                line.startsWith("Uid:") -> uid = line.trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: -1
                line.startsWith("PPid:") -> ppid = line.trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
                line.startsWith("Threads:") -> threads = line.trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
            }
        }
        return Triple(uid, ppid, threads)
    }

    /** Application UID for [pkg] (used to match processes that renamed their argv[0]). */
    fun appUid(pkg: String): Int = uidCache[pkg] ?: runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).uid
    }.getOrDefault(-1).also { if (it > 0) uidCache[pkg] = it }

    private fun targetLabel(pkg: String): String {
        configStore.getAppConfig(pkg)?.appName?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        }.getOrDefault("")
    }

    /**
     * Android 16 cgroup-v2 freezer freezes cached app processes without changing
     * /proc/<pid>/stat state to T/t. Resolve the process's cgroup path and read
     * `cgroup.freeze`; fall back to the root glob when /proc or cgroupfs is not
     * readable by the app process.
     */
    private fun cgroupFreezeFile(pid: Int): File? {
        val lines = runCatching { File("/proc/$pid/cgroup").readLines() }.getOrNull() ?: return null
        for (line in lines) {
            val sep = line.indexOf("::")
            if (sep < 0) continue
            val rel = line.substring(sep + 2).trim().removePrefix("/")
            if (rel.isEmpty()) continue
            val f = File("/sys/fs/cgroup/$rel/cgroup.freeze")
            if (f.isFile) return f
        }
        return null
    }

    private fun cgroupFreezeRaw(pid: Int, allowRoot: Boolean = true): List<String> {
        val direct = cgroupFreezeFile(pid)
        if (direct != null) {
            val v = runCatching { direct.readText().trim() }.getOrNull()
            if (v != null) return v.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }
        if (!allowRoot || !su.isRootAvailable()) return emptyList()
        val r = su.run(RootCommands.readCgroupFreeze(pid), timeoutSec = 2)
        if (!r.ok) return emptyList()
        return r.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun statStopped(pid: Int): Boolean {
        val stat = runCatching { File("/proc/$pid/stat").readText() }.getOrNull() ?: return false
        val idx = stat.lastIndexOf(')')
        if (idx < 0 || idx + 2 >= stat.length) return false
        val state = stat[idx + 2]
        return state == 'T' || state == 't'
    }

    /** Frozen by cgroup freezer or stopped (T/t) — frida 17 refuses to attach to frozen targets. */
    fun isFrozen(pid: Int): Boolean = statStopped(pid) || cgroupFreezeRaw(pid, allowRoot = false).any { it == "1" }

    /** Like [isFrozen] but falls back to a root-shell read when /proc or cgroupfs is restricted. */
    private fun isFrozenRobust(pid: Int): Boolean = statStopped(pid) || cgroupFreezeRaw(pid, allowRoot = true).any { it == "1" }

    /**
     * Tries to clear cgroup.freeze (Android 16 apps uid cgroup) via root when available.
     * Returns true when the target is no longer frozen/stopped.
     */
    fun unfreezeProcess(pid: Int): Boolean {
        if (!isFrozenRobust(pid)) return true
        val direct = cgroupFreezeFile(pid)
        if (direct != null) {
            runCatching { direct.writeText("0") }
        }
        if (isFrozenRobust(pid) && su.isRootAvailable()) {
            val r = su.run(RootCommands.unfreezePid(pid), timeoutSec = 4)
            if (!r.ok) {
                engineLog.warn("unfreeze pid=$pid failed: ${(r.output + r.error).take(160)}")
            }
        }
        repeat(6) {
            if (!isFrozenRobust(pid)) return true
            Thread.sleep(50)
        }
        return !isFrozenRobust(pid)
    }

    private fun isFrozenError(message: String): Boolean {
        val m = message.lowercase()
        return m.contains("frozen") || m.contains("freezer") || m.contains("freeze")
    }

    private fun attachHint(msg: String): String = when {
        isFrozenError(msg) -> "目标进程被系统冻结，请将其切到前台后重试"
        msg.contains("not found", true) || msg.contains("no such process", true) -> "进程可能已退出，请重启应用后重试"
        msg.contains("permission", true) -> "frida-server 权限不足，请检查注入源是否以 root 运行"
        else -> "查看引擎日志与记录中心了解详情"
    }

    companion object {
        const val MAX_FIELD_CHARS = 32 * 1024
        const val REASON_APPLICATION_REQUESTED = 1
        const val REASON_PROCESS_REPLACED = 2
        const val REASON_PROCESS_TERMINATED = 3
        const val REASON_CONNECTION_TERMINATED = 4
        const val REASON_DEVICE_LOST = 5

        /**
         * FridaSessionDetachReason has no separate CRASHED value (4 is CONNECTION_TERMINATED):
         * a crashed target is reported as PROCESS_TERMINATED with a non-empty crash summary.
         */
        /** True when a frida-core error string means the session/transport is gone. */
        fun isSessionDeadError(message: String): Boolean {
            val m = message.lowercase()
            return m.contains("session is detached") || m.contains("session not found") ||
                m.contains("connection is closed") || m.contains("connection closed") ||
                m.contains("transport") && (m.contains("closed") || m.contains("lost")) ||
                m.contains("device lost")
        }

        fun isCrashDetach(reason: Int, crash: String): Boolean = SessionExit.isCrashDetach(reason, crash)

        fun detachReasonName(reason: Int): String = SessionExit.detachReasonName(reason)

        /** Repeated taps / queued UI requests within this window collapse into one relaunch. */
        const val RELAUNCH_COALESCE_MS = 1_500L

        /** How long a spawned process must stay alive before we consider spawn usable. */
        const val SPAWN_HEALTH_MS = 900L

        /**
         * Watcher ticks snapshot the process list before iterating; sessions created
         * while that snapshot is being processed must not be pruned as "gone".
         */
        fun shouldPruneSession(createdAt: Long, tickStartedAt: Long, pid: Int, alivePids: Set<Int>): Boolean =
            createdAt < tickStartedAt && pid !in alivePids

        fun shouldCoalesceRelaunch(lastAt: Long, now: Long, windowMs: Long = RELAUNCH_COALESCE_MS): Boolean =
            lastAt > 0L && now >= lastAt && now - lastAt < windowMs

        /**
         * Failures caused by a target that is still starting, frozen by the OS or dying
         * between process enumeration and attach. These are retried on the next watcher tick.
         */
        fun isTransientAttachError(message: String): Boolean {
            val m = message.lowercase()
            return m.contains("timeout") || m.contains("timed out") ||
                m.contains("cancelled") || m.contains("canceled") ||
                m.contains("frozen") || m.contains("freezer") ||
                m.contains("not found") || m.contains("no such process") ||
                m.contains("gone") || m.contains("detached") ||
                m.contains("connection") || m.contains("device lost")
        }
    }
}