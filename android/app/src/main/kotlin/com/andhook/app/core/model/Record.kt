package com.andhook.app.core.model

import org.json.JSONObject

/** A recorded hook / extension / log event (DESIGN §3.7). Stored in SQLite by RecordSink. */
data class Record(
    var id: Long = 0,
    var pkg: String = "",
    var pid: Int = 0,
    var time: Long = 0,
    var type: String = "",
    var subType: String = "",
    var className: String = "",
    var methodName: String = "",
    var fieldName: String = "",
    var params: String = "",
    var result: String = "",
    var stack: String = "",
    var extra: String = "",
    var script: String = "",
    var marked: Boolean = false,
    var read: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("pkg", pkg)
        put("pid", pid)
        put("time", time)
        put("type", type)
        put("subType", subType)
        put("className", className)
        put("methodName", methodName)
        put("fieldName", fieldName)
        put("params", params)
        put("result", result)
        put("stack", stack)
        put("extra", extra)
        put("script", script)
        put("marked", marked)
        put("read", read)
    }

    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "pkg" to pkg, "pid" to pid, "time" to time, "type" to type,
        "subType" to subType, "className" to className, "methodName" to methodName,
        "fieldName" to fieldName, "params" to params, "result" to result,
        "stack" to stack, "extra" to extra, "script" to script,
        "marked" to marked, "read" to read,
    )
}