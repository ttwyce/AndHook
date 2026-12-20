package com.andhook.app.core.hook

import com.andhook.app.core.jsQuote

/**
 * SimpleHook-compatible value syntax (DESIGN §3.2.2).
 * Converts one `resultValues` token into a Frida JS expression.
 */
object ValueSyntax {

    const val EMPTY_LIST_JS = "__ah_emptyList()"

    fun toJs(rawInput: String, typeHint: String = ""): String {
        val raw = rawInput.trim()
        val hint = normalizeHint(typeHint)

        if (raw == "null") return "null"
        if (raw == "empty") return "''"
        if (raw == "empty_list_string") return EMPTY_LIST_JS

        // String-typed targets: everything except null/empty is a literal string.
        if (hint == "String") {
            return jsQuote(unwrapStringSuffix(raw))
        }

        if (raw == "true" || raw == "false") return raw
        if (raw == "trues") return "'true'"
        if (raw == "falses") return "'false'"
        if (raw == "nulls") return "'null'"

        // Random string JSON: {"random":"chars","length":9,"key":"...","updateTime":60,"defaultValue":""}
        if (raw.startsWith("{") && raw.contains("\"random\"")) {
            val chars = jsonStringField(raw, "random") ?: "abcdefghijklmnopqrstuvwxyz0123456789"
            val length = (jsonIntField(raw, "length") ?: 8).coerceIn(1, 4096)
            val key = jsonStringField(raw, "key") ?: "default"
            val updateTime = jsonIntField(raw, "updateTime") ?: -1
            val def = jsonStringField(raw, "defaultValue") ?: ""
            return "__ah_randomString(${jsQuote(chars)}, $length, ${jsQuote(key)}, $updateTime, ${jsQuote(def)})"
        }

        if (raw.startsWith("{") || raw.startsWith("[")) {
            // JSON object/array literal (mode 10 / JSON args).
            return raw.replace("\n", " ")
        }

        // Numeric-looking string: 10086s -> '10086'
        if (Regex("^-?\\d+s$").matches(raw)) return jsQuote(raw.dropLast(1))

        // long: 42L -> 42
        if (Regex("^-?\\d+L$").matches(raw)) return raw.dropLast(1)
        // float / double: 3.14f / 3.14d
        if (Regex("^-?\\d+(\\.\\d+)?[fdFD]$").matches(raw)) return raw.dropLast(1)
        // byte: 7b
        if (Regex("^-?\\d+b$").matches(raw)) return raw.dropLast(1)
        // short: 12short
        if (Regex("^-?\\d+short$").matches(raw)) return raw.dropLast(5)
        // char: ac -> 'a'
        if (raw.length == 2 && raw[1] == 'c' && !raw[0].isDigit()) return jsQuote(raw[0].toString())

        if (Regex("^-?\\d+$").matches(raw)) {
            return when (hint) {
                "double" -> "$raw.0"
                "float" -> "$raw.0"
                "boolean" -> if (raw == "0") "false" else "true"
                else -> raw
            }
        }
        if (Regex("^-?\\d+\\.\\d+$").matches(raw)) {
            return if (hint == "long" || hint == "int") raw.substringBefore('.').ifEmpty { "0" } else raw
        }

        // Anything else is a plain string literal.
        return jsQuote(unwrapStringSuffix(raw))
    }

    private fun jsonStringField(raw: String, name: String): String? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(raw) ?: return null
        return m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\")
    }

    private fun jsonIntField(raw: String, name: String): Int? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(-?\\d+)").find(raw) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    private fun unwrapStringSuffix(raw: String): String {
        if (raw.length > 1 && raw.endsWith("s") && (Regex("^-?\\d+s$").matches(raw) ||
                raw == "trues" || raw == "falses" || raw == "nulls")) {
            return raw.dropLast(1)
        }
        return raw
    }

    private fun normalizeHint(hint: String): String = when (hint.trim()) {
        "java.lang.String", "String", "java.lang.CharSequence", "CharSequence", "String!" -> "String"
        "boolean", "Boolean" -> "boolean"
        "int", "Integer" -> "int"
        "long", "Long" -> "long"
        "float", "Float" -> "float"
        "double", "Double" -> "double"
        "byte", "Byte" -> "byte"
        "short", "Short" -> "short"
        "char", "Character", "Char" -> "char"
        else -> hint.trim()
    }

    /** Splits a value list on top-level commas, respecting quotes and brackets. Empty slots are kept. */
    fun splitTopLevel(raw: String, sep: Char = ','): List<String> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        var quote: Char? = null
        var escaped = false
        for (ch in raw) {
            if (escaped) {
                cur.append(ch)
                escaped = false
                continue
            }
            if (ch == '\\' && quote != null) {
                cur.append(ch)
                escaped = true
                continue
            }
            if (quote != null) {
                cur.append(ch)
                if (ch == quote) quote = null
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    quote = ch
                    cur.append(ch)
                }
                '{', '[', '(' -> {
                    depth++
                    cur.append(ch)
                }
                '}', ']', ')' -> {
                    depth = maxOf(0, depth - 1)
                    cur.append(ch)
                }
                sep -> if (depth == 0) {
                    out.add(cur.toString().trim())
                    cur.setLength(0)
                } else {
                    cur.append(ch)
                }
                else -> cur.append(ch)
            }
        }
        out.add(cur.toString().trim())
        return out
    }

    /** "java.lang.String,int,byte[]" -> ["java.lang.String", "int", "byte[]"]; "" -> []. */
    fun splitTypes(params: String): List<String> =
        if (params.isBlank()) emptyList() else params.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}