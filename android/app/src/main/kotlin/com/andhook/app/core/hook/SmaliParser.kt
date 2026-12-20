package com.andhook.app.core.hook

import com.andhook.app.core.model.HookConfig

/**
 * Parses a smali method/field reference into a HookConfig (DESIGN §3.8 "Smali 转配置").
 *
 * Accepted inputs:
 *   Lme/a/B;->f(Ljava/lang/String;I)Z
 *   invoke-virtual {v0, v1}, Lme/a/B;->f(Ljava/lang/String;I)Z
 *   invoke-static {}, Lcom/x/Outer$Inner;-><init>()V
 *   Lcom/x/Outer;->INSTANCE:Lcom/x/Outer;
 */
object SmaliParser {

    private val methodRegex = Regex("L([^;]+);->([^\\s(:]+)\\(([^)]*)\\)(\\S+)")
    private val fieldRegex = Regex("L([^;]+);->([^\\s:()]+):(\\S+)")

    fun parse(text: String): HookConfig? {
        val src = text.trim()
        if (src.isEmpty()) return null

        val m = methodRegex.find(src)
        if (m != null) {
            val className = m.groupValues[1].replace('/', '.')
            val methodName = m.groupValues[2]
            val params = parseParams(m.groupValues[3])
            val ret = parseType(m.groupValues[4].trim())
            val cfg = HookConfig(
                className = className,
                methodName = methodName,
                params = params,
                enable = true,
                desc = "smali: $className->$methodName($params)${if (ret.isNotEmpty()) ":" + ret else ""}",
            )
            return cfg.normalized()
        }

        val f = fieldRegex.find(src)
        if (f != null) {
            val className = f.groupValues[1].replace('/', '.')
            val fieldName = f.groupValues[2]
            val fieldType = parseType(f.groupValues[3].trim())
            return HookConfig(
                mode = 3,
                className = className,
                fieldClassName = className,
                fieldName = fieldName,
                fieldType = fieldType,
                enable = true,
                desc = "smali field: $className->$fieldName:$fieldType",
            ).normalized()
        }
        return null
    }

    /** "Ljava/lang/String;I" -> "java.lang.String,int" */
    fun parseParams(desc: String): String {
        if (desc.isEmpty()) return ""
        val out = ArrayList<String>()
        var i = 0
        while (i < desc.length) {
            val start = i
            while (i < desc.length && desc[i] == '[') i++
            if (i >= desc.length) break
            if (desc[i] == 'L') {
                val end = desc.indexOf(';', i)
                if (end < 0) break
                i = end + 1
            } else {
                i++
            }
            val type = parseType(desc.substring(start, i))
            if (type.isNotEmpty()) out.add(type)
        }
        return out.joinToString(",")
    }

    /** Converts one smali type descriptor to a Java type name. */
    fun parseType(desc: String): String {
        val d = desc.trim()
        if (d.isEmpty()) return ""
        var dims = 0
        var i = 0
        while (i < d.length && d[i] == '[') {
            dims++
            i++
        }
        if (i >= d.length) return ""
        val rest = d.substring(i)
        val base: String = if (rest.startsWith("L") && rest.endsWith(";") && rest.length > 2) {
            rest.substring(1, rest.length - 1).replace('/', '.')
        } else {
            when (rest) {
                "V" -> "void"
                "Z" -> "boolean"
                "B" -> "byte"
                "S" -> "short"
                "C" -> "char"
                "I" -> "int"
                "J" -> "long"
                "F" -> "float"
                "D" -> "double"
                else -> return ""
            }
        }
        return base + "[]".repeat(dims)
    }
}