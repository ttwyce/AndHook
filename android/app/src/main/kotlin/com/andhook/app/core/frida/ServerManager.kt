package com.andhook.app.core.frida

import android.content.Context
import com.andhook.app.core.CoreException
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** frida client/server major-version compatibility check (DESIGN §3.5). */
object FridaCompat {
    fun major(version: String): Int =
        version.trim().removePrefix("v").substringBefore('.').toIntOrNull() ?: -1

    fun isCompatible(client: String, server: String): Boolean {
        if (server.isBlank() || client.isBlank()) return true
        val c = major(client)
        val s = major(server)
        return c < 0 || s < 0 || c == s
    }
}

/**
 * Owns the frida-server connection for both injection sources (DESIGN §3.5):
 *
 *  - external: connect to an already running frida-server (e.g. florida-zygisk on 127.0.0.1:8848)
 *  - embedded: extract the bundled frida-server-arm64 asset to /data/local/tmp/andhook via `su`,
 *    start/stop it with a pid file + watchdog style liveness checks, then connect to loopback.
 *
 * All methods are called from the facade executor (synchronized for safety).
 */
class ServerManager(
    private val context: Context,
    private val engine: FridaEngine,
    private val su: SuManager,
    private val log: (String) -> Unit,
) {
    data class ServerInfo(
        var mode: String = "external",
        var connected: Boolean = false,
        var version: String = "",
        var host: String = "127.0.0.1",
        var port: Int = 8848,
        var clientVersion: String = "",
        var lastError: String = "",
        var deviceId: Long = -1L,
        var activeAddress: String = "",
    )

    data class EmbeddedState(
        var running: Boolean = false,
        var pid: Int = 0,
        var port: Int = 27042,
        var version: String = "",
        var assetAvailable: Boolean = false,
        var lastError: String = "",
        var installing: Boolean = false,
    )

    val serverInfo = ServerInfo()
    val embedded = EmbeddedState()

    private val pidFile = File(context.filesDir, "run/embedded.pid")
    private var lastEmbeddedCheck = 0L

    companion object {
        fun addressOf(host: String, port: Int): String {
            val h = host.trim()
            return if (h.contains(':') && !h.startsWith("[")) "[$h]:$port" else "$h:$port"
        }

        fun validHost(host: String): Boolean =
            host.isNotBlank() && Regex("^[A-Za-z0-9._:\\-\\[\\]]{1,255}$").matches(host.trim())

        fun extractVersion(params: Map<String, String>): String =
            params["version"]?.takeIf { it.isNotBlank() }
                ?: params["frida_version"]?.takeIf { it.isNotBlank() }
                ?: ""
    }

    // ---- Configuration ----------------------------------------------------

    fun configure(mode: String, host: String, port: Int, embeddedPort: Int) {
        serverInfo.mode = if (mode == "embedded") "embedded" else "external"
        serverInfo.host = host.trim().ifBlank { "127.0.0.1" }
        serverInfo.port = port.coerceIn(1, 65535)
        embedded.port = embeddedPort.coerceIn(1, 65535)
        embedded.assetAvailable = assetExists()
    }

    fun assetExists(): Boolean = runCatching {
        val entries = context.assets.list("frida")?.toList() ?: emptyList()
        entries.contains(File(RootCommands.ASSET_PATH).name)
    }.getOrDefault(false)

    fun currentAddress(): String =
        if (serverInfo.mode == "embedded") "127.0.0.1:${embedded.port}"
        else addressOf(serverInfo.host, serverInfo.port)

    // ---- Connection lifecycle --------------------------------------------

    @Synchronized
    fun connect(): Boolean {
        val host: String
        val port: Int
        if (serverInfo.mode == "embedded") {
            host = "127.0.0.1"
            port = embedded.port
        } else {
            host = serverInfo.host
            port = serverInfo.port
        }
        return connectTo(host, port)
    }

    private fun connectTo(host: String, port: Int): Boolean {
        disconnectInternal()
        serverInfo.host = host
        serverInfo.port = port
        if (!validHost(host)) {
            serverInfo.lastError = "invalid host: $host"
            serverInfo.connected = false
            return false
        }
        val address = addressOf(host, port)
        return try {
            val client = engine.ensureInit()
            serverInfo.clientVersion = client
            val id = engine.addRemoteDevice(address)
            val params = runCatching { engine.deviceParameters(id) }.getOrNull() ?: JSONObject()
            val version = extractVersion(paramsToMap(params))
            if (!FridaCompat.isCompatible(client, version)) {
                runCatching { engine.removeDevice(id) }
                serverInfo.connected = false
                serverInfo.deviceId = -1L
                serverInfo.activeAddress = ""
                serverInfo.version = version
                serverInfo.lastError = "frida version mismatch: client $client vs server $version"
                log("frida version mismatch: client=$client server=$version")
                return false
            }
            serverInfo.deviceId = id
            serverInfo.activeAddress = address
            serverInfo.version = version
            serverInfo.connected = true
            serverInfo.lastError = ""
            log("connected to frida-server at $address (server=${version.ifBlank { "?" }}, client=$client)")
            true
        } catch (t: Throwable) {
            serverInfo.connected = false
            serverInfo.deviceId = -1L
            serverInfo.activeAddress = ""
            serverInfo.lastError = t.message ?: t.javaClass.simpleName
            log("connect to $address failed: ${serverInfo.lastError}")
            false
        }
    }

    private fun disconnectInternal() {
        val id = serverInfo.deviceId
        if (id >= 0) runCatching { engine.removeDevice(id) }
        serverInfo.deviceId = -1L
        serverInfo.activeAddress = ""
        serverInfo.connected = false
        serverInfo.version = ""
    }

    /** Explicit connect for the external source (settings page "连接" button). */
    @Synchronized
    fun connectExternal(host: String, port: Int): Boolean {
        serverInfo.mode = "external"
        serverInfo.host = host.trim().ifBlank { "127.0.0.1" }
        serverInfo.port = port.coerceIn(1, 65535)
        return connectTo(serverInfo.host, serverInfo.port)
    }

    /** Disconnects from the current frida-server without touching the embedded process. */
    @Synchronized
    fun disconnect(): Boolean {
        disconnectInternal()
        return true
    }

    /** Disconnects and, depending on the mode, reconnects (or checks the embedded server). */
    @Synchronized
    fun reconnect(): Boolean {
        disconnectInternal()
        if (serverInfo.mode == "embedded") {
            refreshEmbedded(force = true)
            if (!embedded.running) {
                serverInfo.lastError = embedded.lastError.ifBlank { "embedded frida-server is not running" }
                return false
            }
            return connect()
        }
        return connect()
    }

    /** Returns the connected native device id or throws [CoreException]. */
    fun ensureConnected(): Long {
        if (serverInfo.connected && serverInfo.deviceId >= 0) return serverInfo.deviceId
        if (connect() && serverInfo.connected) return serverInfo.deviceId
        val hint = when (serverInfo.mode) {
            "embedded" -> "请先在设置中启动内置 frida-server"
            else -> "请确认 frida-server 正在运行，且 host/port 配置正确"
        }
        throw CoreException(
            "SERVER_NOT_CONNECTED",
            serverInfo.lastError.ifBlank { "frida-server not connected" },
            hint,
        )
    }

    /** Non-destructive connectivity probe used by the settings page. */
    fun testConnection(host: String, port: Int): JSONObject {
        val out = JSONObject()
        out.put("ok", false)
        out.put("version", "")
        val h = host.trim()
        if (!validHost(h) || port !in 1..65535) {
            out.put("error", "invalid host or port")
            return out
        }
        val address = addressOf(h, port)
        if (serverInfo.connected && serverInfo.activeAddress == address) {
            out.put("ok", true)
            out.put("version", serverInfo.version)
            out.put("clientVersion", serverInfo.clientVersion)
            out.put("compatible", true)
            out.put("reused", true)
            return out
        }
        var tmpId = -1L
        try {
            val client = engine.ensureInit()
            out.put("clientVersion", client)
            tmpId = engine.addRemoteDevice(address)
            val params = paramsToMap(engine.deviceParameters(tmpId))
            val version = extractVersion(params)
            val compatible = FridaCompat.isCompatible(client, version)
            out.put("ok", true)
            out.put("version", version)
            out.put("compatible", compatible)
            if (!compatible) out.put("warning", "frida major version mismatch (client $client, server $version)")
            if (params.isNotEmpty()) out.put("params", JSONObject(params))
        } catch (t: Throwable) {
            out.put("ok", false)
            out.put("error", t.message ?: t.javaClass.simpleName)
        } finally {
            if (tmpId >= 0) runCatching { engine.removeDevice(tmpId) }
        }
        return out
    }

    private fun paramsToMap(obj: JSONObject): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.opt(k)?.toString() ?: ""
        }
        return out
    }

    // ---- Embedded frida-server -------------------------------------------

    @Synchronized
    fun refreshEmbedded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastEmbeddedCheck in 0 until 1500) return
        lastEmbeddedCheck = now
        embedded.assetAvailable = embedded.assetAvailable || assetExists()
        val savedPid = readSavedPid()
        if (savedPid > 0) {
            val alive = su.run(RootCommands.isAlive(savedPid), timeoutSec = 8).ok
            if (alive) {
                embedded.running = true
                embedded.pid = savedPid
                if (embedded.version.isBlank() && serverInfo.connected && serverInfo.mode == "embedded") {
                    embedded.version = serverInfo.version
                }
            } else {
                if (embedded.running) log("embedded frida-server (pid=$savedPid) is no longer running")
                clearSavedPid()
                embedded.running = false
                embedded.pid = 0
                embedded.version = ""
            }
        } else {
            embedded.running = false
            embedded.pid = 0
        }
    }

    private fun isPortListening(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 300)
            true
        }
    } catch (t: Throwable) {
        false
    }

    @Synchronized
    fun startEmbedded(): EmbeddedState {
        embedded.lastError = ""
        embedded.assetAvailable = assetExists()
        try {
            serverInfo.clientVersion = engine.ensureInit()
        } catch (t: Throwable) {
            embedded.lastError = t.message ?: "frida native library unavailable"
            throw CoreException("FRIDA_NATIVE_UNAVAILABLE", embedded.lastError, "原生库 libfrida_jni 加载失败")
        }
        if (serverInfo.mode != "embedded") {
            throw CoreException("WRONG_MODE", "current inject mode is not embedded", "请先将注入源切换为内置")
        }
        if (!su.isRootAvailable()) {
            embedded.lastError = "su not available"
            throw CoreException("SU_UNAVAILABLE", "root (su) is required for the embedded frida-server", "请确认设备已 root 且已授予本应用 root 权限")
        }
        val port = embedded.port
        refreshEmbedded(force = true)
        if (embedded.running) {
            if (!serverInfo.connected) connect()
            return embedded
        }
        if (isPortListening(port)) {
            embedded.lastError = "port $port is already in use"
            throw CoreException("PORT_IN_USE", embedded.lastError, "端口被占用，请更换内置端口或停止占用该端口的进程")
        }
        try {
            prepareBinary()
            embedded.installing = true
            val start = su.run(RootCommands.startServer(port), timeoutSec = 15)
            if (!start.ok) {
                throw CoreException("EMBEDDED_START_FAILED", "failed to launch frida-server: ${start.output}${start.error}")
            }
            var pid = 0
            for (i in 0 until 12) {
                val out = su.run(RootCommands.readPid(), timeoutSec = 5).output
                pid = out.trim().lines().firstOrNull()?.trim()?.toIntOrNull() ?: 0
                if (pid > 0) break
                runCatching { Thread.sleep(150) }
            }
            if (pid <= 0) {
                throw CoreException("EMBEDDED_START_FAILED", "frida-server did not report a pid", tailLogHint())
            }
            if (!su.run(RootCommands.isAlive(pid), timeoutSec = 5).ok) {
                throw CoreException("EMBEDDED_START_FAILED", "frida-server exited immediately", tailLogHint())
            }
            savePid(pid)
            embedded.pid = pid
            embedded.running = true
            var connected = false
            var lastErr = ""
            for (i in 0 until 12) {
                if (connect() && serverInfo.connected) {
                    connected = true
                    break
                }
                lastErr = serverInfo.lastError
                runCatching { Thread.sleep(250) }
            }
            if (!connected) {
                stopEmbeddedInternal()
                throw CoreException(
                    "EMBEDDED_CONNECT_FAILED",
                    lastErr.ifBlank { "cannot connect to embedded frida-server on port $port" },
                    tailLogHint(),
                )
            }
            embedded.version = serverInfo.version
            embedded.lastError = ""
            log("embedded frida-server started (pid=$pid, port=$port, version=${serverInfo.version.ifBlank { "?" }})")
            return embedded
        } catch (e: CoreException) {
            embedded.lastError = e.message
            throw e
        } finally {
            embedded.installing = false
        }
    }

    private fun prepareBinary() {
        if (su.run(RootCommands.testExecutable(), timeoutSec = 8).ok) return
        if (!assetExists()) {
            throw CoreException(
                "EMBEDDED_ASSET_MISSING",
                "bundled frida-server binary is missing",
                "当前 APK 未打包内置 frida-server（请使用 release 构建，或手动将 frida-server-arm64 放到 /data/local/tmp/andhook/）",
            )
        }
        val mk = su.run(RootCommands.ensureDir(), timeoutSec = 8)
        if (!mk.ok) throw CoreException("SU_FAILED", "cannot create ${RootCommands.DIR}: ${mk.output}")

        val cacheFile = File(context.cacheDir, RootCommands.XZ_NAME)
        try {
            context.assets.open(RootCommands.ASSET_PATH).use { input ->
                cacheFile.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
        } catch (t: Throwable) {
            throw CoreException("EMBEDDED_INSTALL_FAILED", "cannot read bundled asset: ${t.message}")
        }
        log("installing frida-server from asset (${cacheFile.length() / 1024} KB)")
        val cp = su.run(RootCommands.copyFromCache(cacheFile.absolutePath, RootCommands.XZ_NAME), timeoutSec = 30)
        if (!cp.ok) {
            throw CoreException("EMBEDDED_INSTALL_FAILED", "copy to ${RootCommands.DIR} failed: ${cp.output}${cp.error}")
        }
        val xz = su.run(RootCommands.hasXz(), timeoutSec = 8)
        if (!xz.ok || xz.output.isBlank()) {
            throw CoreException(
                "XZ_UNAVAILABLE",
                "xz is not available on this device",
                "可手动将 frida-server-arm64 放到 ${RootCommands.DIR}/ 后重试",
            )
        }
        val dec = su.run(RootCommands.decompressXz(RootCommands.XZ_NAME), timeoutSec = 90)
        if (!dec.ok || !su.run(RootCommands.testExecutable(), timeoutSec = 8).ok) {
            throw CoreException("EMBEDDED_INSTALL_FAILED", "failed to decompress frida-server: ${dec.output}${dec.error}")
        }
        runCatching { cacheFile.delete() }
    }

    @Synchronized
    fun stopEmbedded(): EmbeddedState {
        stopEmbeddedInternal()
        embedded.lastError = ""
        return embedded
    }

    private fun stopEmbeddedInternal() {
        val pid = embedded.pid.takeIf { it > 0 } ?: readSavedPid()
        if (pid > 0) {
            su.run(RootCommands.stopServer(), timeoutSec = 8)
            runCatching { su.run("kill $pid 2>/dev/null; true", timeoutSec = 5) }
            clearSavedPid()
            log("embedded frida-server stopped (pid=$pid)")
        }
        if (serverInfo.mode == "embedded") disconnectInternal()
        embedded.running = false
        embedded.pid = 0
        embedded.version = ""
    }

    private fun tailLogHint(): String {
        val r = su.run(RootCommands.tailLog(20), timeoutSec = 6)
        return r.output.trim().takeLast(600).ifBlank { "查看 ${RootCommands.LOG_FILE}" }
    }

    private fun readSavedPid(): Int = runCatching {
        if (!pidFile.exists()) 0 else pidFile.readText().trim().toIntOrNull() ?: 0
    }.getOrDefault(0)

    private fun savePid(pid: Int) {
        runCatching {
            pidFile.parentFile?.mkdirs()
            pidFile.writeText(pid.toString())
        }
    }

    private fun clearSavedPid() {
        runCatching { pidFile.delete() }
    }

    // ---- Status -----------------------------------------------------------

    fun serverMap(): Map<String, Any?> {
        val embeddedMode = serverInfo.mode == "embedded"
        return mapOf(
            "connected" to serverInfo.connected,
            "version" to serverInfo.version,
            "host" to (if (embeddedMode) "127.0.0.1" else serverInfo.host),
            "port" to (if (embeddedMode) embedded.port else serverInfo.port),
            "mode" to serverInfo.mode,
            "clientVersion" to serverInfo.clientVersion,
            "lastError" to serverInfo.lastError,
            "error" to serverInfo.lastError,
            "address" to serverInfo.activeAddress,
        )
    }

    fun embeddedMap(checkAlive: Boolean = true): Map<String, Any?> {
        if (checkAlive) refreshEmbedded()
        return mapOf(
            "running" to embedded.running,
            "pid" to embedded.pid,
            "port" to embedded.port,
            "version" to embedded.version,
            "assetAvailable" to embedded.assetAvailable,
            "lastError" to embedded.lastError,
            "installing" to embedded.installing,
        )
    }
}