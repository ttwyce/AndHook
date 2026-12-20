package com.andhook.app.core

import android.content.Context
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
    val filesDir: File = context.filesDir
    val configStore = ConfigStore(File(filesDir, "config"))
    val eventBus = EventBus()
    val engineLog = EngineLog(File(filesDir, "logs"))

    @Volatile
    var settings: Settings = configStore.loadSettings()

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "andhook-facade").apply { isDaemon = true }
    }

    fun start() {
        engineLog.pruneOldFiles()
        engineLog.info("HookFacade started (injectMode=${settings.injectMode})")
        emitStatus()
    }

    fun close() {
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
        "getStatus" -> statusMap()
        "getSettings" -> settings.toJson().toMap()
        "setSettings" -> applySettings(a.obj("settings") ?: JSONObject())
        "ping" -> mapOf("ok" to true, "time" to System.currentTimeMillis())
        else -> throw CoreException("UNKNOWN_METHOD", "unknown method: $method")
    }

    fun applySettings(patch: JSONObject): Map<String, Any?> {
        val merged = settings.toJson()
        val keys = patch.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            merged.put(k, patch.opt(k))
        }
        val next = Settings.fromJson(merged).normalized()
        if (next.mcpToken.isBlank()) next.mcpToken = settings.mcpToken
        settings = configStore.saveSettings(next)
        engineLog.info("settings updated")
        emitStatus()
        return settings.toJson().toMap()
    }

    fun emitStatus() {
        eventBus.emit("status", statusMap())
    }

    fun statusMap(): Map<String, Any?> = mapOf(
        "injectMode" to settings.injectMode,
        "server" to mapOf(
            "connected" to false,
            "version" to "",
            "host" to settings.host,
            "port" to settings.port,
            "clientVersion" to "",
        ),
        "embedded" to mapOf(
            "running" to false,
            "pid" to 0,
            "port" to settings.embeddedPort,
            "version" to "",
            "assetAvailable" to false,
        ),
        "mcp" to mapOf(
            "running" to false,
            "port" to settings.mcpPort,
            "lan" to settings.mcpLan,
            "toolCount" to 0,
            "tokenFingerprint" to "",
            "requests" to 0,
        ),
        "apps" to emptyList<Any>(),
        "fridaVersion" to "",
        "serviceRunning" to true,
    )
}