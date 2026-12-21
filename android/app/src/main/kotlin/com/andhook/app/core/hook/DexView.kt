package com.andhook.app.core.hook

/** Shared class-list payload builder for APK DEX and memory-dumped DEX views. */
object DexView {
    fun classesPayload(dex: DexParser.DexFile, queryRaw: String, limitRaw: Int): Map<String, Any?> {
        val query = queryRaw.trim().lowercase()
        val limit = limitRaw.coerceIn(1, 300)
        val filtered = if (query.isEmpty()) dex.classes else dex.classes.filter {
            it.javaName.lowercase().contains(query) || it.descriptor.lowercase().contains(query)
        }
        val page = filtered.take(limit)
        val classes = page.map { c ->
            mapOf(
                "descriptor" to c.descriptor,
                "javaName" to c.javaName,
                "simpleName" to c.simpleName,
                "packageName" to c.packageName,
                "superclass" to c.superclass,
                "accessFlags" to c.accessFlags,
                "isInterface" to c.isInterface,
                "methodCount" to c.methods.size,
                "fieldCount" to c.fields.size,
                "methods" to c.methods.map { m ->
                    mapOf(
                        "name" to m.name,
                        "descriptor" to m.descriptor,
                        "accessFlags" to m.accessFlags,
                        "static" to ((m.accessFlags and 0x8) != 0),
                        "hasCode" to m.hasCode,
                    )
                },
                "fields" to c.fields.map { f ->
                    mapOf(
                        "name" to f.name,
                        "descriptor" to f.descriptor,
                        "accessFlags" to f.accessFlags,
                        "static" to ((f.accessFlags and 0x8) != 0),
                    )
                },
            )
        }
        return mapOf(
            "totalClasses" to dex.classes.size,
            "totalMethods" to dex.methodCount,
            "matched" to filtered.size,
            "returned" to page.size,
            "truncated" to (filtered.size > page.size),
            "classes" to classes,
        )
    }
}
