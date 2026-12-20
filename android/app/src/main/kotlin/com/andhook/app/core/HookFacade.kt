package com.andhook.app.core

import android.content.Context
import com.andhook.app.core.frida.FridaEngine
import com.andhook.app.core.frida.ServerManager
import com.andhook.app.core.frida.SuManager
import com.andhook.app.core.model.Settings
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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

    val engine = FridaEngine { msg -> engineLog.info(msg) }
    val su = SuManager { msg -> engineLog.info(msg) }
    val serverManager = ServerManager(appContext, engine, su) { msg -> engineLog.info(msg) }

    @Volatile
    var settings: Settings = configStore.loadSettings()

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-facade").apply { isDaemon = true }
    }

    init {
        serverManager.configure(settings.injectMode, settings.host, settings.port, settings.embeddedPort)
    }

    fun start() {
        engineLog.pruneOldFiles()
        engineLog.info("HookFacade started (injectMode=${settings.injectMode}, endpoint=${serverManager.currentAddress()})")
        emitStatus()
        // Connect asynchronously so Service.onCreate / main thread never blocks on frida.
        executor.execute {
            runCatching {
                if (settings.injectMode == "embedded") serverManager.refreshEmbedded(force = true)
                if (settings.injectMode == "external" || serverManager.embedded.running) serverManager.reconnect()
            }
            emitStatus()
        }
    }

    fun close() {
        runCatching { serverManager.stopEmbedded() }
        executor.shutdownNow()
        engineLog.info("HookFacade closed")
    }

    fun <T> runOp(timeoutSec: Long = 60, block: () -> T): T {
        if (Thread.currentThread().name == "andhook-facade") return block()
        val future = executor.submit(Callable { block() })
        try {
            return future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is CoreException) throw cause
            throw CoreException("INTERNAL", cause?.message ?: "internal error", "")
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw CoreException("TIMEOUT", "operation timed out after ${timeoutSec}s")
        }
    }

    /** MethodChannel entry point. */
    fun dispatch(method: String, args: JSONObject): Any? = runOp { handle(method, args) }

    internal fun handle(method: String, a: JSONObject): Any? = when (method) {
        // ---- settings / status ------------------------------------------
        "getStatus" -> statusMap()
        "getSettings" -> settings.toJson().toMap()
        "setSettings" -> applySettings(a.obj("settings") ?: JSONObject())
        "ping" -> mapOf("ok" to true, "time" to System.currentTimeMillis())

        // ---- injection source (M1) --------------------------------------
        "setInjectMode" -> setInjectMode(a)
        "testConnection" -> serverManager.testConnection(
            a.str("host", settings.host),
            a.int("port", settings.port),
        )
        "startEmbedded" -> {
            serverManager.startEmbedded()
            mapOf("ok" to true) + serverManager.embeddedMap()
        }
        "stopEmbedded" -> {
            serverManager.stopEmbedded()
            mapOf("ok" to true) + serverManager.embeddedMap()
        }
        "startServer" -> {
            val ok = if (settings.injectMode == "embedded") {
                serverManager.startEmbedded()
                true
            } else {
                serverManager.connectExternal(a.str("host", settings.host), a.int("port", settings.port))
            }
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
            emitStatus()
            mapOf("ok" to true, "server" to serverManager.serverMap())
        }
        "serverStatus" -> mapOf(
            "server" to serverManager.serverMap(),
            "embedded" to serverManager.embeddedMap(),
        )
        else -> throw CoreException("UNKNOWN_METHOD", "unknown method: $method")
    }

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
            runCatching { if (next.injectMode == "embedded") serverManager.refreshEmbedded(force = true) }
            serverManager.reconnect()
        }
        emitStatus()
        return settings.toJson().toMap()
    }

    fun emitStatus() {
        eventBus.emit("status", statusMap())
    }

    // ---- status pieces (extended by later milestones) ---------------------

    private fun mcpStatusMap(): Map<String, Any?> = mapOf(
        "running" to false,
        "port" to settings.mcpPort,
        "lan" to settings.mcpLan,
        "toolCount" to 0,
        "tokenFingerprint" to "",
        "requests" to 0,
    )

    private fun appsStatusList(): List<Any> = emptyList()

    fun statusMap(): Map<String, Any?> = mapOf(
        "injectMode" to serverManager.serverInfo.mode,
        "server" to serverManager.serverMap(),
        "embedded" to serverManager.embeddedMap(),
        "mcp" to mcpStatusMap(),
        "apps" to appsStatusList(),
        "fridaVersion" to serverManager.serverInfo.clientVersion,
        "serviceRunning" to true,
    )
}