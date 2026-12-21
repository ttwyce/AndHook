package com.andhook.app.core.model

import com.andhook.app.core.bool
import com.andhook.app.core.int
import com.andhook.app.core.long
import com.andhook.app.core.obj
import com.andhook.app.core.str
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** HookConfig — aligned with SimpleHook's 12-field model plus a stable `id`. */
data class HookConfig(
    var id: String = "",
    var mode: Int = 0,
    var className: String = "",
    var methodName: String = "",
    var params: String = "",
    var fieldName: String = "",
    var fieldClassName: String = "",
    var resultValues: String = "",
    var hookPoint: String = "before",
    var returnClassName: String = "",
    var fieldType: String = "",
    var desc: String = "",
    var enable: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("mode", mode)
        put("className", className)
        put("methodName", methodName)
        put("params", params)
        put("fieldName", fieldName)
        put("fieldClassName", fieldClassName)
        put("resultValues", resultValues)
        put("hookPoint", if (hookPoint == "after") "after" else "before")
        put("returnClassName", returnClassName)
        put("fieldType", fieldType)
        put("desc", desc)
        put("enable", enable)
    }

    fun normalized(): HookConfig = copy(
        id = id.ifBlank { newId() },
        mode = mode.coerceIn(0, 10),
        hookPoint = if (hookPoint == "after") "after" else "before",
    )

    companion object {
        fun newId(): String = "h" + UUID.randomUUID().toString().replace("-", "").take(10)

        fun fromJson(o: JSONObject): HookConfig = HookConfig(
            id = o.str("id").ifBlank { newId() },
            mode = o.int("mode", 0).coerceIn(0, 10),
            className = o.str("className"),
            methodName = o.str("methodName"),
            params = o.str("params"),
            fieldName = o.str("fieldName"),
            fieldClassName = o.str("fieldClassName"),
            resultValues = o.str("resultValues"),
            hookPoint = if (o.str("hookPoint", "before") == "after") "after" else "before",
            returnClassName = o.str("returnClassName"),
            fieldType = o.str("fieldType"),
            desc = o.str("desc"),
            enable = o.bool("enable", true),
        )
    }
}

/** Global settings — schema shared with Dart `Settings` and `config/settings.json`. */
data class Settings(
    var injectMode: String = "external",
    var host: String = "127.0.0.1",
    var port: Int = 8848,
    var embeddedPort: Int = 27042,
    var autostart: Boolean = false,
    var autoAttach: Boolean = true,
    var autoRelaunch: Boolean = false,
    var spawnRelaunch: Boolean = false,
    var autoAttachSubprocess: Boolean = false,
    var autoDexDumpDefault: Boolean = false,
    var prelude: Boolean = true,
    var notifyOnInjectSuccess: Boolean = true,
    var backGuard: Boolean = true,
    var maxRecordsMb: Int = 20,
    var recordStack: Boolean = false,
    var recordBase64: Boolean = false,
    var recordHex: Boolean = false,
    var redact: Boolean = false,
    var fuseThreshold: Int = 3,
    var mcpEnabled: Boolean = false,
    var mcpPort: Int = 18082,
    var mcpLan: Boolean = false,
    var mcpToken: String = "",
    var theme: String = "system",
    var locale: String = "zh",
    var extra: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        val it = extra.keys()
        while (it.hasNext()) {
            val k = it.next()
            o.put(k, extra.opt(k))
        }
        o.put("injectMode", injectMode)
        o.put("host", host)
        o.put("port", port)
        o.put("embeddedPort", embeddedPort)
        o.put("autostart", autostart)
        o.put("autoAttach", autoAttach)
        o.put("autoRelaunch", autoRelaunch)
        o.put("spawnRelaunch", spawnRelaunch)
        o.put("autoAttachSubprocess", autoAttachSubprocess)
        o.put("autoDexDumpDefault", autoDexDumpDefault)
        o.put("prelude", prelude)
        o.put("notifyOnInjectSuccess", notifyOnInjectSuccess)
        o.put("backGuard", backGuard)
        o.put("maxRecordsMb", maxRecordsMb)
        o.put("recordStack", recordStack)
        o.put("recordBase64", recordBase64)
        o.put("recordHex", recordHex)
        o.put("redact", redact)
        o.put("fuseThreshold", fuseThreshold)
        o.put("mcpEnabled", mcpEnabled)
        o.put("mcpPort", mcpPort)
        o.put("mcpLan", mcpLan)
        o.put("mcpToken", mcpToken)
        o.put("theme", theme)
        o.put("locale", locale)
        return o
    }

    fun normalized(): Settings = copy(
        injectMode = if (injectMode == "embedded") "embedded" else "external",
        theme = if (theme in setOf("system", "light", "dark")) theme else "system",
        fuseThreshold = fuseThreshold.coerceIn(1, 20),
        maxRecordsMb = maxRecordsMb.coerceIn(1, 512),
        port = port.coerceIn(1, 65535),
        embeddedPort = embeddedPort.coerceIn(1, 65535),
        mcpPort = mcpPort.coerceIn(1024, 65535),
    )

    companion object {
        private val KNOWN = setOf(
            "injectMode", "host", "port", "embeddedPort", "autostart", "autoAttach",
            "autoRelaunch", "spawnRelaunch", "autoAttachSubprocess", "autoDexDumpDefault", "prelude", "notifyOnInjectSuccess", "backGuard", "maxRecordsMb",
            "recordStack", "recordBase64", "recordHex", "redact", "fuseThreshold",
            "mcpEnabled", "mcpPort", "mcpLan", "mcpToken", "theme", "locale",
        )

        fun fromJson(o: JSONObject): Settings {
            val d = Settings()
            val extra = JSONObject()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (k !in KNOWN) extra.put(k, o.opt(k))
            }
            return Settings(
                injectMode = if (o.str("injectMode", d.injectMode) == "embedded") "embedded" else "external",
                host = o.str("host", d.host),
                port = o.int("port", d.port),
                embeddedPort = o.int("embeddedPort", d.embeddedPort),
                autostart = o.bool("autostart", d.autostart),
                autoAttach = o.bool("autoAttach", d.autoAttach),
                autoRelaunch = o.bool("autoRelaunch", d.autoRelaunch),
                spawnRelaunch = o.bool("spawnRelaunch", d.spawnRelaunch),
                autoAttachSubprocess = o.bool("autoAttachSubprocess", d.autoAttachSubprocess),
                autoDexDumpDefault = o.bool("autoDexDumpDefault", d.autoDexDumpDefault),
                prelude = o.bool("prelude", d.prelude),
                notifyOnInjectSuccess = o.bool("notifyOnInjectSuccess", d.notifyOnInjectSuccess),
                backGuard = o.bool("backGuard", d.backGuard),
                maxRecordsMb = o.int("maxRecordsMb", d.maxRecordsMb),
                recordStack = o.bool("recordStack", d.recordStack),
                recordBase64 = o.bool("recordBase64", d.recordBase64),
                recordHex = o.bool("recordHex", d.recordHex),
                redact = o.bool("redact", d.redact),
                fuseThreshold = o.int("fuseThreshold", d.fuseThreshold),
                mcpEnabled = o.bool("mcpEnabled", d.mcpEnabled),
                mcpPort = o.int("mcpPort", d.mcpPort),
                mcpLan = o.bool("mcpLan", d.mcpLan),
                mcpToken = o.str("mcpToken", d.mcpToken),
                theme = o.str("theme", d.theme),
                locale = o.str("locale", d.locale),
                extra = extra,
            ).normalized()
        }
    }
}

/** Normalization/validation rules for per-app injection timing (shared by UI, watcher and MCP). */
object InjectTimingRules {
    const val MAX_DELAY_SEC = 300
    const val MAX_FILTER_LEN = 200

    fun normalizeDelay(sec: Int): Int = sec.coerceIn(0, MAX_DELAY_SEC)

    /**
     * Comma/newline separated process names; supports `*` wildcards. Empty means the
     * default package+subprocess matching. Deduplicates and bounds the stored value.
     */
    fun normalizeFilter(raw: String): String {
        val parts = raw.split(Regex("[,\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.take(96) }
            .distinct()
        return parts.joinToString(",").take(MAX_FILTER_LEN).trim(',')
    }

    fun filterTokens(filter: String): List<String> =
        normalizeFilter(filter).split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

/** Per-app configuration stored at `config/apps/<pkg>.json`. */
data class AppConfig(
    var pkg: String,
    var appName: String = "",
    var enabled: Boolean = false,
    var autoAttach: Boolean = true,
    var autoAttachSubprocess: Boolean = false,
    var hooks: MutableList<HookConfig> = mutableListOf(),
    var extensions: JSONObject = JSONObject(),
    var createdAt: Long = 0L,
    var updatedAt: Long = 0L,
    /** Delay (seconds) between detecting a new target process and auto-attaching; 0 = immediate. */
    var injectDelaySec: Int = 0,
    /** Comma-separated process names (globs with `*` allowed); empty = default package matching. */
    var processFilter: String = "",
    /** Run one automatic dex dump right after this app is successfully injected (default off). */
    var autoDexDump: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("pkg", pkg)
        put("appName", appName)
        put("enabled", enabled)
        put("autoAttach", autoAttach)
        put("autoAttachSubprocess", autoAttachSubprocess)
        put("hooks", JSONArray().also { a -> hooks.forEach { a.put(it.toJson()) } })
        put("extensions", extensions)
        put("scripts", JSONArray())
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("injectDelaySec", injectDelaySec)
        put("processFilter", processFilter)
        put("autoDexDump", autoDexDump)
    }

    companion object {
        fun fromJson(o: JSONObject): AppConfig {
            val hooks = ArrayList<HookConfig>()
            val arr = o.opt("hooks") as? JSONArray
            if (arr != null) {
                for (i in 0 until arr.length()) (arr.opt(i) as? JSONObject)?.let { hooks.add(HookConfig.fromJson(it)) }
            }
            return AppConfig(
                pkg = o.str("pkg"),
                appName = o.str("appName"),
                enabled = o.bool("enabled", false),
                autoAttach = o.bool("autoAttach", true),
                autoAttachSubprocess = o.bool("autoAttachSubprocess", false),
                hooks = hooks,
                extensions = o.obj("extensions") ?: JSONObject(),
                createdAt = o.long("createdAt", 0L),
                updatedAt = o.long("updatedAt", 0L),
                injectDelaySec = InjectTimingRules.normalizeDelay(o.int("injectDelaySec", 0)),
                processFilter = InjectTimingRules.normalizeFilter(o.str("processFilter")),
                autoDexDump = o.bool("autoDexDump", false),
            )
        }
    }
}