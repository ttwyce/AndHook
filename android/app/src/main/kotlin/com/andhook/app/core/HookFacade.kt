package com.andhook.app.core

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.andhook.app.core.frida.AppRepository
import com.andhook.app.core.frida.FridaEngine
import com.andhook.app.core.frida.FridaCompat
import com.andhook.app.core.frida.JsSyntaxCheck
import com.andhook.app.core.frida.RootCommands
import com.andhook.app.core.frida.ProcessMatch
import com.andhook.app.core.frida.RuntimeManager
import com.andhook.app.core.frida.ScriptManager
import com.andhook.app.core.frida.ScriptNames
import com.andhook.app.core.frida.ScriptTemplates
import com.andhook.app.core.frida.ServerManager
import com.andhook.app.core.frida.SuManager
import com.andhook.app.core.frida.TargetWatcher
import com.andhook.app.core.hook.DexParser
import com.andhook.app.core.hook.HookSource
import com.andhook.app.core.hook.SmaliParser
import com.andhook.app.core.mcp.Auth
import com.andhook.app.core.mcp.McpRouter
import com.andhook.app.core.mcp.McpServer
import com.andhook.app.core.mcp.McpTools
import com.andhook.app.core.model.HookConfig
import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.Settings
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The single entry point shared by the Flutter UI (via [CorePlugin]) and the
 * built-in MCP server (via [com.andhook.app.core.mcp.McpTools]). All mutating
 * operations run on one serial executor ("andhook-facade") so UI and MCP
 * calls never race (DESIGN §5.5).
 */
class HookFacade(private val context: Context) {
    val appContext: Context = context.applicationContext
    val filesDir: File = context.filesDir
    val configStore = ConfigStore(File(filesDir, "config"))
    val eventBus = EventBus()
    val engineLog = EngineLog(File(filesDir, "logs"))
    val dexDumpStore = com.andhook.app.core.frida.DexDumpStore(
        File(filesDir, "dex_dump"),
        File(appContext.cacheDir, "dump_export"),
    )

    @Volatile
    var settings: Settings = configStore.loadSettings()

    private val autoDexExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-auto-dex").apply { isDaemon = true }
    }
    private val autoDexDumped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val dexDumpRunning = AtomicBoolean(false)

    val engine = FridaEngine { msg -> engineLog.info(msg) }
    val su = SuManager { msg -> engineLog.info(msg) }
    val serverManager = ServerManager(appContext, engine, su) { msg -> engineLog.info(msg) }
    val appRepo = AppRepository(appContext)
    val scriptManager = ScriptManager(filesDir, appContext.assets)
    val recordSink = RecordSink(appContext) { settings.maxRecordsMb.toLong() * 1024L * 1024L }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-facade").apply { isDaemon = true }
    }
    private val readExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "andhook-read").apply { isDaemon = true }
    }
    private val iconExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-icons").apply { isDaemon = true }
    }
    private val callbackExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-callbacks").apply { isDaemon = true }
    }
    private val scriptReloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-script-reload").apply { isDaemon = true }
    }
    // TargetWatcher runs on its own single thread so a slow native attach / process
    // enumeration never blocks UI button calls queued on the facade executor.
    private val watcherExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-watcher-worker").apply { isDaemon = true }
    }
    private val lanes = FacadeLanes(executor, readExecutor, iconExecutor)
    private val scriptReloadLock = Any()
    private val scriptReloadDirty = HashSet<String>()
    private val scriptReloadQueued = HashSet<String>()

    // ---- network capture store (M9) ------------------------------------------
    private val netCapture = java.util.Collections.synchronizedSet(HashSet<String>())
    private val netEvents = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
    private val netBodies = java.util.Collections.synchronizedMap(HashMap<Long, String>())
    private val netSeq = AtomicLong(0L)

    private val generatedSource: (AppConfig) -> String = { cfg ->
        HookSource.generate(cfg, settings, netCapture.contains(cfg.pkg))
    }

    val runtime = RuntimeManager(
        context = appContext,
        engine = engine,
        server = serverManager,
        su = su,
        configStore = configStore,
        scriptManager = scriptManager,
        recordSink = recordSink,
        engineLog = engineLog,
        eventBus = eventBus,
        settingsProvider = { settings },
        generatedSource = generatedSource,
        post = { r -> callbackExecutor.execute(r) },
        onStatusChanged = { emitStatus(checkEmbedded = false) },
        onInjectSuccess = { pkg, pid, scriptCount, mode ->
            val name = configStore.getAppConfig(pkg)?.appName?.takeIf { it.isNotBlank() } ?: pkg
            if (settings.notifyOnInjectSuccess) {
                InjectNotifier.notifySuccess(appContext, name, pkg, pid, scriptCount, mode)
            }
            eventBus.emit(
                "injectSuccess",
                mapOf(
                    "pkg" to pkg, "appName" to name, "pid" to pid,
                    "scriptCount" to scriptCount, "mode" to mode,
                    "ts" to System.currentTimeMillis(),
                ),
            )
            scheduleAutoDexDump(pkg, pid)
        },
    )

    val watcher = TargetWatcher(
        runtime = runtime,
        server = serverManager,
        settingsProvider = { settings },
        post = { r -> watcherExecutor.execute(r) },
        log = { msg -> engineLog.warn(msg) },
        infoLog = { msg -> engineLog.info(msg) },
    )

    val mcpTools = McpTools(
        call = { method, args -> dispatch(method, args) },
        info = { mcpStatusMap() },
        exportDir = File(filesDir, "exports"),
    )
    val mcpRouter = McpRouter(mcpTools, serverVersion = McpRouter.APP_VERSION, log = { msg -> engineLog.info(msg) })
    val mcpServer = McpServer(mcpRouter, tokenProvider = { settings.mcpToken }, log = { msg -> engineLog.info(msg) })

    init {
        serverManager.configure(settings.injectMode, settings.host, settings.port, settings.embeddedPort)
        runtime.netSink = { pkg, pid, script, payload -> onNetEvent(pkg, pid, script, payload) }
    }

    fun start() {
        engineLog.pruneOldFiles()
        val recoveredSessions = runCatching { recordSink.recoverStaleLogSessions() }.getOrDefault(0)
        if (recoveredSessions > 0) engineLog.warn("recovered $recoveredSessions stale log session(s) from previous process")
        engineLog.info("HookFacade started (injectMode=${settings.injectMode}, endpoint=${serverManager.currentAddress()})")
        // Everything including the first status snapshot runs off the main thread: statusMap()
        // performs root detection (su) and embedded-server checks that can take seconds.
        executor.execute {
            runCatching {
                if (settings.injectMode == "embedded") serverManager.refreshEmbedded(force = true)
                if (settings.injectMode == "external" || serverManager.embedded.running) serverManager.reconnect()
            }
            watcher.start()
            syncMcp()
            emitStatus()
        }
    }

    /** Starts/stops/rebinds the MCP server to match the current settings (called on the facade executor). */
    private fun syncMcp() {
        if (settings.mcpEnabled) {
            if (!mcpServer.isRunning || mcpServer.port != settings.mcpPort || mcpServer.lan != settings.mcpLan) {
                runCatching { mcpServer.start(settings.mcpPort, settings.mcpLan) }
                    .onFailure { engineLog.error("MCP start failed: ${it.message}") }
            }
        } else if (mcpServer.isRunning) {
            mcpServer.stop()
        }
    }

    fun close() {
        runCatching { mcpServer.stop() }
        runCatching { watcher.stop() }
        runCatching { watcherExecutor.shutdownNow() }
        runCatching { runtime.resetSessions("service stopped") }
        runCatching { serverManager.stopEmbedded() }
        runCatching { lanes.shutdownNow() }
        runCatching { callbackExecutor.shutdownNow() }
        runCatching { scriptReloadExecutor.shutdownNow() }
        runCatching { autoDexExecutor.shutdownNow() }
        runCatching { recordSink.close() }
        engineLog.info("HookFacade closed")
    }

    fun <T> runOp(timeoutSec: Long = 60, block: () -> T): T =
        lanes.submit("write", timeoutSec, block)

    /** MethodChannel / MCP entry point. Reads, writes and icon work use separate lanes. */
    fun dispatch(method: String, args: JSONObject): Any? =
        lanes.submit(method, 60) { handle(method, args) }

    /**
     * Schedules a coalesced full script reload on a dedicated worker and returns
     * immediately so toggling hooks/extensions/scripts never waits on a slow target.
     */
    private fun scheduleFullReload(pkg: String): Map<String, Any?> {
        val attached = runtime.sessionPidsSnapshot(pkg).isNotEmpty()
        // Always queue the reload (not only when the snapshot already shows a
        // session): it is a cheap no-op when unattached, and catches the race
        // where the config change landed while an attach was still finishing.
        val submit = synchronized(scriptReloadLock) {
            scriptReloadDirty.add(pkg)
            scriptReloadQueued.add(pkg)
        }
        if (submit) scriptReloadExecutor.execute { runReloadLoop(pkg) }
        return mapOf("ok" to true, "pkg" to pkg, "attached" to attached, "queued" to true)
    }

    private fun runReloadLoop(pkg: String) {
        try {
            while (true) {
                synchronized(scriptReloadLock) { scriptReloadDirty.remove(pkg) }
                runtime.reloadScripts(pkg, null)
                val hasMore = synchronized(scriptReloadLock) {
                    if (!scriptReloadDirty.contains(pkg)) {
                        scriptReloadQueued.remove(pkg)
                        false
                    } else true
                }
                if (!hasMore) return
            }
        } catch (t: Throwable) {
            engineLog.warn("script reload failed for $pkg: ${t.message ?: t.javaClass.simpleName}", pkg)
            val resubmit = synchronized(scriptReloadLock) {
                scriptReloadQueued.remove(pkg)
                if (scriptReloadDirty.contains(pkg)) scriptReloadQueued.add(pkg) else false
            }
            if (resubmit) scriptReloadExecutor.execute { runReloadLoop(pkg) }
        }
    }

    internal fun handle(method: String, a: JSONObject): Any? = when (method) {
        // ---- settings / status ------------------------------------------
        "getStatus" -> statusMap()
        "getSettings" -> settings.toJson().toMap()
        "setSettings" -> applySettings(a.obj("settings") ?: JSONObject())
        "ping" -> mapOf("ok" to true, "time" to System.currentTimeMillis())
        "refreshRoot", "checkRoot" -> {
            val r = su.rootStatus(force = true)
            emitStatus()
            mapOf("ok" to true, "root" to r.toMap())
        }

        // ---- injection source (M1) --------------------------------------
        "setInjectMode" -> setInjectMode(a)
        "testConnection" -> serverManager.testConnection(a.str("host", settings.host), a.int("port", settings.port)).toMap()
        "startEmbedded" -> {
            val result = serverManager.startEmbedded()
            runtime.resetSessions("")
            emitStatus()
            mapOf("ok" to true) + serverManager.embeddedMap() + mapOf("pid" to result.pid, "version" to result.version)
        }
        "stopEmbedded" -> {
            runtime.resetSessions("内置 frida-server 已停止")
            serverManager.stopEmbedded()
            emitStatus()
            mapOf("ok" to true) + serverManager.embeddedMap()
        }
        "startServer" -> {
            val ok = if (settings.injectMode == "embedded") {
                serverManager.startEmbedded()
                runtime.resetSessions("")
                true
            } else {
                serverManager.connectExternal(a.str("host", settings.host), a.int("port", settings.port))
            }
            runtime.resetSessions(if (ok) "" else "frida-server 未连接")
            emitStatus()
            if (!ok) {
                throw CoreException(
                    "SERVER_NOT_CONNECTED",
                    serverManager.serverInfo.lastError.ifBlank { "connect failed" },
                    "请确认 frida-server 正在运行，且 host/port 配置正确",
                )
            }
            mapOf("ok" to true, "server" to serverManager.serverMap())
        }
        "stopServer" -> {
            serverManager.disconnect()
            runtime.resetSessions("已断开与 frida-server 的连接")
            emitStatus()
            mapOf("ok" to true, "server" to serverManager.serverMap())
        }
        "serverStatus" -> mapOf("server" to serverManager.serverMap(), "embedded" to serverManager.embeddedMap())

        // ---- apps (M2) --------------------------------------------------
        "appList" -> mapOf(
            "apps" to appListMaps(
                includeSystem = a.bool("includeSystem", false),
                limit = a.int("limit", 500),
                includeIcons = a.bool("includeIcons", true),
                configuredOnly = a.bool("configuredOnly", false),
            )
        )
        "appIcons" -> appIcons(a)
        "appGet" -> appGet(a.str("pkg"))
        "appSetEnabled", "setAppEnabled" -> {
            val pkg = a.str("pkg")
            val enabled = a.bool("enabled", false)
            if (enabled && !settings.autoAttach) {
                // Enabling an app explicitly is an opt-in for target auto-attach.
                applySettings(JSONObject().put("autoAttach", true))
            }
            val result = runtime.setAppEnabled(pkg, enabled, appRepo.labelOf(pkg))
            val delaySec = configStore.getAppConfig(pkg)?.injectDelaySec ?: 0
            if (enabled) {
                if (delaySec == 0) {
                    if (serverManager.serverInfo.connected) watcher.requestImmediateAttach(pkg)
                } else {
                    engineLog.info("app $pkg enabled; attach will wait ${delaySec}s (inject timing)")
                    watcher.requestDelayedAttach(pkg, delaySec)
                }
            } else {
                watcher.requestDetach(pkg, "disabled")
            }
            result
        }
        "appSetAutoAttach" -> runtime.setAppAutoAttach(
            a.str("pkg"), a.bool("autoAttach", true),
            if (a.has("autoAttachSubprocess")) a.bool("autoAttachSubprocess") else null,
        )
        "appSetAutoDexDump" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            val enabled = if (a.has("autoDexDump")) a.bool("autoDexDump", false) else a.bool("enabled", false)
            val result = runtime.setAppAutoDexDump(pkg, enabled)
            if (enabled) {
                val rt = runtime.snapshotMap(pkg)
                val pid = (rt["pid"] as? Number)?.toInt() ?: 0
                if (rt["injected"] == true && pid > 0) scheduleAutoDexDump(pkg, pid)
            }
            result
        }
        "appSetInjectTiming" -> {
            val pkg = a.str("pkg")
            val current = configStore.getAppConfig(pkg)
            val delay = when {
                a.has("injectDelaySec") -> a.int("injectDelaySec", 0)
                a.has("delaySec") -> a.int("delaySec", 0)
                else -> current?.injectDelaySec ?: 0
            }
            val filter = if (a.has("processFilter")) a.str("processFilter") else current?.processFilter.orEmpty()
            val res = runtime.setAppInjectTiming(pkg, delay, filter)
            watcher.cancelDelayedAttach(pkg)
            val cfg = configStore.getAppConfig(pkg)
            if (cfg?.enabled == true && cfg.autoAttach == false) {
                if (cfg.injectDelaySec == 0) {
                    if (serverManager.serverInfo.connected) watcher.requestImmediateAttach(pkg)
                } else {
                    watcher.requestDelayedAttach(pkg, cfg.injectDelaySec)
                }
            }
            res
        }
        "appAttach", "attach" -> runtime.attach(a.str("pkg"), "manual")
        "appDetach", "detach" -> runtime.detach(a.str("pkg"), "manual")
        "appRelaunch", "relaunch" -> runtime.relaunch(a.str("pkg"))
        "appPid" -> appPid(a.str("pkg"))

        // ---- hook configs (M6) ------------------------------------------
        "hookList" -> hookList(a.str("pkg"))
        "hookGet" -> mapOf("pkg" to a.str("pkg"), "hook" to hookGet(a.str("pkg"), a.str("id")).toJson().toMap())
        "hookAdd", "hookCreate" -> hookAdd(a)
        "hookUpdate", "hookEdit" -> hookUpdate(a)
        "hookDelete", "hookRemove" -> hookDelete(a.str("pkg"), a.str("id"))
        "hookToggle" -> hookToggle(a.str("pkg"), a.str("id"), a.bool("enable", true))
        "hookExportJs" -> hookExportJs(a.str("pkg"))

        // ---- extensions (M7) --------------------------------------------
        "extensionGet" -> extensionGet(a.str("pkg"))
        "extensionPatch", "extensionSet" -> extensionPatch(a)
        "extensionOptions" -> extensionOptions(a.str("pkg"))
        "extensionReset" -> extensionReset(a.str("pkg"))

        // ---- scripts (M3) -----------------------------------------------
        "listScripts" -> mapOf("pkg" to a.str("pkg"), "scripts" to scriptMaps(a.str("pkg")))
        "scriptOverview" -> scriptOverview()
        "scriptGet" -> scriptGet(a.str("pkg"), a.str("name"))
        "saveScript", "scriptSave" -> saveScript(a.str("pkg"), a.str("name"), a.str("code"), if (a.has("enabled")) a.bool("enabled") else null)
        "scriptImport" -> scriptImport(a)
        "deleteScript", "scriptDelete" -> deleteScript(a.str("pkg"), a.str("name"))
        "setScriptEnabled", "scriptEnable" -> setScriptEnabled(a.str("pkg"), a.str("name"), a.bool("enabled", true))
        "renameScript", "scriptRename" -> renameScript(a.str("pkg"), a.str("oldName"), a.str("newName", a.str("name")))
        "scriptReload" -> runtime.reloadScripts(a.str("pkg"), a.str("name").takeIf { it.isNotBlank() }?.let { listOf(it) })
        "scriptCheck" -> scriptCheck(a.str("code"))
        "scriptTestRun" -> scriptTestRun(a)
        "scriptStatus" -> {
            val pkg = a.str("pkg")
            if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
            val name = a.str("name")
            if (name.isNotBlank()) {
                mapOf("pkg" to pkg, "name" to name, "status" to runtime.scriptStatusSnapshot(pkg, name))
            } else {
                mapOf("pkg" to pkg, "statuses" to runtime.scriptStatusesSnapshot(pkg))
            }
        }
        "scriptTemplates" -> mapOf("templates" to ScriptTemplates.ALL.map { it.toMap() })
        "scriptLogs" -> {
            val limit = a.int("limit", 200).coerceIn(1, 1000)
            val items = recordSink.queryLogs(
                pkg = a.str("pkg").takeIf { it.isNotBlank() },
                sessionId = optionalLong(a, "sessionId"),
                script = a.str("script").takeIf { it.isNotBlank() },
                source = a.str("source").takeIf { it.isNotBlank() },
                level = a.str("level").takeIf { it.isNotBlank() },
                keyword = a.str("keyword").takeIf { it.isNotBlank() },
                since = a.long("since", 0L),
                beforeId = a.long("beforeId", 0L),
                limit = limit,
            )
            mapOf("items" to items, "total" to recordSink.countLogs(
                pkg = a.str("pkg").takeIf { it.isNotBlank() },
                sessionId = optionalLong(a, "sessionId"),
                script = a.str("script").takeIf { it.isNotBlank() },
                source = a.str("source").takeIf { it.isNotBlank() },
                level = a.str("level").takeIf { it.isNotBlank() },
                keyword = a.str("keyword").takeIf { it.isNotBlank() },
                since = a.long("since", 0L),
            ), "hasMore" to (items.size >= limit))
        }

        // ---- records & logs (M4) ----------------------------------------
        "getRecords" -> recordList(a)
        "recordList" -> recordList(a)
        "recordGet" -> recordSink.get(a.long("id", 0L))?.toMap()
            ?: throw CoreException("NOT_FOUND", "record not found")
        "recordStats" -> recordSink.stats(a.str("pkg").takeIf { it.isNotBlank() })
        "recordSetState" -> recordSetState(a)
        "recordMarkAllRead" -> mapOf("ok" to true, "updated" to recordSink.markAllRead(a.str("pkg").takeIf { it.isNotBlank() }))
        "recordDelete" -> recordDelete(a)
        "recordClear", "clearRecords" -> {
            val pkg = a.str("pkg").takeIf { it.isNotBlank() }
            val deleted = recordSink.clear(pkg)
            mapOf("ok" to true, "deleted" to deleted)
        }
        "recordExport" -> recordExport(a)
        "logSessions" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            mapOf(
                "pkg" to pkg,
                "sessions" to recordSink.queryLogSessions(pkg, a.int("limit", 100).coerceIn(1, 500)),
            )
        }
        "logList" -> {
            val pkg = a.str("pkg").takeIf { it.isNotBlank() }
            val sessionId = optionalLong(a, "sessionId")
            val script = a.str("script").takeIf { it.isNotBlank() }
            val source = a.str("source").takeIf { it.isNotBlank() }
            val level = a.str("level").takeIf { it.isNotBlank() }
            val keyword = a.str("keyword").takeIf { it.isNotBlank() }
            val since = a.long("since", 0L)
            val beforeId = a.long("beforeId", 0L)
            val limit = a.int("limit", 200).coerceIn(1, 1000)
            val items = recordSink.queryLogs(pkg, sessionId, script, source, level, keyword, since, beforeId, limit)
            mapOf(
                "items" to items,
                "total" to recordSink.countLogs(pkg, sessionId, script, source, level, keyword, since),
                "hasMore" to (items.size >= limit),
            )
        }
        "logExport" -> logExport(a)
        "logDelete" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            val ids = ArrayList<Long>()
            a.optJSONArray("ids")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val id = arr.optLong(i, 0L)
                    if (id > 0) ids.add(id)
                }
            }
            val deleted = recordSink.deleteLogs(
                pkg = pkg,
                sessionId = optionalLong(a, "sessionId"),
                ids = ids,
                script = a.str("script").takeIf { it.isNotBlank() },
                source = a.str("source").takeIf { it.isNotBlank() },
                level = a.str("level").takeIf { it.isNotBlank() },
                keyword = a.str("keyword").takeIf { it.isNotBlank() },
                beforeId = a.long("beforeId", 0L),
            )
            mapOf("ok" to true, "deleted" to deleted)
        }
        "logSessionDelete" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            val sessionId = a.long("sessionId", 0L)
            if (sessionId <= 0) throw CoreException("INVALID_ARGUMENT", "sessionId required", "请选择历史会话")
            val session = recordSink.getLogSession(sessionId)
                ?: throw CoreException("NOT_FOUND", "会话不存在")
            if (session.pkg != pkg) throw CoreException("INVALID_ARGUMENT", "会话不属于该应用")
            if (session.active) {
                throw CoreException("SESSION_ACTIVE", "当前会话仍在运行", "请使用“清空当前会话日志”，或先断开注入")
            }
            recordSink.deleteLogSession(pkg, sessionId)
        }
        "clearLogs" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            recordSink.clearLogs(pkg)
        }
        "getEngineLogs" -> mapOf("items" to engineLog.query(
            pkg = a.str("pkg").takeIf { it.isNotBlank() },
            script = a.str("script").takeIf { it.isNotBlank() },
            since = a.long("since", 0L),
            limit = a.int("limit", 200),
        ).map { it.toMap() })

        // ---- DEX browser & smali (M9) ---------------------------------------
        "dexFiles" -> dexFiles(a.str("pkg"))
        "dexParse" -> dexParse(a)
        "dexDumpRun" -> dexDumpRun(a)
        "dexDumpProfiles" -> dexDumpProfiles(a)
        "dexDumpList" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            dexDumpStore.list(pkg)
        }
        "dexDumpParse" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            dexDumpStore.parse(pkg, a.str("batch").trim(), a.str("file").trim(), a.str("query"), a.int("limit", 100))
        }
        "dexDumpDelete" -> {
            val pkg = a.str("pkg").trim()
            requirePkg(pkg)
            dexDumpStore.delete(pkg, a.str("batch").trim())
        }
        "dexDumpExport" -> dexDumpExport(a)
        "smaliParse" -> smaliParse(a.str("text"))

        // ---- MCP control (M5) ----------------------------------------------
        "mcpStart" -> {
            val patch = JSONObject().put("mcpEnabled", true)
            if (a.has("port")) patch.put("mcpPort", a.int("port", settings.mcpPort))
            if (a.has("lan")) patch.put("mcpLan", a.bool("lan", settings.mcpLan))
            if (a.has("token") && a.str("token").isNotBlank()) patch.put("mcpToken", a.str("token"))
            applySettings(patch)
            mapOf("ok" to true, "mcp" to mcpStatusMap())
        }
        "mcpStop" -> {
            applySettings(JSONObject().put("mcpEnabled", false))
            mapOf("ok" to true, "mcp" to mcpStatusMap())
        }
        "mcpResetToken", "resetMcpToken" -> {
            configStore.resetToken()
            settings = configStore.loadSettings()
            emitStatus()
            mapOf("ok" to true, "mcp" to mcpStatusMap(), "tokenFingerprint" to Auth.fingerprint(settings.mcpToken))
        }
        "mcpInfo" -> mcpStatusMap()

        // ---- network capture (M9) -----------------------------------------
        "netCaptureStart" -> netCaptureSet(a.str("pkg"), true)
        "netCaptureStop" -> netCaptureSet(a.str("pkg"), false)
        "netCaptureStatus" -> mapOf(
            "capturing" to (a.str("pkg").let { it.isNotBlank() && netCapture.contains(it) } || (a.str("pkg").isBlank() && netCapture.isNotEmpty())),
            "packages" to synchronized(netCapture) { netCapture.toList() },
        )
        "netList" -> netList(a)
        "netBody" -> netBody(a)
        "netClear" -> {
            val pkg = a.str("pkg").takeIf { it.isNotBlank() }
            synchronized(netEvents) {
                if (pkg == null) {
                    netEvents.clear(); netBodies.clear()
                } else {
                    val it = netEvents.iterator()
                    while (it.hasNext()) {
                        val ev = it.next()
                        if (ev.optString("pkg") == pkg) { netBodies.remove(ev.optLong("id")); it.remove() }
                    }
                }
            }
            mapOf("ok" to true)
        }

        // ---- export / import / diagnostics (M9) ---------------------------
        "configExport" -> configExport(a)
        "configImport" -> configImport(a)
        "diagRun" -> diagRun(a.str("check", "server"))
        "diagnosticsExport" -> diagnosticsExport()
        "deviceInfo" -> deviceInfo()
        "mcpInfo" -> mcpStatusMap()

        else -> throw CoreException("UNKNOWN_METHOD", "unknown method: $method")
    }

    // ---- injection source helpers -------------------------------------------

    private fun setInjectMode(a: JSONObject): Map<String, Any?> {
        val patch = JSONObject()
        if (a.has("mode")) patch.put("injectMode", a.str("mode", settings.injectMode))
        if (a.has("injectMode")) patch.put("injectMode", a.str("injectMode", settings.injectMode))
        if (a.has("host")) patch.put("host", a.str("host", settings.host))
        if (a.has("port")) patch.put("port", a.int("port", settings.port))
        if (a.has("embeddedPort")) patch.put("embeddedPort", a.int("embeddedPort", settings.embeddedPort))
        val next = applySettings(patch)
        return mapOf("ok" to true, "settings" to next, "server" to serverManager.serverMap())
    }

    fun applySettings(patch: JSONObject): Map<String, Any?> {
        val prev = settings
        val merged = prev.toJson()
        val keys = patch.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            merged.put(k, patch.opt(k))
        }
        val next = Settings.fromJson(merged).normalized()
        if (next.mcpToken.isBlank()) next.mcpToken = prev.mcpToken
        settings = configStore.saveSettings(next)
        engineLog.info("settings updated")
        val endpointChanged = prev.injectMode != next.injectMode ||
            prev.host != next.host ||
            prev.port != next.port ||
            prev.embeddedPort != next.embeddedPort
        serverManager.configure(next.injectMode, next.host, next.port, next.embeddedPort)
        if (endpointChanged) {
            engineLog.info("inject source changed: mode=${next.injectMode}, endpoint=${serverManager.currentAddress()}")
            runtime.resetSessions("注入源已切换")
            runCatching { if (next.injectMode == "embedded") serverManager.refreshEmbedded(force = true) }
            serverManager.reconnect()
        }
        syncMcp()
        emitStatus()
        return settings.toJson().toMap()
    }

    // ---- app helpers ----------------------------------------------------------

    /** New app configs inherit the global "auto dex dump for new apps" default (off by default). */
    private fun newAppConfig(pkg: String, label: String = ""): AppConfig = AppConfig(
        pkg = pkg,
        appName = label.ifBlank { appRepo.labelOf(pkg) }.ifBlank { pkg },
        autoDexDump = settings.autoDexDumpDefault,
    )

    private fun appRow(
        pkg: String,
        label: String,
        icon: String,
        system: Boolean,
        versionName: String,
        uid: Int,
        cfg: AppConfig?,
        rt: Map<String, Any?>,
        missing: Boolean = false,
    ): Map<String, Any?> = LinkedHashMap<String, Any?>().apply {
        put("pkg", pkg)
        put("label", label)
        put("icon", icon)
        put("system", system)
        put("versionName", versionName)
        put("uid", uid)
        put("enabled", cfg?.enabled == true)
        put("configured", cfg != null)
        put("autoAttach", cfg?.autoAttach ?: true)
        put("autoAttachSubprocess", cfg?.autoAttachSubprocess ?: false)
        put("injectDelaySec", cfg?.injectDelaySec ?: 0)
        put("processFilter", cfg?.processFilter ?: "")
        put("autoDexDump", cfg?.autoDexDump ?: settings.autoDexDumpDefault)
        put("injected", rt["injected"])
        put("pid", rt["pid"])
        put("scriptCount", rt["scriptCount"])
        put("lastError", rt["lastError"])
        if (missing) put("missing", true)
    }

    private fun appListMaps(
        includeSystem: Boolean,
        limit: Int,
        includeIcons: Boolean = true,
        configuredOnly: Boolean = false,
    ): List<Map<String, Any?>> {
        val configs = configStore.listAppConfigs().associateBy { it.pkg }
        val out = ArrayList<Map<String, Any?>>()
        if (configuredOnly) {
            for (cfg in configs.values.sortedWith(compareBy({ it.appName.lowercase() }, { it.pkg }))) {
                out.add(
                    appRow(
                        pkg = cfg.pkg, label = cfg.appName.ifBlank { cfg.pkg }, icon = "",
                        system = false, versionName = "", uid = 0, cfg = cfg,
                        rt = runtime.snapshotMap(cfg.pkg),
                    )
                )
                if (out.size >= limit.coerceIn(1, 2000)) break
            }
            return out
        }
        val max = limit.coerceIn(1, 2000)
        for (app in appRepo.listInstalled(includeSystem, max, includeIcons)) {
            out.add(
                appRow(
                    pkg = app.pkg, label = app.label, icon = if (includeIcons) app.icon else "",
                    system = app.system, versionName = app.versionName, uid = app.uid,
                    cfg = configs[app.pkg], rt = runtime.snapshotMap(app.pkg),
                )
            )
        }
        // configured apps that are not installed anymore (or hidden) still need to show up
        val known = out.map { it["pkg"] as String }.toSet()
        for (cfg in configs.values) {
            if (cfg.pkg in known) continue
            out.add(
                appRow(
                    pkg = cfg.pkg, label = cfg.appName.ifBlank { cfg.pkg }, icon = "",
                    system = false, versionName = "", uid = 0, cfg = cfg,
                    rt = runtime.snapshotMap(cfg.pkg), missing = true,
                )
            )
        }
        return out
    }

    /** Lazy icon batch endpoint; runs on its own single-thread lane. */
    private fun appIcons(a: JSONObject): Map<String, Any?> {
        val pkgs = a.optJSONArray("pkgs") ?: return mapOf("icons" to emptyMap<String, String>())
        val icons = LinkedHashMap<String, String>()
        val max = minOf(pkgs.length(), 80)
        for (i in 0 until max) {
            val pkg = pkgs.optString(i).trim()
            if (!ScriptNames.validPkg(pkg) || icons.containsKey(pkg)) continue
            icons[pkg] = appRepo.iconOf(pkg)
        }
        return mapOf("icons" to icons)
    }

    private fun appGet(pkg: String): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val label = appRepo.labelOf(pkg)
        val cfg = configStore.getAppConfig(pkg) ?: newAppConfig(pkg, label)
        val installed = appRepo.isInstalled(pkg)
        return mapOf(
            "pkg" to pkg,
            "label" to cfg.appName.ifBlank { label.ifBlank { pkg } },
            "icon" to appRepo.iconOf(pkg),
            "installed" to installed,
            "config" to cfg.toJson().toMap(),
            "runtime" to runtime.snapshotMap(pkg),
            "scripts" to scriptMaps(pkg),
        )
    }

    private fun appPid(pkg: String): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val procs = runtime.listProcesses()
        val pids = ProcessMatch.matchEntries(procs, pkg, includeSub = true, runtime.appUid(pkg), appRepo.labelOf(pkg))
        return mapOf(
            "pkg" to pkg,
            "pids" to pids,
            "mainPid" to (pids.firstOrNull() ?: 0),
            "subPids" to pids.drop(1),
            "attached" to runtime.sessionPidsSnapshot(pkg).toList(),
        )
    }

    // ---- hook config helpers (M6) ---------------------------------------------

    private fun requirePkg(pkg: String) {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
    }

    private fun cfgOrNew(pkg: String): AppConfig {
        requirePkg(pkg)
        val label = appRepo.labelOf(pkg)
        return configStore.getAppConfig(pkg) ?: newAppConfig(pkg, label)
    }

    private fun saveCfgAndReload(pkg: String, cfg: AppConfig): Map<String, Any?> {
        val saved = configStore.saveAppConfig(cfg.copy(updatedAt = System.currentTimeMillis()))
        val reload = scheduleFullReload(pkg)
        return mapOf("config" to saved.toJson().toMap(), "reload" to reload)
    }

    private fun hookFields(a: JSONObject): JSONObject = a.optJSONObject("hook") ?: a

    private fun hookList(pkg: String): Map<String, Any?> {
        requirePkg(pkg)
        val cfg = configStore.getAppConfig(pkg)
        val hooks = cfg?.hooks?.map { it.toJson().toMap() } ?: emptyList()
        return mapOf("pkg" to pkg, "hooks" to hooks, "count" to hooks.size)
    }

    private fun hookGet(pkg: String, id: String): com.andhook.app.core.model.HookConfig {
        requirePkg(pkg)
        if (id.isBlank()) throw CoreException("INVALID_ARGUMENT", "hook id is required")
        val cfg = configStore.getAppConfig(pkg) ?: throw CoreException("APP_NOT_CONFIGURED", "no app config for $pkg")
        return cfg.hooks.firstOrNull { it.id == id }
            ?: throw CoreException("HOOK_NOT_FOUND", "hook not found: $id")
    }

    private fun hookAdd(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        val cfg = cfgOrNew(pkg)
        val fields = hookFields(a)
        var hook = com.andhook.app.core.model.HookConfig.fromJson(fields).normalized()
        if (hook.id.isBlank() || cfg.hooks.any { it.id == hook.id }) {
            hook = hook.copy(id = com.andhook.app.core.model.HookConfig.newId())
        }
        val hooks = cfg.hooks.toMutableList()
        hooks.add(hook)
        val saved = saveCfgAndReload(pkg, cfg.copy(hooks = hooks.toMutableList()))
        return mapOf("ok" to true, "pkg" to pkg, "hook" to hook.toJson().toMap()) + saved
    }

    private fun hookUpdate(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        val id = a.str("id")
        val current = hookGet(pkg, id)
        val cfg = cfgOrNew(pkg)
        val merged = current.toJson()
        val patch = hookFields(a)
        val keys = patch.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "id" || k == "pkg" || k == "hook") continue
            merged.put(k, patch.opt(k))
        }
        val updated = com.andhook.app.core.model.HookConfig.fromJson(merged).normalized().copy(id = current.id)
        val hooks = cfg.hooks.map { if (it.id == current.id) updated else it }
        val saved = saveCfgAndReload(pkg, cfg.copy(hooks = hooks.toMutableList()))
        return mapOf("ok" to true, "pkg" to pkg, "hook" to updated.toJson().toMap()) + saved
    }

    private fun hookDelete(pkg: String, id: String): Map<String, Any?> {
        val current = hookGet(pkg, id)
        val cfg = cfgOrNew(pkg)
        val hooks = cfg.hooks.filter { it.id != current.id }
        val saved = saveCfgAndReload(pkg, cfg.copy(hooks = hooks.toMutableList()))
        return mapOf("ok" to true, "pkg" to pkg, "deleted" to id) + saved
    }

    private fun hookToggle(pkg: String, id: String, enable: Boolean): Map<String, Any?> {
        val current = hookGet(pkg, id)
        val cfg = cfgOrNew(pkg)
        val updated = current.copy(enable = enable)
        val hooks = cfg.hooks.map { if (it.id == current.id) updated else it }
        val saved = saveCfgAndReload(pkg, cfg.copy(hooks = hooks.toMutableList()))
        return mapOf("ok" to true, "pkg" to pkg, "hook" to updated.toJson().toMap()) + saved
    }

    private fun hookExportJs(pkg: String): Map<String, Any?> {
        requirePkg(pkg)
        val cfg = configStore.getAppConfig(pkg) ?: throw CoreException("APP_NOT_CONFIGURED", "no app config for $pkg")
        val code = generatedSource(cfg)
        return mapOf(
            "ok" to true, "pkg" to pkg, "code" to code, "length" to code.length,
            "hookCount" to cfg.hooks.size, "enabledHooks" to cfg.hooks.count { it.enable },
        )
    }

    // ---- extension helpers (M7) --------------------------------------------------

    private fun extensionPayload(pkg: String, cfg: AppConfig, norm: JSONObject): Map<String, Any?> = mapOf(
        "ok" to true,
        "pkg" to pkg,
        "extensions" to norm.toMap(),
        "catalog" to com.andhook.app.core.hook.ExtensionCatalog.describe(norm),
        "generated" to com.andhook.app.core.hook.ExtensionJs.generate(norm, settings).isNotBlank(),
    )

    private fun extensionGet(pkg: String): Map<String, Any?> {
        val cfg = cfgOrNew(pkg)
        val norm = com.andhook.app.core.hook.ExtensionCatalog.normalize(cfg.extensions)
        return extensionPayload(pkg, cfg, norm)
    }

    private fun extensionPatch(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        val cfg = cfgOrNew(pkg)
        val patch = a.optJSONObject("patch") ?: a.optJSONObject("extensions") ?: a.optJSONObject("values")
            ?: JSONObject(a.toString()).also { o -> o.remove("pkg"); o.remove("patch"); o.remove("extensions"); o.remove("values") }
        val norm = com.andhook.app.core.hook.ExtensionCatalog.patch(cfg.extensions, patch)
        val saved = saveCfgAndReload(pkg, cfg.copy(extensions = norm))
        return extensionPayload(pkg, cfg.copy(extensions = norm), norm) + mapOf("reload" to saved["reload"])
    }

    private fun extensionOptions(pkg: String): Map<String, Any?> {
        val cfg = if (pkg.isNotBlank() && ScriptNames.validPkg(pkg)) configStore.getAppConfig(pkg) else null
        val norm = com.andhook.app.core.hook.ExtensionCatalog.normalize(cfg?.extensions)
        val desc = com.andhook.app.core.hook.ExtensionCatalog.describe(norm)
        return mapOf(
            "groups" to desc["groups"],
            "switches" to desc["switches"],
            "supported" to desc["supported"],
            "values" to desc["values"],
        )
    }

    private fun extensionReset(pkg: String): Map<String, Any?> {
        val cfg = cfgOrNew(pkg)
        val norm = com.andhook.app.core.hook.ExtensionCatalog.normalize(JSONObject())
        saveCfgAndReload(pkg, cfg.copy(extensions = JSONObject()))
        return extensionPayload(pkg, cfg.copy(extensions = JSONObject()), norm)
    }

    // ---- script helpers -------------------------------------------------------

    private fun scriptStatusFields(st: Map<String, Any?>): Map<String, Any?> = mapOf(
        "status" to (st["status"] ?: "idle"),
        "loadedPids" to (st["loadedPids"] ?: emptyList<Int>()),
        "lastError" to (st["lastError"] ?: ""),
        "lastErrorAt" to (st["lastErrorAt"] ?: 0L),
        "lastLoadedAt" to (st["lastLoadedAt"] ?: 0L),
        "lastUnloadedAt" to (st["lastUnloadedAt"] ?: 0L),
        "lastLogAt" to (st["lastLogAt"] ?: 0L),
        "lastLogLevel" to (st["lastLogLevel"] ?: ""),
        "lastLogMessage" to (st["lastLogMessage"] ?: ""),
        "logCount" to (st["logCount"] ?: 0),
        "recordCount" to (st["recordCount"] ?: 0),
        "lastRecordAt" to (st["lastRecordAt"] ?: 0L),
    )

    private fun scriptMaps(pkg: String): List<Map<String, Any?>> {
        if (!ScriptNames.validPkg(pkg)) return emptyList()
        val loaded = runtime.loadedScriptNamesSnapshot(pkg)
        val statuses = runtime.scriptStatusesSnapshot(pkg)
        val out = ArrayList<Map<String, Any?>>()
        val cfg = configStore.getAppConfig(pkg)
        val gen = if (cfg != null) runCatching { generatedSource(cfg) }.getOrDefault("") else ""
        if (gen.isNotBlank()) {
            val fields = scriptStatusFields(statuses[ScriptNames.GENERATED] ?: emptyMap())
            out.add(
                fields + mapOf(
                    "name" to ScriptNames.GENERATED,
                    "enabled" to true,
                    "size" to gen.length,
                    "updatedAt" to (cfg?.updatedAt ?: 0L),
                    "loaded" to (ScriptNames.GENERATED in loaded),
                    "generated" to true,
                )
            )
        }
        for (s in scriptManager.list(pkg)) {
            val fields = scriptStatusFields(statuses[s.name] ?: emptyMap())
            out.add(
                fields + mapOf(
                    "name" to s.name,
                    "enabled" to s.enabled,
                    "size" to s.size,
                    "updatedAt" to s.updatedAt,
                    "loaded" to (s.name in loaded),
                    "generated" to false,
                )
            )
        }
        return out
    }

    /** All configured apps + their scripts/status in one read-lane call for the Script Workspace. */
    private fun scriptOverview(): Map<String, Any?> {
        val configs = configStore.listAppConfigs()
            .sortedWith(compareBy({ it.appName.lowercase() }, { it.pkg }))
        val apps = ArrayList<Map<String, Any?>>()
        for (cfg in configs) {
            val label = cfg.appName.ifBlank { runCatching { appRepo.labelOf(cfg.pkg) }.getOrDefault(cfg.pkg) }.ifBlank { cfg.pkg }
            val rt = runtime.snapshotMap(cfg.pkg)
            apps.add(
                mapOf(
                    "pkg" to cfg.pkg,
                    "label" to label,
                    "icon" to "",
                    "configured" to true,
                    "enabled" to cfg.enabled,
                    "injected" to (rt["injected"] == true),
                    "pid" to ((rt["pid"] as? Number)?.toInt() ?: 0),
                    "updatedAt" to cfg.updatedAt,
                    "scripts" to scriptMaps(cfg.pkg),
                )
            )
        }
        return mapOf("apps" to apps)
    }

    private fun scriptGet(pkg: String, name: String): Map<String, Any?> {
        val status = runtime.scriptStatusSnapshot(pkg, name)
        val fields = scriptStatusFields(status)
        if (name == ScriptNames.GENERATED) {
            val cfg = configStore.getAppConfig(pkg) ?: throw CoreException("APP_NOT_CONFIGURED", "no app config for $pkg")
            val gen = generatedSource(cfg)
            return fields + mapOf(
                "name" to name, "code" to gen, "enabled" to true, "generated" to true,
                "loaded" to (name in runtime.loadedScriptNamesSnapshot(pkg)),
                "runtime" to status,
            )
        }
        val code = scriptManager.read(pkg, name) ?: throw CoreException("SCRIPT_NOT_FOUND", "script not found: $name")
        val enabled = scriptManager.list(pkg).firstOrNull { it.name == name }?.enabled ?: false
        return fields + mapOf(
            "name" to name, "code" to code, "enabled" to enabled, "generated" to false,
            "loaded" to (name in runtime.loadedScriptNamesSnapshot(pkg)),
            "runtime" to status,
        )
    }

    private fun scriptCheck(code: String): Map<String, Any?> {
        val r = JsSyntaxCheck.check(code)
        return mapOf(
            "ok" to r.ok, "error" to r.error, "line" to r.line, "column" to r.column,
        )
    }

    private fun scriptTestRun(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        if (!ScriptNames.validPkg(pkg)) {
            return mapOf("ok" to false, "stage" to "invalid", "error" to "invalid package name: $pkg")
        }
        return try {
            runtime.testRunScript(pkg, a.str("name"), a.str("code"), a.long("holdMs", 700L))
        } catch (e: CoreException) {
            mapOf("ok" to false, "stage" to "error", "error" to (e.message ?: "试跑失败"), "hint" to e.hint)
        } catch (t: Throwable) {
            mapOf("ok" to false, "stage" to "error", "error" to (t.message ?: "试跑失败"))
        }
    }

    private fun saveScript(pkg: String, rawName: String, code: String, enabled: Boolean?): Map<String, Any?> {
        if (!ScriptNames.validPkg(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        val saved = scriptManager.save(pkg, rawName, code, enabled)
        val reload = scheduleFullReload(pkg)
        eventBus.emit("scripts_changed", mapOf("pkg" to pkg, "name" to saved.name))
        appRepo.labelOf(pkg).takeIf { it.isNotBlank() }?.let { label ->
            val cfg = configStore.getAppConfig(pkg)
            if (cfg == null || cfg.appName.isBlank()) {
                configStore.saveAppConfig((cfg ?: newAppConfig(pkg, label)).copy(appName = label))
            }
        }
        val status = runtime.scriptStatusSnapshot(pkg, saved.name)
        return mapOf(
            "ok" to true,
            "script" to (scriptStatusFields(status) + mapOf(
                "name" to saved.name, "enabled" to saved.enabled, "size" to saved.size,
                "updatedAt" to saved.updatedAt, "generated" to false,
                "loaded" to (saved.name in runtime.loadedScriptNamesSnapshot(pkg)),
            )),
            "reload" to reload,
        )
    }

    private fun scriptImport(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        val code = a.str("code")
        if (code.isBlank()) throw CoreException("EMPTY_CODE", "script code is empty")
        var name = a.str("name")
        if (name.isBlank()) name = a.str("fileName")
        if (name.isBlank()) {
            name = "imported_" + java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        }
        return saveScript(pkg, name, code, if (a.has("enabled")) a.bool("enabled") else null)
    }

    private fun deleteScript(pkg: String, name: String): Map<String, Any?> {
        if (name == ScriptNames.GENERATED) throw CoreException("READONLY", "generated script cannot be deleted")
        val removed = scriptManager.delete(pkg, name)
        if (!removed) throw CoreException("SCRIPT_NOT_FOUND", "script not found: $name")
        val reload = scheduleFullReload(pkg)
        runtime.forgetScriptStatus(pkg, name)
        eventBus.emit("scripts_changed", mapOf("pkg" to pkg, "name" to name))
        return mapOf("ok" to true, "name" to name, "reload" to reload)
    }

    private fun setScriptEnabled(pkg: String, name: String, enabled: Boolean): Map<String, Any?> {
        if (name == ScriptNames.GENERATED) throw CoreException("READONLY", "generated script is controlled by hook configs")
        if (!scriptManager.setEnabled(pkg, name, enabled)) throw CoreException("SCRIPT_NOT_FOUND", "script not found: $name")
        val reload = scheduleFullReload(pkg)
        eventBus.emit("scripts_changed", mapOf("pkg" to pkg, "name" to name, "enabled" to enabled))
        return mapOf(
            "ok" to true, "name" to name, "enabled" to enabled, "reload" to reload,
            "status" to runtime.scriptStatusSnapshot(pkg, name),
        )
    }

    private fun renameScript(pkg: String, oldName: String, newName: String): Map<String, Any?> {
        if (oldName == ScriptNames.GENERATED || newName == ScriptNames.GENERATED) {
            throw CoreException("READONLY", "generated script cannot be renamed")
        }
        val renamed = scriptManager.rename(pkg, oldName, newName)
        val reload = scheduleFullReload(pkg)
        runtime.forgetScriptStatus(pkg, oldName)
        return mapOf("ok" to true, "script" to mapOf("name" to renamed.name, "enabled" to renamed.enabled), "reload" to reload)
    }

    // ---- record helpers ---------------------------------------------------------

    private fun recordList(a: JSONObject): Map<String, Any?> {
        val q = RecordQuery.fromJson(a)
        val items = recordSink.list(q).map { it.toMap() }
        val total = recordSink.count(RecordQuery(
            pkg = q.pkg, type = q.type, keyword = q.keyword, since = q.since, until = q.until,
            marked = q.marked, read = q.read, script = q.script,
        ))
        val nextAfterId = if (items.size >= q.limit && items.isNotEmpty()) {
            (items.last()["id"] as? Long) ?: 0L
        } else null
        return mapOf(
            "items" to items,
            "total" to total,
            "limit" to q.limit,
            "offset" to q.offset,
            "nextAfterId" to nextAfterId,
            "hasMore" to (items.size >= q.limit),
        )
    }

    private fun recordSetState(a: JSONObject): Map<String, Any?> {
        val ids = ArrayList<Long>()
        a.optJSONArray("ids")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optLong(i, -1L)
                if (v > 0) ids.add(v)
            }
        }
        if (ids.isEmpty() && a.has("id")) {
            val id = a.long("id", 0L)
            if (id > 0) ids.add(id)
        }
        val marked = if (a.has("marked") && !a.isNull("marked")) a.bool("marked") else null
        val read = if (a.has("read") && !a.isNull("read")) a.bool("read") else null
        val updated = recordSink.setState(ids, marked, read)
        return mapOf("ok" to true, "updated" to updated)
    }

    private fun recordDelete(a: JSONObject): Map<String, Any?> {
        val ids = ArrayList<Long>()
        a.optJSONArray("ids")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optLong(i, -1L)
                if (v > 0) ids.add(v)
            }
        }
        if (ids.isEmpty() && a.has("id")) {
            val id = a.long("id", 0L)
            if (id > 0) ids.add(id)
        }
        if (ids.isNotEmpty()) return mapOf("ok" to true, "deleted" to recordSink.delete(ids))
        // Legacy MCP/caller shape: before + pkg/type. Keep its exact semantics.
        if (a.has("before") && !a.has("script") && !a.has("keyword") && !a.has("since") && !a.has("read") && !a.has("marked")) {
            val deleted = recordSink.deleteWhere(
                pkg = a.str("pkg").takeIf { it.isNotBlank() },
                type = a.str("type").takeIf { it.isNotBlank() },
                before = if (a.has("before")) a.long("before", 0L) else null,
            )
            return mapOf("ok" to true, "deleted" to deleted)
        }
        val q = RecordQuery.fromJson(a).copy(afterId = null, minId = null, offset = 0)
        return mapOf("ok" to true, "deleted" to recordSink.deleteMatching(q))
    }

    private fun recordExport(a: JSONObject): Map<String, Any?> {
        val q = RecordQuery.fromJson(a).copy(limit = a.int("limit", 500).coerceIn(1, 5000), offset = 0)
        val format = if (a.str("format", "json").lowercase() == "jsonl") "jsonl" else "json"
        val content = if (format == "jsonl") recordSink.exportJsonl(q) else recordSink.exportJson(q)
        val count = if (format == "jsonl") {
            content.lines().count { it.isNotBlank() }
        } else {
            try { org.json.JSONArray(content).length() } catch (t: Throwable) { 0 }
        }
        val res = mutableMapOf<String, Any?>(
            "ok" to true, "format" to format, "content" to content, "count" to count,
            "shared" to false, "shareError" to "", "name" to "",
        )
        if (a.bool("share", false)) {
            val dir = File(appContext.cacheDir, "record_exports").apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val name = "andhook-records-$stamp.$format"
            val file = File(dir, name)
            file.writeText(content)
            val shareError = StringBuilder()
            val shared = runCatching { shareRecordExportFile(file, format) }.getOrElse {
                shareError.append(it.message ?: it.toString())
                false
            }
            pruneLogExportFiles(dir)
            res["name"] = name
            res["file"] = file.absolutePath
            res["bytes"] = content.toByteArray().size
            res["shared"] = shared
            res["shareError"] = shareError.toString()
        }
        return res
    }

    // ---- DEX browser & smali (M9) ------------------------------------------------

    private fun apkPaths(pkg: String): List<String> {
        requirePkg(pkg)
        val info = try {
            appContext.packageManager.getPackageInfo(pkg, 0)
        } catch (t: Throwable) {
            throw CoreException("APP_NOT_FOUND", "package not installed: $pkg")
        }
        val ai = info.applicationInfo ?: throw CoreException("APP_NOT_FOUND", "no applicationInfo for $pkg")
        val out = ArrayList<String>()
        ai.sourceDir?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        ai.splitSourceDirs?.filter { it.isNotBlank() && it !in out }?.let { out.addAll(it) }
        return out
    }

    private fun dexFiles(pkg: String): Map<String, Any?> {
        val apks = ArrayList<Map<String, Any?>>()
        for (path in apkPaths(pkg)) {
            val dexes = ArrayList<Map<String, Any?>>()
            runCatching {
                java.util.zip.ZipFile(path).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory && e.name.matches(Regex("classes\\d*\\.dex"))) {
                            dexes.add(mapOf("name" to e.name, "size" to e.size))
                        }
                    }
                }
            }
            dexes.sortBy { it["name"] as String }
            apks.add(mapOf("path" to path, "name" to File(path).name, "dexes" to dexes))
        }
        return mapOf("pkg" to pkg, "apks" to apks)
    }

    private fun dexParse(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg")
        val apks = apkPaths(pkg)
        val apk = a.str("apk").takeIf { it.isNotBlank() } ?: apks.firstOrNull()
            ?: throw CoreException("APP_NOT_FOUND", "no apk for $pkg")
        if (apk !in apks) throw CoreException("INVALID_ARGUMENT", "apk is not part of $pkg")
        val file = a.str("file").takeIf { it.isNotBlank() } ?: "classes.dex"
        if (!file.matches(Regex("classes\\d*\\.dex"))) throw CoreException("INVALID_ARGUMENT", "invalid dex name: $file")
        val bytes = try {
            java.util.zip.ZipFile(apk).use { zip ->
                val e = zip.getEntry(file) ?: throw CoreException("DEX_NOT_FOUND", "$file not found in ${File(apk).name}")
                zip.getInputStream(e).use { it.readBytes() }
            }
        } catch (e: CoreException) {
            throw e
        } catch (t: Throwable) {
            throw CoreException("DEX_READ_FAILED", t.message ?: "failed to read $file")
        }
        val dex = try {
            DexParser.parse(bytes)
        } catch (t: Throwable) {
            throw CoreException("DEX_PARSE_FAILED", t.message ?: "invalid dex file")
        }
        return mapOf("ok" to true, "pkg" to pkg, "apk" to apk, "file" to file) +
            com.andhook.app.core.hook.DexView.classesPayload(dex, a.str("query"), a.int("limit", 100))
    }

    private fun dexDumpProfiles(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").trim()
        requirePkg(pkg)
        val apks = com.andhook.app.core.frida.PackerProfiles.installedApks(appContext, pkg)
        val detected = com.andhook.app.core.frida.PackerProfiles.detect(apks)
        return mapOf(
            "profiles" to com.andhook.app.core.frida.PackerProfiles.ALL.map { it.toMap() },
            "detected" to detected?.toMap(),
            "apkCount" to apks.size,
        )
    }

    private fun dexDumpRun(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").trim()
        requirePkg(pkg)
        val requested = a.str("packer").trim().ifBlank { com.andhook.app.core.frida.PackerProfiles.AUTO }
        val timeoutMs = if (a.has("timeoutMs")) a.optLong("timeoutMs", -1L) else -1L
        if (!dexDumpRunning.compareAndSet(false, true)) {
            throw CoreException("DEX_DUMP_BUSY", "已有脱壳任务正在进行", "等待当前脱壳完成后重试")
        }
        try {
            return runDexDumpForPkg(pkg, requested, timeoutMs, "manual")
        } finally {
            dexDumpRunning.set(false)
        }
    }

    /**
     * Auto dex dump after a successful injection. Runs at most once per pkg+pid,
     * never retries on failure in a loop (next process start gets a new pid), and
     * executes off the serial UI executor so the rest of the app stays responsive.
     */
    private fun scheduleAutoDexDump(pkg: String, pid: Int) {
        val cfg = configStore.getAppConfig(pkg)
        val enabled = cfg?.autoDexDump ?: settings.autoDexDumpDefault
        if (!enabled) return
        if (pid <= 0) return
        val key = "$pkg:$pid"
        if (!autoDexDumped.add(key)) {
            engineLog.info("auto dex dump skipped: $key already handled")
            return
        }
        if (!dexDumpRunning.compareAndSet(false, true)) {
            engineLog.info("auto dex dump skipped: another dump is running ($key)")
            return
        }
        engineLog.info("auto dex dump scheduled: $key (injected, source=auto, packer=auto)")
        autoDexExecutor.execute {
            try {
                val saved = runDexDumpForPkg(pkg, com.andhook.app.core.frida.PackerProfiles.AUTO, -1L, "auto")
                val count = saved["saved"] as? Int ?: 0
                engineLog.info("auto dex dump finished: $key saved=$count")
                eventBus.emit(
                    "dexDump",
                    mapOf(
                        "pkg" to pkg, "pid" to pid, "source" to "auto",
                        "ok" to (saved["ok"] == true), "saved" to count,
                    ),
                )
            } catch (t: Throwable) {
                val msg = (t.message ?: t.javaClass.simpleName).take(300)
                engineLog.warn("auto dex dump failed: $key error=$msg", pkg)
                eventBus.emit(
                    "dexDump",
                    mapOf(
                        "pkg" to pkg, "pid" to pid, "source" to "auto",
                        "ok" to false, "error" to msg,
                    ),
                )
            } finally {
                dexDumpRunning.set(false)
                emitStatus()
            }
        }
    }

    private fun runDexDumpForPkg(
        pkg: String,
        requested: String,
        timeoutMs: Long,
        source: String,
    ): Map<String, Any?> {
        val PP = com.andhook.app.core.frida.PackerProfiles
        val apks = PP.installedApks(appContext, pkg)
        val detected = PP.detect(apks)
        val resolved = PP.resolveId(requested, detected)
        val defaultTimeout = if (resolved == PP.BANGCLE) 65_000L else 50_000L
        val timeout = if (timeoutMs > 0) timeoutMs else defaultTimeout
        engineLog.info(
            "dex dump requested: $pkg packer=$requested resolved=$resolved source=$source" +
                (detected?.let { " detected=${it.label}" } ?: ""),
            pkg,
        )
        val res = try {
            runtime.dumpDexMemory(pkg, timeout, resolved)
        } catch (t: Throwable) {
            engineLog.error("dex dump failed before scan: $pkg source=$source error=${(t.message ?: t.javaClass.simpleName).take(300)}", pkg)
            throw t
        }
        val statsLine = com.andhook.app.core.frida.DexDumpStore.statsLine(res.stats)
        engineLog.info(
            "dex dump scan: $pkg source=$source packer=$resolved ok=${res.ok} durationMs=${res.durationMs} files=${res.files.size} stats={$statsLine}" +
                (if (res.error.isNotBlank()) " error=${res.error.take(300)}" else ""),
            pkg,
        )
        val saved = try {
            dexDumpStore.saveDump(pkg, res, source)
        } catch (t: Throwable) {
            val hint = (t as? CoreException)?.hint ?: ""
            engineLog.warn("dex dump failed: $pkg source=$source error=${(t.message ?: t.javaClass.simpleName).take(300)} hint=${hint.take(400)}", pkg)
            throw t
        }
        val count = saved["saved"] as? Int ?: 0
        engineLog.info("dex dump finished: $pkg source=$source packer=$resolved saved=$count stats={${com.andhook.app.core.frida.DexDumpStore.statsLine(res.stats)}}", pkg)
        return saved.toMutableMap().apply {
            put("packer", resolved)
            put("packerLabel", PP.labelFor(resolved, detected))
            put("detected", detected?.toMap())
            put("source", source)
        }
    }

    private fun dexDumpExport(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").trim()
        requirePkg(pkg)
        val zip = dexDumpStore.zipBatch(pkg, a.str("batch").trim())
        val uri = Uri.parse("content://${appContext.packageName}.logs/dex/${Uri.encode(zip.name)}")
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "AndHook 脱壳 DEX")
            clipData = ClipData.newUri(appContext.contentResolver, "AndHook dex dump", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(share, "导出脱壳 DEX").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val shared = runCatching {
            appContext.startActivity(chooser)
            true
        }.getOrElse {
            engineLog.warn("dex dump export share failed: ${it.message}")
            false
        }
        return mapOf(
            "ok" to true,
            "name" to zip.name,
            "size" to zip.length(),
            "shared" to shared,
            "file" to zip.absolutePath,
        )
    }

    private fun smaliParse(text: String): Map<String, Any?> {
        val hook = SmaliParser.parse(text)
            ?: throw CoreException("SMALI_INVALID", "无法从文本中解析出类/方法/字段引用", "示例：Lcom/demo/A;->check(Ljava/lang/String;)Z 或 Lcom/demo/A;->count:I")
        return mapOf("ok" to true, "hook" to hook.toJson().toMap())
    }

    // ---- network capture helpers (M9) ----------------------------------------------

    private fun onNetEvent(pkg: String, pid: Int, script: String, payload: JSONObject) {
        val id = netSeq.incrementAndGet()
        val body = payload.optString("body", "").take(MAX_NET_BODY)
        val ev = JSONObject().apply {
            put("id", id)
            put("pkg", pkg)
            put("pid", pid)
            put("script", script)
            put("subType", payload.optString("subType", ""))
            put("source", payload.optString("source", ""))
            put("method", payload.optString("method", ""))
            put("url", payload.optString("url", "").take(4000))
            put("headers", payload.optString("headers", "").take(4000))
            put("status", payload.optString("status", ""))
            put("time", System.currentTimeMillis())
            put("bodySize", body.length)
            put("hasBody", body.isNotEmpty())
            put("sessionId", pkg)
        }
        synchronized(netEvents) {
            netEvents.add(ev)
            while (netEvents.size > MAX_NET_EVENTS) {
                val old = netEvents.removeAt(0)
                netBodies.remove(old.optLong("id"))
            }
        }
        if (body.isNotEmpty()) netBodies[id] = body
        eventBus.emit("net", ev.toMap())
    }

    private fun netCaptureSet(pkg: String, on: Boolean): Map<String, Any?> {
        requirePkg(pkg)
        if (on) netCapture.add(pkg) else netCapture.remove(pkg)
        val reload = scheduleFullReload(pkg)
        engineLog.info("net capture ${if (on) "started" else "stopped"} for $pkg", pkg)
        return mapOf("ok" to true, "pkg" to pkg, "capturing" to on, "reload" to reload)
    }

    private fun netList(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").ifBlank { a.str("sessionId") }.takeIf { it.isNotBlank() }
        val afterId = a.long("afterId", 0L)
        val limit = a.int("limit", 100).coerceIn(1, 500)
        val all = synchronized(netEvents) { netEvents.map { JSONObject(it.toString()) } }
            .filter { pkg == null || it.optString("pkg") == pkg }
            .sortedBy { it.optLong("id") }
            .filter { it.optLong("id") > afterId }
        val page = all.take(limit)
        val nextAfterId = if (all.size > limit && page.isNotEmpty()) page.last().optLong("id") else null
        return mapOf(
            "items" to page.map { it.toMap() },
            "total" to all.size,
            "returned" to page.size,
            "hasMore" to (all.size > limit),
            "nextAfterId" to nextAfterId,
        )
    }

    private fun netBody(a: JSONObject): Map<String, Any?> {
        val id = a.long("id", 0L)
        val body = netBodies[id] ?: throw CoreException("NOT_FOUND", "net body not found for id=$id")
        val offset = a.int("offset", 0).coerceAtLeast(0)
        val length = a.int("length", 0)
        val total = body.length
        if (offset >= total) {
            return mapOf("ok" to true, "id" to id, "offset" to offset, "length" to 0, "total" to total, "part" to "", "content" to "", "hasMore" to false)
        }
        val end = if (length > 0) minOf(total, offset + length) else total
        val part = body.substring(offset, end)
        return mapOf(
            "ok" to true, "id" to id, "offset" to offset, "length" to part.length, "total" to total,
            "part" to part, "content" to part, "hasMore" to (end < total),
        )
    }

    // ---- export / import / diagnostics (M9) -----------------------------------------

    private fun configExport(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").takeIf { it.isNotBlank() }
        val apps = if (pkg != null) {
            requirePkg(pkg)
            configStore.getAppConfig(pkg)?.let { listOf(it.toJson().toMap()) } ?: emptyList()
        } else {
            configStore.listAppConfigs().map { it.toJson().toMap() }
        }
        val out = mapOf(
            "ok" to true,
            "schema" to "andhook-config/0.2",
            "exportedAt" to System.currentTimeMillis(),
            "settings" to settings.toJson().toMap(),
            "apps" to apps,
        )
        return out
    }

    private fun configImport(a: JSONObject): Map<String, Any?> {
        val raw: JSONObject = when {
            a.has("data") && a.opt("data") is JSONObject -> a.optJSONObject("data")!!
            a.has("json") -> JSONObject(a.str("json"))
            a.has("data") && a.opt("data") is String -> JSONObject(a.str("data"))
            else -> throw CoreException("INVALID_ARGUMENT", "configImport requires data (object/string) or json")
        }
        val mode = if (a.str("mode", "merge").lowercase() == "replace") "replace" else "merge"
        val importedApps = ArrayList<AppConfig>()
        raw.optJSONArray("apps")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cfg = AppConfig.fromJson(o)
                if (ScriptNames.validPkg(cfg.pkg)) importedApps.add(cfg)
            }
        }
        if (mode == "replace") {
            for (existing in configStore.listAppConfigs()) {
                if (importedApps.none { it.pkg == existing.pkg }) {
                    configStore.deleteAppConfig(existing.pkg)
                    runtime.unloadAllFromSessions(existing.pkg)
                }
            }
        }
        for (cfg in importedApps) {
            configStore.saveAppConfig(cfg.copy(updatedAt = System.currentTimeMillis()))
            runtime.reloadScripts(cfg.pkg, null)
        }
        raw.optJSONObject("settings")?.let { st ->
            val patch = JSONObject(st.toString())
            applySettings(patch)
        }
        emitStatus()
        return mapOf("ok" to true, "mode" to mode, "appsImported" to importedApps.size, "packages" to importedApps.map { it.pkg })
    }

    private fun diagRun(check: String): Map<String, Any?> {
        val items = ArrayList<Map<String, Any?>>()
        when (check) {
            "server" -> {
                val info = serverManager.serverInfo
                val emb = serverManager.embedded
                items.add(mapOf("name" to "injectMode", "ok" to true, "detail" to info.mode))
                items.add(mapOf("name" to "connected", "ok" to info.connected, "detail" to "${info.activeAddress.ifBlank { serverManager.currentAddress() }} ${info.lastError}".trim()))
                if (info.mode == "embedded") {
                    items.add(mapOf("name" to "embedded", "ok" to emb.running, "detail" to if (emb.running) "pid=${emb.pid} port=${emb.port}" else emb.lastError.ifBlank { "未运行" }))
                } else {
                    items.add(mapOf("name" to "embedded", "ok" to true, "detail" to if (emb.running) "running (unused in external mode)" else "not used in external mode"))
                }
                items.add(mapOf("name" to "clientVersion", "ok" to info.clientVersion.isNotBlank(), "detail" to info.clientVersion))
            }
            "su" -> {
                val st = su.rootStatus(force = true)
                val root = st.active
                val id = if (root) runCatching { su.run(RootCommands.id(), timeoutSec = 5) }.getOrNull() else null
                val detail = if (root) listOf("su available", st.manager).filter { it.isNotBlank() }.joinToString(" · ")
                    else listOf("su not available", st.reason).filter { it.isNotBlank() }.joinToString(" · ")
                items.add(mapOf("name" to "root", "ok" to root, "detail" to detail))
                items.add(mapOf("name" to "uid", "ok" to (id?.ok == true), "detail" to (id?.output?.trim()?.take(80) ?: "")))
            }
            "frida_version" -> {
                val client = runCatching { engine.clientVersion() }.getOrDefault("")
                val server = serverManager.serverInfo.version
                val connected = serverManager.serverInfo.connected
                items.add(mapOf("name" to "client", "ok" to client.isNotBlank(), "detail" to client))
                if (server.isNotBlank()) {
                    items.add(mapOf("name" to "server", "ok" to true, "detail" to server))
                    items.add(mapOf("name" to "compatible", "ok" to (client.isNotBlank() && FridaCompat.isCompatible(client, server)), "detail" to "major versions must match"))
                } else {
                    items.add(mapOf("name" to "server", "ok" to connected, "detail" to if (connected) "version not reported by server" else "not connected"))
                    items.add(mapOf("name" to "compatible", "ok" to (connected && client.isNotBlank()), "detail" to "server version unavailable; compatibility check skipped"))
                }
                val nativeAvailable = com.andhook.app.core.frida.FridaNative.isAvailable()
                items.add(mapOf("name" to "native", "ok" to nativeAvailable, "detail" to if (nativeAvailable) "available" else (com.andhook.app.core.frida.FridaNative.loadError() ?: "unavailable")))
            }
            "conflicts" -> {
                val procs = runCatching { runtime.listProcesses() }.getOrDefault(emptyList())
                val names = procs.map { it.name }
                val known = listOf("frida-server", "frida-helper", "re.frida.server")
                for (k in known) {
                    val hits = names.filter { it.contains(k) }
                    items.add(mapOf("name" to "process:$k", "ok" to hits.isEmpty(), "detail" to if (hits.isEmpty()) "not running" else hits.take(3).joinToString(",")))
                }
                val magisk = File("/sbin/.magisk").exists() || File("/data/adb/magisk").exists()
                items.add(mapOf("name" to "magisk", "ok" to true, "detail" to if (magisk) "detected" else "not detected"))
                val fridaTmp = File(RootCommands.DIR).exists()
                items.add(mapOf("name" to "fridaDir", "ok" to true, "detail" to if (fridaTmp) RootCommands.DIR else "absent"))
                val xposed = listOf("/system/framework/XposedBridge.jar", "/system/lib/libxposed_art.so", "/system/lib64/libxposed_art.so").filter { File(it).exists() }
                items.add(mapOf("name" to "xposed", "ok" to xposed.isEmpty(), "detail" to if (xposed.isEmpty()) "not detected" else xposed.joinToString(",")))
                val otherPorts = listOf(27042, 27043, 8888).filter { p -> runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", p), 120); true } }.getOrDefault(false) }
                items.add(mapOf("name" to "ports", "ok" to true, "detail" to if (otherPorts.isEmpty()) "none" else otherPorts.joinToString(",")))
            }
            else -> throw CoreException("INVALID_ARGUMENT", "unknown check: $check", "支持 server | su | frida_version | conflicts")
        }
        val ok = items.all { it["ok"] == true }
        return mapOf("ok" to ok, "check" to check, "items" to items, "time" to System.currentTimeMillis())
    }

    private fun optionalLong(a: JSONObject, key: String): Long? =
        if (a.has(key) && !a.isNull(key)) a.long(key, 0L) else null

    /** Exports session / filtered app logs as TXT or JSONL; optionally writes + shares a file. */
    private fun logExport(a: JSONObject): Map<String, Any?> {
        val pkg = a.str("pkg").trim()
        requirePkg(pkg)
        val format = if (a.str("format", "txt").trim().lowercase() == "jsonl") "jsonl" else "txt"
        val appName = configStore.getAppConfig(pkg)?.appName?.takeIf { it.isNotBlank() }
            ?: runCatching { appRepo.labelOf(pkg) }.getOrDefault(pkg).ifBlank { pkg }
        val res = recordSink.exportLogs(
            pkg = pkg,
            appName = appName,
            sessionId = optionalLong(a, "sessionId"),
            script = a.str("script").takeIf { it.isNotBlank() },
            source = a.str("source").takeIf { it.isNotBlank() },
            level = a.str("level").takeIf { it.isNotBlank() },
            keyword = a.str("keyword").takeIf { it.isNotBlank() },
            format = format,
        ).toMutableMap()
        val content = res["content"] as? String ?: ""
        val filename = res["filename"] as? String ?: LogExport.fileName(pkg, optionalLong(a, "sessionId"), format, System.currentTimeMillis())
        res["name"] = filename
        res["bytes"] = content.toByteArray().size
        res["shared"] = false
        res["shareError"] = ""
        if (a.bool("share", true)) {
            val dir = File(appContext.cacheDir, "log_exports").apply { mkdirs() }
            val file = File(dir, filename)
            file.writeText(content)
            val shareError = StringBuilder()
            val shared = runCatching { shareLogExportFile(file, format) }.getOrElse {
                shareError.append(it.message ?: it.toString())
                false
            }
            pruneLogExportFiles(dir)
            res["file"] = file.absolutePath
            res["shared"] = shared
            res["shareError"] = shareError.toString()
        }
        return res
    }

    private fun pruneLogExportFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("andhook-") } ?: return
        files.sortedByDescending { it.lastModified() }.drop(12).forEach { runCatching { it.delete() } }
    }

    private fun shareLogExportFile(file: File, format: String): Boolean {
        val uri = Uri.parse(
            "content://${appContext.packageName}.logs/${Uri.encode("logs")}/${Uri.encode(file.name)}"
        )
        val mime = if (format == "jsonl") "application/x-ndjson" else "text/plain"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_SUBJECT, "AndHook 会话日志")
            putExtra(Intent.EXTRA_TEXT, "AndHook 会话日志 ${file.name}")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(appContext.contentResolver, "AndHook session logs", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享 AndHook 日志").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        appContext.startActivity(chooser)
        return true
    }

    private fun shareRecordExportFile(file: File, format: String): Boolean {
        val uri = Uri.parse(
            "content://${appContext.packageName}.logs/${Uri.encode("records")}/${Uri.encode(file.name)}"
        )
        val mime = if (format == "jsonl") "application/x-ndjson" else "application/json"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_SUBJECT, "AndHook 记录导出")
            putExtra(Intent.EXTRA_TEXT, "AndHook 记录导出 ${file.name}")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(appContext.contentResolver, "AndHook records", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享 AndHook 记录").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        appContext.startActivity(chooser)
        return true
    }

    /** Builds a redacted diagnostics bundle, writes it to cache and opens the Android share sheet. */
    private fun diagnosticsExport(): Map<String, Any?> {
        val now = System.currentTimeMillis()
        val procs = runCatching { runtime.listProcesses() }.getOrElse { emptyList() }
        val configs = configStore.listAppConfigs()
        val apps = configs.map { cfg ->
            val includeSub = settings.autoAttachSubprocess && cfg.autoAttachSubprocess
            val appUid = runtime.appUid(cfg.pkg)
            val label = cfg.appName.ifBlank { appRepo.labelOf(cfg.pkg) }
            val pids = ProcessMatch.matchEntries(procs, cfg.pkg, includeSub, appUid, label)
            mapOf(
                "pkg" to cfg.pkg,
                "appName" to cfg.appName,
                "appUid" to appUid,
                "enabled" to cfg.enabled,
                "autoAttach" to cfg.autoAttach,
                "autoAttachSubprocess" to cfg.autoAttachSubprocess,
                "processMatchIncludeSub" to includeSub,
                "hooks" to cfg.hooks.map { it.toJson().toMap() },
                "extensionKeys" to cfg.extensions.keys().asSequence().toList(),
                "extensionValues" to cfg.extensions.toMap(),
                "matchedPids" to pids,
                "matchedProcesses" to procs.filter { it.pid in pids }.map {
                    mapOf("pid" to it.pid, "name" to it.name, "uid" to it.uid)
                },
                "runtime" to runtime.snapshotMap(cfg.pkg),
            )
        }
        val processMatch = apps.map { app ->
            mapOf(
                "pkg" to app["pkg"],
                "enabled" to app["enabled"],
                "autoAttach" to app["autoAttach"],
                "matchedPids" to app["matchedPids"],
                "matchedProcesses" to app["matchedProcesses"],
            )
        }
        val processList = procs.takeLast(400).map { mapOf("pid" to it.pid, "name" to it.name, "uid" to it.uid) }
        val diagnostics = linkedMapOf<String, Any?>(
            "server" to runCatching { diagRun("server") }.getOrElse { mapOf("error" to (it.message ?: it.toString())) },
            "frida_version" to runCatching { diagRun("frida_version") }.getOrElse { mapOf("error" to (it.message ?: it.toString())) },
            "conflicts" to runCatching { diagRun("conflicts") }.getOrElse { mapOf("error" to (it.message ?: it.toString())) },
        )
        val device = runCatching { deviceInfo() }.getOrElse { mapOf("error" to (it.message ?: it.toString())) }
        val status = runCatching { statusMap() }.getOrElse { mapOf("error" to (it.message ?: it.toString())) }
        val appVersion = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: ""
        }.getOrDefault("")
        val scriptLogs = runCatching { recordSink.queryLogs(limit = 200) }.getOrDefault(emptyList())
        val errorRecords = runCatching {
            recordSink.list(RecordQuery(type = "ERROR", limit = 100)).map { it.toMap() }
        }.getOrDefault(emptyList())
        val report = DiagnosticsExporter.buildReport(
            generatedAt = now,
            appVersion = appVersion,
            device = device,
            status = status,
            settings = DiagnosticsExporter.sanitizedSettings(settings),
            diagnostics = diagnostics,
            apps = apps,
            processMatch = processMatch,
            processes = processList,
            engineLog = runCatching { engineLog.exportText(1500) }.getOrDefault(""),
            scriptLogs = scriptLogs,
            errors = errorRecords,
        )
        val dir = File(appContext.cacheDir, "diagnostics").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        val file = File(dir, "andhook-diagnostics-$stamp.txt")
        file.writeText(report)
        pruneDiagnosticFiles(dir)
        val shareError = StringBuilder()
        val shared = runCatching { shareLogFile(file) }.getOrElse {
            shareError.append(it.message ?: it.toString())
            false
        }
        engineLog.info("diagnostics exported: ${file.name} (${file.length()} bytes, shared=$shared)")
        return mapOf(
            "ok" to true,
            "file" to file.absolutePath,
            "name" to file.name,
            "bytes" to file.length(),
            "lines" to report.count { it == '\n' } + 1,
            "shared" to shared,
            "shareError" to shareError.toString(),
            "content" to report,
        )
    }

    private fun pruneDiagnosticFiles(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("andhook-diagnostics-") } ?: return
        files.sortedByDescending { it.lastModified() }.drop(8).forEach { runCatching { it.delete() } }
    }

    private fun shareLogFile(file: File): Boolean {
        val uri = Uri.parse("content://${appContext.packageName}.logs/${Uri.encode(file.name)}")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "AndHook 诊断日志")
            putExtra(Intent.EXTRA_TEXT, "AndHook 诊断日志 ${file.name}")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(appContext.contentResolver, "AndHook diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享 AndHook 日志").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        appContext.startActivity(chooser)
        return true
    }

    private fun deviceInfo(): Map<String, Any?> {
        val pkgInfo = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }.getOrNull()
        val rootStatus = runCatching { su.rootStatus() }.getOrNull()
        return mapOf(
            "ok" to true,
            "manufacturer" to android.os.Build.MANUFACTURER,
            "brand" to android.os.Build.BRAND,
            "model" to android.os.Build.MODEL,
            "device" to android.os.Build.DEVICE,
            "androidVersion" to android.os.Build.VERSION.RELEASE,
            "sdkInt" to android.os.Build.VERSION.SDK_INT,
            "abis" to android.os.Build.SUPPORTED_ABIS.toList(),
            "primaryAbi" to (android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: ""),
            "supported" to (android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a")),
            "root" to (rootStatus?.active == true),
            "rootManager" to (rootStatus?.manager ?: ""),
            "rootReason" to (rootStatus?.reason ?: ""),
            "fridaVersion" to runCatching { engine.clientVersion() }.getOrDefault(""),
            "appVersionName" to (pkgInfo?.versionName ?: ""),
            "appVersionCode" to (if (android.os.Build.VERSION.SDK_INT >= 28) pkgInfo?.longVersionCode ?: 0L else (pkgInfo?.versionCode ?: 0).toLong()),
        )
    }

    // ---- status ------------------------------------------------------------------

    internal fun mcpStatusMap(): Map<String, Any?> = mapOf(
        "running" to mcpServer.isRunning,
        "port" to if (mcpServer.isRunning) mcpServer.port else settings.mcpPort,
        "configuredPort" to settings.mcpPort,
        "lan" to settings.mcpLan,
        "enabled" to settings.mcpEnabled,
        "toolCount" to mcpTools.count(),
        "tokenFingerprint" to Auth.fingerprint(settings.mcpToken),
        "requests" to mcpServer.requestCount,
        "authFailures" to mcpServer.authFailureCount,
        "version" to McpRouter.APP_VERSION,
        "protocolVersion" to McpRouter.PROTOCOL_PREFERRED,
        "supportedProtocols" to McpRouter.SUPPORTED_PROTOCOLS,
        "url" to "http://${if (settings.mcpLan) "<device-ip>" else "127.0.0.1"}:${if (mcpServer.isRunning) mcpServer.port else settings.mcpPort}/mcp",
        "endpoint" to "127.0.0.1:${if (mcpServer.isRunning) mcpServer.port else settings.mcpPort}",
    )

    fun emitStatus(checkEmbedded: Boolean = true) {
        eventBus.emit("status", statusMap(checkEmbedded))
    }

    companion object {
        private const val MAX_NET_EVENTS = 500
        private const val MAX_NET_BODY = 256 * 1024
    }

    fun statusMap(checkEmbedded: Boolean = true): Map<String, Any?> = mapOf(
        "injectMode" to serverManager.serverInfo.mode,
        "root" to runCatching { su.rootStatus().toMap() }.getOrElse {
            mapOf("active" to false, "suPresent" to false, "manager" to "", "reason" to it.message, "checkedAt" to 0L)
        },
        "server" to serverManager.serverMap(),
        "embedded" to serverManager.embeddedMap(checkEmbedded),
        "mcp" to mcpStatusMap(),
        "apps" to runtime.runtimesSnapshot(),
        "fridaVersion" to serverManager.serverInfo.clientVersion,
        "serviceRunning" to true,
    )
}