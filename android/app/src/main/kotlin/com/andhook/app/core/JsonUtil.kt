package com.andhook.app.core

import org.json.JSONArray
import org.json.JSONObject

/** Exception surfaced to Dart (PlatformException) and MCP (`error.code`). */
class CoreException(val code: String, override val message: String, val hint: String = "") : RuntimeException(message)

fun JSONObject.str(key: String, def: String = ""): String {
    val v = opt(key)
    return when (v) {
        null, JSONObject.NULL -> def
        is String -> v
        else -> v.toString()
    }
}

fun JSONObject.int(key: String, def: Int = 0): Int {
    val v = opt(key)
    return when (v) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: def
        is Boolean -> if (v) 1 else 0
        else -> def
    }
}

fun JSONObject.long(key: String, def: Long = 0L): Long {
    val v = opt(key)
    return when (v) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: def
        else -> def
    }
}

fun JSONObject.bool(key: String, def: Boolean = false): Boolean {
    val v = opt(key)
    return when (v) {
        is Boolean -> v
        is String -> v == "true"
        is Number -> v.toInt() != 0
        else -> def
    }
}

fun JSONObject.obj(key: String): JSONObject? = opt(key) as? JSONObject

fun JSONObject.arr(key: String): JSONArray? = opt(key) as? JSONArray

fun JSONObject.strList(key: String): List<String> {
    val a = arr(key) ?: return emptyList()
    val out = ArrayList<String>(a.length())
    for (i in 0 until a.length()) out.add(a.opt(i)?.toString() ?: "")
    return out
}

fun JSONObject.intList(key: String): List<Int> {
    val a = arr(key) ?: return emptyList()
    val out = ArrayList<Int>(a.length())
    for (i in 0 until a.length()) {
        val v = a.opt(i)
        when (v) {
            is Number -> out.add(v.toInt())
            is String -> v.toIntOrNull()?.let { out.add(it) }
        }
    }
    return out
}

/** Recursively converts a JSONObject to a Map/List/scalar tree for MethodChannel. */
fun JSONObject.toMap(): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val it = keys()
    while (it.hasNext()) {
        val k = it.next()
        out[k] = fromJsonValue(opt(k))
    }
    return out
}

/**
 * Recursively converts arbitrary values into types supported by Flutter's StandardMessageCodec
 * (Map<String, Any?>, List, String, Boolean, Int/Long/Double, byte[]). In particular org.json
 * objects/arrays are NOT supported and would crash the main-thread reply encoder.
 */
fun toChannelValue(v: Any?): Any? = when (v) {
    null, JSONObject.NULL -> null
    is JSONObject -> {
        val out = LinkedHashMap<String, Any?>()
        val it = v.keys()
        while (it.hasNext()) {
            val k = it.next()
            out[k] = toChannelValue(v.opt(k))
        }
        out
    }
    is JSONArray -> {
        val out = ArrayList<Any?>(v.length())
        for (i in 0 until v.length()) out.add(toChannelValue(v.opt(i)))
        out
    }
    is Map<*, *> -> {
        val out = LinkedHashMap<String, Any?>()
        for ((k, value) in v) out[k.toString()] = toChannelValue(value)
        out
    }
    is Iterable<*> -> v.map { toChannelValue(it) }
    is Boolean, is Int, is Long, is Double, is Float, is String -> v
    is Number -> v.toDouble()
    is ByteArray -> v
    else -> v.toString()
}

fun JSONArray.toList(): List<Any?> {
    val out = ArrayList<Any?>(length())
    for (i in 0 until length()) out.add(fromJsonValue(opt(i)))
    return out
}

fun fromJsonValue(v: Any?): Any? = when (v) {
    null, JSONObject.NULL -> null
    is JSONObject -> v.toMap()
    is JSONArray -> v.toList()
    else -> v
}

/** Converts Map/List/scalar trees (from MethodChannel args) into JSON types. */
fun toJsonValue(v: Any?): Any = when (v) {
    null -> JSONObject.NULL
    is JSONObject, is JSONArray -> v
    is Map<*, *> -> {
        val o = JSONObject()
        for ((k, value) in v) o.put(k.toString(), toJsonValue(value))
        o
    }
    is List<*> -> {
        val a = JSONArray()
        for (item in v) a.put(toJsonValue(item))
        a
    }
    is Boolean, is Int, is Long, is Double, is Float, is String -> v
    is Number -> v.toLong()
    else -> v.toString()
}

@Suppress("UNCHECKED_CAST")
fun toJsonObject(map: Map<String, Any?>?): JSONObject =
    (toJsonValue(map ?: emptyMap<String, Any?>()) as JSONObject)

fun jsonObjectOf(vararg pairs: Pair<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((k, v) in pairs) o.put(k, toJsonValue(v))
    return o
}

fun JSONObject.putDeep(key: String, value: Any?): JSONObject {
    put(key, toJsonValue(value))
    return this
}

/** Escapes a string as a JS single-quoted literal (used by JS generators). */
fun jsQuote(s: String): String {
    val sb = StringBuilder("'")
    for (ch in s) {
        when (ch) {
            '\\' -> sb.append("\\\\")
            '\'' -> sb.append("\\'")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            '\u2028' -> sb.append("\\u2028")
            '\u2029' -> sb.append("\\u2029")
            else -> if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
        }
    }
    return sb.append("'").toString()
}