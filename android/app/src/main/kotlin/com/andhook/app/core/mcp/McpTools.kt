package com.andhook.app.core.mcp

import com.andhook.app.core.model.HookConfig
import com.andhook.app.core.hook.JsGenerator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A tool-level failure that is reported to the MCP client as `{ok:false,error:{code,message,hint}}`. */
class ToolException(val code: String, message: String, val hint: String = "") : RuntimeException(message)

/**
 * MCP tool registry (DESIGN §5.3, ~53 tools over 9 domains). Every handler translates
 * MCP snake_case arguments into a HookFacade method call so UI and MCP share one code path.
 *
 * @param call invokes a HookFacade method (serial executor inside the facade)
 * @param info supplies MCP server info for `mcp_info` (avoids a cyclic reference to McpServer)
 * @param exportDir directory where `record_export` writes files
 */
class McpTools(
    private val call: (String, JSONObject) -> Any?,
    private val info: () -> Map<String, Any?>,
    private val exportDir: File? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Tool(
        val name: String,
        val title: String,
        val description: String,
        val schema: JSONObject,
        val handler: (JSONObject) -> Any?,
    )

    val tools: List<Tool> = buildList {
        // ---------------- A. status & lifecycle ----------------
        add(Tool("server_status", "服务状态", "服务/引擎版本、注入源连接状态、已注入应用与 MCP 版本", schema()) {
            call("getStatus", JSONObject())
        })
        add(Tool(
            "server_start", "启动注入源", "切换/启动注入源并连接（mode: external | embedded）",
            schema(props = {
                put("mode", str("注入源模式", enumValues = listOf("external", "embedded")))
                put("host", str("外部 frida-server 地址（默认 127.0.0.1）"))
                put("port", integer("外部 frida-server 端口（默认 8848）", 1, 65535))
            }),
        ) { a ->
            val patch = JSONObject()
            if (a.has("mode")) patch.put("mode", a.optString("mode"))
            if (a.has("host")) patch.put("host", a.optString("host"))
            if (a.has("port")) patch.put("port", a.optInt("port"))
            var settings: Map<*, *> = call("getSettings", JSONObject()) as Map<*, *>
            if (patch.length() > 0) {
                val res = call("setInjectMode", patch) as Map<*, *>
                @Suppress("UNCHECKED_CAST")
                settings = res["settings"] as? Map<*, *> ?: settings
            }
            val mode = settings["injectMode"] as? String ?: "external"
            val startArgs = JSONObject()
            if (a.has("host")) startArgs.put("host", a.optString("host"))
            if (a.has("port")) startArgs.put("port", a.optInt("port"))
            val started = if (mode == "embedded") call("startEmbedded", JSONObject()) else call("startServer", startArgs)
            mapOf("mode" to mode, "result" to started, "status" to call("getStatus", JSONObject()))
        })
        add(Tool("server_stop", "停止注入源", "断开与 frida-server 的连接并 detach 全部会话", schema()) {
            call("stopServer", JSONObject())
        })
        add(Tool("embedded_status", "内置服务器状态", "内置 frida-server 的状态/pid/端口/版本", schema()) {
            (call("serverStatus", JSONObject()) as Map<*, *>)["embedded"]
        })
        add(Tool("embedded_start", "启动内置服务器", "启动内置 frida-server（需要 su）", schema(props = {
            put("port", integer("监听端口（默认使用设置中的 embeddedPort）", 1, 65535))
        })) { a ->
            if (a.has("port")) {
                val s = JSONObject().put("embeddedPort", a.optInt("port"))
                call("setSettings", JSONObject().put("settings", s))
            }
            call("startEmbedded", JSONObject())
        })
        add(Tool("embedded_stop", "停止内置服务器", "停止内置 frida-server", schema()) {
            call("stopEmbedded", JSONObject())
        })
        add(Tool("device_info", "设备信息", "设备信息、Android 版本、ABI、是否 root、su 可用性", schema()) {
            call("deviceInfo", JSONObject())
        })

        // ---------------- B. apps ----------------
        add(Tool("app_list", "应用列表", "列出已安装应用（名称/包名/版本/配置状态/运行状态/pid）", schema(props = {
            put("query", str("按应用名或包名过滤"))
            put("onlyConfigured", bool("只返回已配置（有配置或已启用）的应用"))
            put("limit", integer("分页大小（默认 20，最大 100）", 1, 100))
            put("offset", integer("分页偏移（默认 0）", 0, 1_000_000))
        })) { a ->
            val query = a.optString("query", "").trim().lowercase()
            val onlyConfigured = a.optBoolean("onlyConfigured", false)
            @Suppress("UNCHECKED_CAST")
            val all = ((call(
                "appList",
                JSONObject()
                    .put("includeSystem", false)
                    .put("limit", 2000)
                    .put("includeIcons", false)
                    .put("configuredOnly", onlyConfigured),
            ) as Map<*, *>)["apps"] as? List<Map<String, Any?>>) ?: emptyList()
            val limit = a.optInt("limit", 20).coerceIn(1, 100)
            val offset = a.optInt("offset", 0).coerceAtLeast(0)
            val filtered = all.filter { app ->
                val okQuery = query.isEmpty() ||
                    (app["pkg"]?.toString() ?: "").lowercase().contains(query) ||
                    (app["label"]?.toString() ?: "").lowercase().contains(query)
                val okCfg = !onlyConfigured || app["configured"] == true || app["enabled"] == true
                okQuery && okCfg
            }
            val page = filtered.drop(offset).take(limit)
            mapOf(
                "items" to page, "total" to filtered.size, "limit" to limit, "offset" to offset,
                "hasMore" to (offset + page.size < filtered.size),
            )
        })
        add(Tool("app_get", "应用详情", "单个应用的 AppConfig + 运行状态 + 脚本列表", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("appGet", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("app_set_enabled", "应用总开关", "开启会触发 attach；关闭会 detach 并卸载脚本", schema(required = listOf("pkg", "enabled"), props = {
            put("pkg", str("应用包名")); put("enabled", bool("是否启用"))
        })) { a -> call("appSetEnabled", JSONObject().put("pkg", a.optString("pkg")).put("enabled", a.optBoolean("enabled"))) })
        add(Tool("app_set_auto_attach", "自动重挂开关", "目标进程启动/重启时是否自动 attach", schema(required = listOf("pkg", "enabled"), props = {
            put("pkg", str("应用包名")); put("enabled", bool("是否自动重挂"))
        })) { a -> call("appSetAutoAttach", JSONObject().put("pkg", a.optString("pkg")).put("autoAttach", a.optBoolean("enabled"))) })
        add(Tool("app_set_inject_timing", "注入时机设置", "设置自动重挂的延迟注入秒数与仅匹配的进程名（逗号分隔，支持 * 通配；留空恢复默认匹配）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
            put("delaySec", integer("检测到新进程后延迟多少秒自动注入（0=立即，最大 300；仅影响自动重挂）", 0, 300))
            put("processFilter", str("仅注入匹配的进程名，多个用逗号分隔，支持 * 通配，例如 com.foo:push,com.foo:*；留空=默认主进程/子进程匹配"))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("pkg"))
            if (a.has("delaySec")) args.put("delaySec", a.optInt("delaySec"))
            if (a.has("processFilter")) args.put("processFilter", a.optString("processFilter"))
            call("appSetInjectTiming", args)
        })
        add(Tool("app_attach", "立即注入", "立即 attach 到目标应用进程", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("appAttach", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("app_detach", "立即卸载", "立即 detach 目标应用的所有会话", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("appDetach", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("app_relaunch", "重启应用", "force-stop 后重新拉起目标应用（优先 root shell）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("appRelaunch", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("app_pid", "进程 PID", "当前主进程与子进程 PID 列表", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("appPid", JSONObject().put("pkg", a.optString("pkg"))) })

        // ---------------- C. script repository ----------------
        add(Tool("script_list", "脚本列表", "列出某应用的 Frida 脚本（含生成脚本状态）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("listScripts", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("script_get", "读取脚本", "读取脚本源码全文（name=__generated__.js 返回生成的脚本）", schema(required = listOf("pkg", "name"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名"))
        })) { a -> call("scriptGet", JSONObject().put("pkg", a.optString("pkg")).put("name", a.optString("name"))) })
        add(Tool("script_import", "导入脚本", "创建或更新脚本；已启用时自动热重载", schema(required = listOf("pkg", "name", "code"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名，如 bypass.js")); put("code", str("Frida JS 源码")); put("enabled", bool("是否启用（默认保持原状态）"))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("pkg")).put("name", a.optString("name")).put("code", a.optString("code"))
            if (a.has("enabled")) args.put("enabled", a.optBoolean("enabled"))
            call("scriptImport", args)
        })
        add(Tool("script_delete", "删除脚本", "删除脚本（危险操作，需要 confirm:true）", schema(required = listOf("pkg", "name"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名")); put("confirm", bool("确认删除"))
        })) { a ->
            requireConfirm(a, "script_delete")
            call("scriptDelete", JSONObject().put("pkg", a.optString("pkg")).put("name", a.optString("name")))
        })
        add(Tool("script_set_enabled", "启停脚本", "启用=装载，停用=卸载（不重启目标）", schema(required = listOf("pkg", "name", "enabled"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名")); put("enabled", bool("启用/停用"))
        })) { a ->
            call("setScriptEnabled", JSONObject().put("pkg", a.optString("pkg")).put("name", a.optString("name")).put("enabled", a.optBoolean("enabled")))
        })
        add(Tool("script_reload", "热重载脚本", "重新装载全部或单个脚本（不重启目标）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名（省略则全部重载）"))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("pkg"))
            if (a.has("name")) args.put("name", a.optString("name"))
            call("scriptReload", args)
        })
        add(Tool("script_check", "脚本语法预检", "静态检查 Frida JS 的括号匹配、字符串/模板/注释/正则闭合与错误位置", schema(required = listOf("code"), props = {
            put("code", str("Frida JS 源码"))
        })) { a -> call("scriptCheck", JSONObject().put("code", a.optString("code"))) })
        add(Tool("script_test_run", "一键试跑脚本", "在运行中的目标上临时加载当前代码（不保存），捕获 console/send/错误后自动卸载；未注入时会先尝试注入", schema(required = listOf("pkg", "code"), props = {
            put("pkg", str("应用包名")); put("code", str("Frida JS 源码")); put("name", str("显示用脚本名（可选）"))
            put("holdMs", integer("加载后捕获输出的毫秒数（默认 700，最大 3000）", 100, 3000))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("pkg")).put("code", a.optString("code"))
            if (a.has("name")) args.put("name", a.optString("name"))
            if (a.has("holdMs")) args.put("holdMs", a.optLong("holdMs"))
            call("scriptTestRun", args)
        })
        add(Tool("script_status", "脚本运行状态", "查询某应用全部或单个脚本的运行状态、加载 PID、最近错误与日志/记录计数", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("name", str("脚本名（省略则返回全部脚本状态）"))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("pkg"))
            if (a.has("name")) args.put("name", a.optString("name"))
            call("scriptStatus", args)
        })
        add(Tool("script_templates", "脚本模板", "内置模板（空脚本 / Java Hook / Native Hook / SSL Pinning）", schema()) {
            call("scriptTemplates", JSONObject())
        })

        // ---------------- D. hook configs ----------------
        add(Tool("hook_list", "Hook 列表", "列出某应用的 HookConfig", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("hookList", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("hook_get", "Hook 详情", "读取单条 HookConfig", schema(required = listOf("pkg", "id"), props = {
            put("pkg", str("应用包名")); put("id", str("Hook id"))
        })) { a -> call("hookGet", JSONObject().put("pkg", a.optString("pkg")).put("id", a.optString("id"))) })
        add(Tool("hook_add", "新增 Hook", "新增一条 HookConfig（返回 id）", schema(required = listOf("pkg", "config"), props = {
            put("pkg", str("应用包名")); put("config", obj("HookConfig 字段：mode,className,methodName,params,fieldName,fieldClassName,resultValues,hookPoint,returnClassName,fieldType,desc,enable"))
        })) { a ->
            call("hookAdd", JSONObject().put("pkg", a.optString("pkg")).put("hook", a.optJSONObject("config") ?: JSONObject()))
        })
        add(Tool("hook_update", "更新 Hook", "更新一条 HookConfig（只改传入字段）", schema(required = listOf("pkg", "id", "config"), props = {
            put("pkg", str("应用包名")); put("id", str("Hook id")); put("config", obj("要更新的 HookConfig 字段"))
        })) { a ->
            call("hookUpdate", JSONObject().put("pkg", a.optString("pkg")).put("id", a.optString("id")).put("hook", a.optJSONObject("config") ?: JSONObject()))
        })
        add(Tool("hook_delete", "删除 Hook", "删除一条 HookConfig", schema(required = listOf("pkg", "id"), props = {
            put("pkg", str("应用包名")); put("id", str("Hook id"))
        })) { a -> call("hookDelete", JSONObject().put("pkg", a.optString("pkg")).put("id", a.optString("id"))) })
        add(Tool("hook_toggle", "启停 Hook", "单条 HookConfig 开关", schema(required = listOf("pkg", "id", "enabled"), props = {
            put("pkg", str("应用包名")); put("id", str("Hook id")); put("enabled", bool("启用/停用"))
        })) { a ->
            call("hookToggle", JSONObject().put("pkg", a.optString("pkg")).put("id", a.optString("id")).put("enable", a.optBoolean("enabled")))
        })
        add(Tool("hook_export_js", "导出 Frida JS", "生成 HookConfig 对应的 Frida JS 源码（单条或全部）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("id", str("只导出某条 Hook")); put("all", bool("导出全部（默认 true）"))
        })) { a ->
            val id = a.optString("id", "")
            if (id.isNotBlank() && !a.optBoolean("all", false)) {
                val one = call("hookGet", JSONObject().put("pkg", a.optString("pkg")).put("id", id)) as Map<*, *>
                val hookMap = one["hook"] as Map<*, *>
                val hookObj = JSONObject()
                for ((k, v) in hookMap) hookObj.put(k.toString(), v ?: JSONObject.NULL)
                val cfg = HookConfig.fromJson(hookObj)
                val code = JsGenerator.generate(listOf(cfg))
                mapOf("ok" to true, "pkg" to a.optString("pkg"), "code" to code, "length" to code.length, "hookCount" to 1)
            } else {
                call("hookExportJs", JSONObject().put("pkg", a.optString("pkg")))
            }
        })

        // ---------------- E. extensions ----------------
        add(Tool("extension_get", "扩展配置", "读取某应用的 ExtensionConfig 及目录元数据", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("extensionGet", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("extension_patch", "更新扩展配置", "部分更新 ExtensionConfig（只改传入字段，深度合并）", schema(required = listOf("pkg", "patch"), props = {
            put("pkg", str("应用包名")); put("patch", obj("要合并的扩展字段，如 {\"all\":true,\"base64\":true}"))
        })) { a ->
            call("extensionPatch", JSONObject().put("pkg", a.optString("pkg")).put("patch", a.optJSONObject("patch") ?: JSONObject()))
        })
        add(Tool("extension_options", "扩展选项元数据", "扩展配置项元数据（key/group/标题/说明/是否已实现/默认值）", schema()) {
            call("extensionOptions", JSONObject())
        })

        // ---------------- F. records & logs ----------------
        add(Tool("record_list", "记录列表", "记录摘要列表（不含大字段）", schema(props = {
            put("pkg", str("应用包名")); put("type", str("记录类型，如 LOG/HOOK/EXT_ALGO")); put("keyword", str("关键字"))
            put("script", str("脚本名")); put("since", integer("起始时间戳(ms)", 0, Long.MAX_VALUE))
            put("beforeId", integer("游标：只返回 id 小于该值的记录", 0, Long.MAX_VALUE))
            put("afterId", integer("游标：只返回 id 大于该值的记录", 0, Long.MAX_VALUE))
            put("limit", integer("每页数量（默认 20，最大 100）", 1, 100))
        })) { a ->
            val args = clampLimit(a, 20, 100)
            if (a.has("afterId") && !a.has("beforeId")) {
                args.remove("afterId")
                val v = a.optLong("afterId", 0L)
                if (v > 0) args.put("minId", v)
            }
            call("recordList", args)
        })
        add(Tool("record_get", "记录详情", "单条记录详情（参数/结果/栈/extra）", schema(required = listOf("id"), props = {
            put("id", integer("记录 id", 1, Long.MAX_VALUE))
        })) { a -> call("recordGet", JSONObject().put("id", a.optLong("id"))).let { it ?: throw ToolException("NOT_FOUND", "record not found") } })
        add(Tool("record_stats", "记录统计", "记录计数（按包/按类型）", schema(props = {
            put("pkg", str("应用包名（可选）"))
        })) { a ->
            val args = JSONObject()
            if (a.has("pkg")) args.put("pkg", a.optString("pkg"))
            call("recordStats", args)
        })
        add(Tool("record_set_state", "批量标记记录", "批量设置记录的 read / marked 状态", schema(required = listOf("ids", "field", "value"), props = {
            put("ids", arr("记录 id 数组", "integer")); put("field", str("字段：read 或 marked", enumValues = listOf("read", "marked"))); put("value", bool("布尔值"))
        })) { a ->
            val field = a.optString("field")
            if (field != "read" && field != "marked") throw ToolException("INVALID_ARGUMENT", "field 必须是 read 或 marked")
            call("recordSetState", JSONObject().put("ids", a.optJSONArray("ids") ?: JSONArray()).put(field, a.optBoolean("value")))
        })
        add(Tool("record_delete", "删除记录", "按 id 或条件有界删除记录（单次最多 500 条）", schema(props = {
            put("ids", arr("要删除的记录 id 数组", "integer")); put("pkg", str("应用包名")); put("type", str("记录类型"))
            put("beforeId", integer("只删除 id 小于该值的记录", 0, Long.MAX_VALUE)); put("maxAffected", integer("最大影响条数（默认 500，上限 500）", 1, 500))
        })) { a ->
            val ids = a.optJSONArray("ids")
            val maxAffected = a.optInt("maxAffected", 500).coerceIn(1, 500)
            if (ids != null && ids.length() > 0) {
                if (ids.length() > 500) throw ToolException("TOO_MANY_AFFECTED", "ids 数量 ${ids.length()} 超过 500 上限", "请分批删除")
                call("recordDelete", JSONObject().put("ids", ids))
            } else {
                val countArgs = JSONObject()
                if (a.has("pkg")) countArgs.put("pkg", a.optString("pkg"))
                if (a.has("type")) countArgs.put("type", a.optString("type"))
                if (a.has("beforeId")) countArgs.put("beforeId", a.optLong("beforeId"))
                countArgs.put("limit", 501)
                @Suppress("UNCHECKED_CAST")
                val listed = call("recordList", countArgs) as Map<*, *>
                val total = (listed["total"] as? Number)?.toInt() ?: 0
                if (total > maxAffected) {
                    throw ToolException("TOO_MANY_AFFECTED", "匹配 $total 条记录，超过 maxAffected=$maxAffected", "请缩小范围（pkg/type/beforeId）或分批删除")
                }
                val del = JSONObject()
                if (a.has("pkg")) del.put("pkg", a.optString("pkg"))
                if (a.has("type")) del.put("type", a.optString("type"))
                if (a.has("beforeId")) del.put("before", a.optLong("beforeId"))
                call("recordDelete", del)
            }
        })
        add(Tool("record_clear", "清空记录", "清空记录（危险操作，需要 confirm:true）", schema(props = {
            put("pkg", str("应用包名（省略则清空全部）")); put("confirm", bool("确认清空"))
        })) { a ->
            requireConfirm(a, "record_clear")
            val args = JSONObject()
            if (a.has("pkg")) args.put("pkg", a.optString("pkg"))
            call("recordClear", args)
        })
        add(Tool("log_list", "日志列表", "会话/脚本/引擎日志，支持按会话、脚本、来源、级别与关键字筛选（最新在前）", schema(props = {
            put("pkg", str("应用包名")); put("sessionId", integer("会话日志 ID（0 = 未关联会话的历史日志）", 0, Long.MAX_VALUE))
            put("script", str("脚本名")); put("source", str("来源", enumValues = listOf("session", "script", "engine")))
            put("level", str("级别", enumValues = listOf("debug", "info", "warn", "error", "fatal")))
            put("keyword", str("关键字（匹配消息/脚本/extra）")); put("since", integer("起始时间戳(ms)", 0, Long.MAX_VALUE))
            put("beforeId", integer("游标：只返回 id 小于该值的日志", 0, Long.MAX_VALUE)); put("limit", integer("每页数量（默认 20，最大 100）", 1, 100))
        })) { a -> call("logList", clampLimit(a, 20, 100)) })
        add(Tool("log_sessions", "会话日志列表", "某个应用的注入会话列表：PID、进程名、起止时间、结束类型/原因、脚本和各级日志数量", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("limit", integer("最多返回会话数（默认 50，最大 500）", 1, 500))
        })) { a -> call("logSessions", clampLimit(a, 50, 500)) })
        add(Tool("log_export", "导出日志", "导出会话或筛选后的应用日志，返回 TXT 或 JSONL 文本（不打开系统分享面板）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("sessionId", integer("会话日志 ID（省略则整个应用）", 0, Long.MAX_VALUE))
            put("script", str("脚本名")); put("source", str("来源", enumValues = listOf("session", "script", "engine")))
            put("level", str("级别", enumValues = listOf("debug", "info", "warn", "error", "fatal")))
            put("keyword", str("关键字")); put("format", str("导出格式", enumValues = listOf("txt", "jsonl")))
        })) { a ->
            val args = clampLimit(a, 50, 500).put("share", false)
            call("logExport", args)
        })
        add(Tool("log_delete", "删除日志", "按应用/会话/筛选条件删除日志（危险操作，需要 confirm:true；不影响 CRASH/EXIT 记录）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名")); put("sessionId", integer("只删除该会话的日志（省略则按其他筛选）", 0, Long.MAX_VALUE))
            put("script", str("脚本名")); put("source", str("来源", enumValues = listOf("session", "script", "engine")))
            put("level", str("级别", enumValues = listOf("debug", "info", "warn", "error", "fatal")))
            put("keyword", str("关键字")); put("beforeId", integer("只删除 id 小于该值的日志", 0, Long.MAX_VALUE))
            put("ids", arr("指定日志 ID 列表", "integer")); put("confirm", bool("确认删除"))
        })) { a ->
            requireConfirm(a, "log_delete")
            call("logDelete", JSONObject(a.toString()))
        })
        add(Tool("log_session_delete", "删除历史会话", "删除已结束会话及其日志（危险操作，需要 confirm:true；不影响 CRASH/EXIT 记录）", schema(required = listOf("pkg", "sessionId", "confirm"), props = {
            put("pkg", str("应用包名")); put("sessionId", integer("已结束的会话日志 ID", 1, Long.MAX_VALUE)); put("confirm", bool("确认删除"))
        })) { a ->
            requireConfirm(a, "log_session_delete")
            call("logSessionDelete", JSONObject(a.toString()))
        })

        // ---------------- G. network capture ----------------
        add(Tool("net_capture_start", "开始抓包", "为指定应用启用内置网络 Hook 采集器（okhttp/HttpURLConnection/URL）", schema(required = listOf("pkg"), props = {
            put("pkg", str("应用包名"))
        })) { a -> call("netCaptureStart", JSONObject().put("pkg", a.optString("pkg"))) })
        add(Tool("net_capture_stop", "停止抓包", "停止指定应用（或全部）的网络 Hook 采集器", schema(props = {
            put("pkg", str("应用包名（省略则停止全部）"))
        })) { a ->
            val pkg = a.optString("pkg", "")
            if (pkg.isNotBlank()) {
                call("netCaptureStop", JSONObject().put("pkg", pkg))
            } else {
                @Suppress("UNCHECKED_CAST")
                val st = call("netCaptureStatus", JSONObject()) as Map<*, *>
                val pkgs = (st["packages"] as? List<*>)?.map { it.toString() } ?: emptyList()
                val stopped = pkgs.map { p -> runCatching { call("netCaptureStop", JSONObject().put("pkg", p)) }.isSuccess }
                mapOf("ok" to true, "stopped" to pkgs, "results" to stopped)
            }
        })
        add(Tool("net_list", "抓包列表", "网络流量列表（sessionId 即应用包名；afterId 游标分页）", schema(required = listOf("sessionId"), props = {
            put("sessionId", str("会话 id（应用包名）")); put("afterId", integer("游标：只返回 id 大于该值的流量", 0, Long.MAX_VALUE))
            put("limit", integer("每页数量（默认 20，最大 100）", 1, 100))
        })) { a ->
            val args = JSONObject().put("pkg", a.optString("sessionId")).put("limit", a.optInt("limit", 20).coerceIn(1, 100))
            if (a.has("afterId")) args.put("afterId", a.optLong("afterId"))
            call("netList", args)
        })
        add(Tool("net_body", "抓包正文", "按 offset/length 分块读取流量正文", schema(required = listOf("id"), props = {
            put("sessionId", str("会话 id（应用包名，可选）")); put("id", integer("流量 id", 1, Long.MAX_VALUE))
            put("part", str("分块序号（可选，兼容字段）")); put("offset", integer("起始偏移", 0, Long.MAX_VALUE)); put("length", integer("读取长度（默认到结尾）", 0, 1_000_000))
        })) { a ->
            val args = JSONObject().put("id", a.optLong("id"))
            if (a.has("offset")) args.put("offset", a.optInt("offset"))
            if (a.has("length")) args.put("length", a.optInt("length"))
            call("netBody", args)
        })

        // ---------------- H. config & export ----------------
        add(Tool("config_export", "导出配置", "导出 JSON 配置（单包或全部）", schema(props = {
            put("pkg", str("应用包名（省略则导出设置与全部应用配置）"))
        })) { a ->
            val args = JSONObject()
            if (a.has("pkg")) args.put("pkg", a.optString("pkg"))
            call("configExport", args)
        })
        add(Tool("config_import", "导入配置", "导入 JSON 配置（mode=replace 为危险操作，需要 confirm:true）", schema(required = listOf("json"), props = {
            put("json", str("配置 JSON 字符串（config_export 的产物）")); put("mode", str("merge 或 replace", enumValues = listOf("merge", "replace"))); put("confirm", bool("replace 模式必须为 true"))
        })) { a ->
            val mode = if (a.optString("mode", "merge") == "replace") "replace" else "merge"
            if (mode == "replace") requireConfirm(a, "config_import(replace)")
            val json = a.optString("json")
            val parsed = try { JSONObject(json) } catch (t: Throwable) { throw ToolException("INVALID_ARGUMENT", "json 字段不是合法 JSON") }
            call("configImport", JSONObject().put("data", parsed).put("mode", mode))
        })
        add(Tool("record_export", "导出记录", "按格式导出记录到文件，返回文件路径", schema(props = {
            put("pkg", str("应用包名")); put("format", str("json 或 jsonl", enumValues = listOf("json", "jsonl"))); put("limit", integer("导出条数上限（默认 500，最大 5000）", 1, 5000))
        })) { a ->
            val format = if (a.optString("format", "json") == "jsonl") "jsonl" else "json"
            val args = JSONObject().put("format", format)
            if (a.has("pkg")) args.put("pkg", a.optString("pkg"))
            if (a.has("limit")) args.put("limit", a.optInt("limit"))
            val res = call("recordExport", args) as Map<*, *>
            val content = res["content"]?.toString() ?: ""
            val dir = exportDir ?: throw ToolException("INTERNAL", "export directory not configured")
            dir.mkdirs()
            val file = File(dir, "records_${clock()}.$format")
            file.writeText(content)
            mapOf("path" to file.absolutePath, "format" to format, "bytes" to file.length(), "exported" to (res["count"] ?: -1))
        })
        add(Tool("mcp_info", "MCP 信息", "MCP 版本、token 指纹（不返回明文）、端口、工具计数", schema()) {
            info()
        })

        // ---------------- I. diagnostics ----------------
        add(Tool("diag_run", "运行诊断", "诊断 server / su / frida_version / conflicts", schema(required = listOf("check"), props = {
            put("check", str("诊断项", enumValues = listOf("server", "su", "frida_version", "conflicts")))
        })) { a -> call("diagRun", JSONObject().put("check", a.optString("check"))) })
    }

    private val byName: Map<String, Tool> = tools.associateBy { it.name }

    fun find(name: String): Tool? = byName[name]

    /** JSON Schema list for `tools/list`. */
    fun listJson(): JSONArray = JSONArray().also { arr ->
        for (t in tools) {
            arr.put(JSONObject().apply {
                put("name", t.name)
                put("title", t.title)
                put("description", t.description)
                put("inputSchema", t.schema)
            })
        }
    }

    fun count(): Int = tools.size

    /** Runs a tool: validates arguments, calls the handler and wraps the result in the facade envelope. */
    fun invoke(name: String, args: JSONObject): JSONObject {
        val tool = byName[name] ?: throw ToolException("UNKNOWN_TOOL", "unknown tool: $name")
        validate(tool.schema, args)
        val data = tool.handler(args)
        return JSONObject().apply {
            put("ok", true)
            put("data", if (data == null) JSONObject.NULL else toJsonValue(data))
        }
    }

    // ---- schema helpers ----------------------------------------------------------

    private fun schema(
        required: List<String> = emptyList(),
        props: JSONObject.() -> Unit = {},
    ): JSONObject = JSONObject().apply {
        put("type", "object")
        put("properties", JSONObject().apply(props))
        if (required.isNotEmpty()) put("required", JSONArray(required))
        put("additionalProperties", true)
    }

    private fun str(desc: String, enumValues: List<String>? = null): JSONObject = JSONObject().apply {
        put("type", "string"); put("description", desc)
        if (enumValues != null) put("enum", JSONArray(enumValues))
    }

    private fun bool(desc: String): JSONObject = JSONObject().put("type", "boolean").put("description", desc)

    private fun integer(desc: String, min: Long, max: Long): JSONObject = JSONObject().apply {
        put("type", "integer"); put("description", desc); put("minimum", min); put("maximum", max)
    }

    private fun arr(desc: String, itemType: String): JSONObject = JSONObject().apply {
        put("type", "array"); put("description", desc)
        put("items", JSONObject().put("type", itemType))
    }

    private fun obj(desc: String): JSONObject = JSONObject().put("type", "object").put("description", desc)

    // ---- validation --------------------------------------------------------------

    fun validate(schema: JSONObject, args: JSONObject) {
        val required = schema.optJSONArray("required") ?: JSONArray()
        for (i in 0 until required.length()) {
            val key = required.optString(i)
            if (!args.has(key) || args.isNull(key)) {
                throw ToolException("INVALID_ARGUMENT", "缺少必填参数: $key", "请参考 tools/list 中该工具的 inputSchema")
            }
        }
        val props = schema.optJSONObject("properties") ?: return
        val keys = args.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val def = props.optJSONObject(k) ?: continue
            val v = args.opt(k)
            if (v == null || v == JSONObject.NULL) continue
            when (def.optString("type")) {
                "string" -> if (v !is String) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是字符串")
                "boolean" -> if (v !is Boolean) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是布尔值")
                "integer" -> {
                    val n = when (v) { is Int -> v.toLong(); is Long -> v; is Number -> v.toLong(); else -> throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是整数") }
                    if (def.has("minimum") && n < def.optLong("minimum")) throw ToolException("INVALID_ARGUMENT", "参数 $k 不能小于 ${def.optLong("minimum")}")
                    if (def.has("maximum") && n > def.optLong("maximum")) throw ToolException("INVALID_ARGUMENT", "参数 $k 不能大于 ${def.optLong("maximum")}")
                }
                "number" -> if (v !is Number) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是数字")
                "array" -> if (v !is JSONArray) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是数组")
                "object" -> if (v !is JSONObject) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是对象")
            }
            val en = def.optJSONArray("enum")
            if (en != null && v is String) {
                var ok = false
                for (i in 0 until en.length()) if (en.optString(i) == v) ok = true
                if (!ok) throw ToolException("INVALID_ARGUMENT", "参数 $k 必须是 ${((0 until en.length()).map { en.optString(it) }).joinToString(" | ")} 之一")
            }
        }
    }

    private fun clampLimit(a: JSONObject, default: Int, max: Int): JSONObject {
        val copy = JSONObject(a.toString())
        copy.put("limit", a.optInt("limit", default).coerceIn(1, max))
        return copy
    }

    private fun requireConfirm(a: JSONObject, tool: String) {
        if (!a.optBoolean("confirm", false)) {
            throw ToolException("CONFIRM_REQUIRED", "危险操作需要 confirm:true", "调用 $tool 时显式传入 confirm:true 以确认")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun toJsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is JSONObject, is JSONArray -> v
        is Map<*, *> -> JSONObject().also { o ->
            for ((k, value) in v) o.put(k.toString(), toJsonValue(value))
        }
        is List<*> -> JSONArray().also { arr -> for (e in v) arr.put(toJsonValue(e)) }
        is Array<*> -> JSONArray().also { arr -> for (e in v) arr.put(toJsonValue(e)) }
        is Number, is Boolean, is String -> v
        else -> v.toString()
    }
}