package com.andhook.app.core

import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.Settings
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * File-backed configuration store:
 *   filesDir/config/settings.json
 *   filesDir/config/apps/<pkg>.json
 * Writes are atomic (tmp + rename) and guarded by a single lock.
 */
class ConfigStore(val root: File, private val random: SecureRandom = SecureRandom()) {
    private val settingsFile = File(root, "settings.json")
    private val appsDir = File(root, "apps")
    private val lock = Any()

    init {
        root.mkdirs()
        appsDir.mkdirs()
    }

    fun loadSettings(): Settings = synchronized(lock) {
        val parsed = if (settingsFile.exists()) {
            runCatching { Settings.fromJson(JSONObject(settingsFile.readText())) }.getOrNull()
        } else null
        val s = parsed ?: Settings()
        if (!isValidToken(s.mcpToken)) {
            s.mcpToken = newToken()
            writeAtomic(settingsFile, s.toJson().toString(2))
        }
        s.normalized()
    }

    fun saveSettings(settings: Settings): Settings = synchronized(lock) {
        val next = settings.normalized()
        if (!isValidToken(next.mcpToken)) next.mcpToken = newToken()
        writeAtomic(settingsFile, next.toJson().toString(2))
        next
    }

    fun resetToken(): String = synchronized(lock) {
        val s = loadSettings()
        s.mcpToken = newToken()
        writeAtomic(settingsFile, s.toJson().toString(2))
        s.mcpToken
    }

    fun newToken(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun isValidToken(t: String): Boolean = t.length == 48 && t.all { it in '0'..'9' || it in 'a'..'f' }

    fun listAppConfigs(): List<AppConfig> = synchronized(lock) {
        val files = appsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        files.mapNotNull { f -> runCatching { AppConfig.fromJson(JSONObject(f.readText())) }.getOrNull() }
            .filter { it.pkg.isNotBlank() }
            .sortedBy { it.pkg }
    }

    fun getAppConfig(pkg: String): AppConfig? = synchronized(lock) {
        if (!validPkg(pkg)) return null
        val f = File(appsDir, "$pkg.json")
        if (!f.exists()) return null
        runCatching { AppConfig.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun saveAppConfig(cfg: AppConfig): AppConfig = synchronized(lock) {
        require(validPkg(cfg.pkg)) { "invalid package name: ${cfg.pkg}" }
        val now = System.currentTimeMillis()
        if (cfg.createdAt == 0L) cfg.createdAt = now
        cfg.updatedAt = now
        writeAtomic(File(appsDir, "${cfg.pkg}.json"), cfg.toJson().toString(2))
        cfg
    }

    fun deleteAppConfig(pkg: String): Boolean = synchronized(lock) {
        if (!validPkg(pkg)) return false
        File(appsDir, "$pkg.json").delete()
    }

    fun validPkg(pkg: String): Boolean =
        pkg.isNotEmpty() && pkg.length <= 200 && Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$").matches(pkg)

    private fun writeAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }
}