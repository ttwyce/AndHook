package com.andhook.app.core.hook

import org.json.JSONArray
import org.json.JSONObject
import com.andhook.app.core.fromJsonValue
import com.andhook.app.core.toMap

/**
 * Extension catalog aligned with SimpleHook's extension page (DESIGN §3.3).
 * Fields are always present (defaults below); first-wave subset is marked [Switch.supported],
 * the rest stay in the schema but are greyed out in the UI and ignored by [ExtensionJs].
 */
object ExtensionCatalog {

    data class Switch(
        val key: String,
        val group: String,
        val title: String,
        val description: String,
        val supported: Boolean,
        val options: List<String> = emptyList(),
    )

    data class Group(val id: String, val title: String)

    val GROUPS: List<Group> = listOf(
        Group("general", "总开关"),
        Group("record", "记录设置"),
        Group("algo", "算法分析"),
        Group("ui", "界面交互"),
        Group("dialog", "弹窗拦截"),
        Group("web", "Web 与 JSON"),
        Group("security", "环境安全"),
        Group("runtime", "运行控制"),
    )

    val SWITCHES: List<Switch> = listOf(
        Switch("all", "general", "扩展总开关", "关闭时所有扩展均不生效", true),
        Switch(
            "recordSettings", "record", "记录设置", "记录栈/Base64/Hex 与缓存上限",
            true, listOf("enable", "enableStack", "enableBase64", "enableHex", "cacheSizeMb", "maxRecordMb"),
        ),
        Switch("base64", "algo", "Base64", "记录 Base64 编解码调用与结果", true),
        Switch("messageDigest", "algo", "消息摘要", "记录 MessageDigest（MD5/SHA/SM3）", true, listOf("md5", "sha1", "sha256", "sha512", "sm3")),
        Switch("hmac", "algo", "HMAC", "记录 Mac/HMAC 计算", true, listOf("md5", "sha1", "sha256", "sm3")),
        Switch(
            "cipher", "algo", "Cipher", "记录 Cipher 加解密",
            true, listOf("aes", "des", "des3", "rsa", "sm2", "sm4", "chacha20", "rc4", "pbe", "other"),
        ),
        Switch("recordToast", "ui", "记录 Toast", "记录 Toast.makeText 的文案", true),
        Switch("recordDialog", "ui", "记录弹窗", "记录 Dialog.show", true),
        Switch("cancelDialog", "ui", "取消弹窗", "拦截 Dialog.show 并直接关闭", true),
        Switch("recordPopup", "ui", "记录 PopupWindow", "后续支持", false),
        Switch("cancelPopup", "ui", "取消 PopupWindow", "后续支持", false),
        Switch("recordClick", "ui", "记录点击事件", "后续支持", false),
        Switch("recordIntent", "ui", "记录 Intent", "后续支持", false),
        Switch("recordTextAssign", "ui", "记录控件文本赋值", "后续支持", false),
        Switch("blockDialog", "dialog", "拦截弹窗", "按关键词/ViewId 拦截（后续支持）", false, listOf("enable", "keywordEnable", "keywords", "idEnable", "ids")),
        Switch("recordUrl", "web", "记录 WebView URL", "后续支持", false),
        Switch("enableWebDebug", "web", "开启 WebView 调试", "后续支持", false),
        Switch("recordJsonObject", "web", "记录 JSONObject", "后续支持", false),
        Switch("recordJsonArray", "web", "记录 JSONArray", "后续支持", false),
        Switch("recordSignature", "security", "记录签名信息", "记录 Signature.toByteArray / toCharsString", true),
        Switch("guiseSign", "security", "伪装签名", "用配置的签名替换 toByteArray 返回值", true, listOf("enabled", "entries")),
        Switch("filterClipboard", "security", "剪贴板过滤", "记录/拦截剪贴板读写，可按关键词过滤", true, listOf("enabled", "record", "blockRead", "blockWrite", "filterKeywords")),
        Switch("recordContacts", "security", "记录联系人", "后续支持", false),
        Switch("disableAG", "security", "禁用无障碍", "后续支持", false),
        Switch("disableSport", "security", "禁用传感器", "后续支持", false),
        Switch("blockAdb", "security", "禁用 ADB", "把 Settings adb_enabled 读取结果伪装为 0", true),
        Switch("detectVpn", "security", "检测 VPN", "记录 VPN 传输与 tun 网卡", true),
        Switch("exitConfig", "runtime", "退出配置", "记录并按配置放行/阻止 System.exit / killProcess", true, listOf("enable", "finish", "exit", "kill", "recordCrash")),
        Switch("fileMonitor", "runtime", "文件监控", "记录文件读写/删除", true, listOf("enable", "recordCreate", "recordDelete", "recordRead", "recordWrite", "recordAssets", "cacheSizeKb")),
        Switch("hotFix", "runtime", "热修复", "后续支持", false, listOf("enable", "recordSuccessfulResults")),
    )

    val SUPPORTED: Set<String> = SWITCHES.filter { it.supported }.map { it.key }.toSet()

    private val DEFAULTS_JSON = """
        {
          "all": false,
          "base64": false,
          "messageDigest": {"enable": false, "md5": true, "sha1": true, "sha256": true, "sha512": true, "sm3": true},
          "hmac": {"enable": false, "md5": true, "sha1": true, "sha256": true, "sm3": true},
          "cipher": {"enable": false, "aes": true, "des": true, "des3": true, "rsa": true, "sm2": true, "sm4": true, "chacha20": true, "rc4": true, "pbe": true, "other": true},
          "recordToast": false,
          "recordDialog": false,
          "cancelDialog": false,
          "recordPopup": false,
          "cancelPopup": false,
          "recordClick": false,
          "recordIntent": false,
          "recordTextAssign": false,
          "blockDialog": {"enable": false, "keywordEnable": false, "keywords": [], "idEnable": false, "ids": []},
          "recordUrl": false,
          "enableWebDebug": false,
          "recordJsonObject": false,
          "recordJsonArray": false,
          "recordSignature": false,
          "guiseSign": {"enabled": false, "entries": []},
          "filterClipboard": {"enabled": false, "record": true, "blockRead": false, "blockWrite": false, "filterKeywords": []},
          "recordContacts": false,
          "disableAG": false,
          "disableSport": false,
          "blockAdb": false,
          "detectVpn": false,
          "exitConfig": {"enable": false, "finish": false, "exit": false, "kill": false, "recordCrash": false},
          "fileMonitor": {"enable": false, "recordCreate": false, "recordDelete": false, "recordRead": false, "recordWrite": false, "recordAssets": false, "cacheSizeKb": 256},
          "hotFix": {"enable": false, "recordSuccessfulResults": false},
          "recordSettings": {"enable": false, "enableStack": true, "enableBase64": true, "enableHex": true, "cacheSizeMb": 20, "maxRecordMb": 100}
        }
    """.trimIndent()

    fun defaults(): JSONObject = JSONObject(DEFAULTS_JSON)

    fun copyValue(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> JSONObject.NULL
        is JSONObject -> deepMerge(v, JSONObject())
        is JSONArray -> JSONArray(v.toString())
        else -> v
    }

    /** Deep merges [patch] into [base]: objects merge recursively, arrays and scalars replace. */
    fun deepMerge(base: JSONObject, patch: JSONObject): JSONObject {
        val out = JSONObject()
        val bk = base.keys()
        while (bk.hasNext()) {
            val k = bk.next()
            out.put(k, copyValue(base.opt(k)))
        }
        val pk = patch.keys()
        while (pk.hasNext()) {
            val k = pk.next()
            val pv = patch.opt(k)
            val bv = out.opt(k)
            if (pv is JSONObject && bv is JSONObject) {
                out.put(k, deepMerge(bv, pv))
            } else {
                out.put(k, copyValue(pv))
            }
        }
        return out
    }

    /** Defaults overlaid with stored/imported values; unknown keys are preserved. */
    fun normalize(raw: JSONObject?): JSONObject = deepMerge(defaults(), raw ?: JSONObject())

    /** Applies a patch (from UI toggles or MCP `extension_patch`) to a stored extension config. */
    fun patch(current: JSONObject?, patch: JSONObject): JSONObject = deepMerge(normalize(current), patch)

    /** True when a switch is on: booleans directly, object switches via `enable`/`enabled`. */
    fun isEnabled(norm: JSONObject, sw: Switch): Boolean = when (val v = norm.opt(sw.key)) {
        is Boolean -> v
        is JSONObject -> v.optBoolean("enable", false) || v.optBoolean("enabled", false)
        else -> false
    }

    fun isEnabled(norm: JSONObject, key: String): Boolean {
        val sw = SWITCHES.firstOrNull { it.key == key } ?: return norm.optBoolean(key, false)
        return isEnabled(norm, sw)
    }

    /** Catalog + current values for the extensions tab. */
    fun describe(ext: JSONObject?): Map<String, Any?> {
        val norm = normalize(ext)
        val switches = SWITCHES.map { sw ->
            mapOf(
                "key" to sw.key,
                "group" to sw.group,
                "title" to sw.title,
                "description" to sw.description,
                "supported" to sw.supported,
                "options" to sw.options,
                "value" to fromJsonValue(norm.opt(sw.key)),
                "enabled" to isEnabled(norm, sw),
            )
        }
        return mapOf(
            "groups" to GROUPS.map { mapOf("id" to it.id, "title" to it.title) },
            "switches" to switches,
            "values" to norm.toMap(),
            "supported" to SUPPORTED.toList(),
            "all" to norm.optBoolean("all", false),
        )
    }
}