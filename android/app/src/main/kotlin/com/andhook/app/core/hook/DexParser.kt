package com.andhook.app.core.hook

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal pure-Kotlin DEX parser (DESIGN §3.8) — no external dexlib dependency.
 * Reads the header tables (strings, types, protos, fields, methods, class_defs) and
 * class_data_item to enumerate classes, fields and methods with JVM descriptors.
 * Annotations/code are intentionally ignored.
 */
object DexParser {

    class DexFormatException(message: String) : RuntimeException(message)

    data class DexMethod(val name: String, val descriptor: String, val accessFlags: Int, val methodIdx: Int = 0, val hasCode: Boolean = true)
    data class DexField(val name: String, val descriptor: String, val accessFlags: Int, val fieldIdx: Int = 0)

    data class DexClass(
        val descriptor: String,
        val superclass: String,
        val accessFlags: Int,
        val methods: List<DexMethod>,
        val fields: List<DexField>,
    ) {
        /** com.demo.Foo from Lcom/demo/Foo; */
        val javaName: String
            get() = descriptor.removePrefix("L").removeSuffix(";").replace('/', '.')

        val simpleName: String get() = javaName.substringAfterLast('.')
        val packageName: String get() = javaName.substringBeforeLast('.', "")
        val isInterface: Boolean get() = (accessFlags and 0x200) != 0
        val isAbstract: Boolean get() = (accessFlags and 0x400) != 0
    }

    data class DexFile(val classes: List<DexClass>, val methodCount: Int, val stringCount: Int) {
        fun findClass(name: String): DexClass? {
            val desc = normalizeDesc(name)
            return classes.firstOrNull { it.descriptor == desc }
        }
    }

    fun normalizeDesc(name: String): String {
        val t = name.trim()
        if (t.startsWith("L") && t.endsWith(";")) return t
        return "L" + t.replace('.', '/') + ";"
    }

    fun simpleDescriptor(desc: String): String = when {
        desc.length == 1 -> desc
        desc.startsWith("L") -> desc.removePrefix("L").removeSuffix(";").replace('/', '.')
        else -> desc
    }

    fun parse(bytes: ByteArray): DexFile {
        if (bytes.size < 112) throw DexFormatException("file too small (${bytes.size} bytes)")
        if (bytes[0] != 'd'.code.toByte() || bytes[1] != 'e'.code.toByte() || bytes[2] != 'x'.code.toByte() || bytes[3] != '\n'.code.toByte()) {
            throw DexFormatException("not a dex file (bad magic)")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val endian = buf.getInt(0x28)
        if (endian != 0x12345678) throw DexFormatException("unsupported endian tag: 0x${Integer.toHexString(endian)}")

        val stringIdsSize = buf.getInt(0x38)
        val stringIdsOff = buf.getInt(0x3C)
        val typeIdsSize = buf.getInt(0x40)
        val typeIdsOff = buf.getInt(0x44)
        val protoIdsSize = buf.getInt(0x48)
        val protoIdsOff = buf.getInt(0x4C)
        val fieldIdsSize = buf.getInt(0x50)
        val fieldIdsOff = buf.getInt(0x54)
        val methodIdsSize = buf.getInt(0x58)
        val methodIdsOff = buf.getInt(0x5C)
        val classDefsSize = buf.getInt(0x60)
        val classDefsOff = buf.getInt(0x64)

        val strings = Array(stringIdsSize) { i ->
            val dataOff = buf.getInt(stringIdsOff + i * 4)
            readString(bytes, dataOff)
        }
        val types = Array(typeIdsSize) { i ->
            val idx = buf.getInt(typeIdsOff + i * 4)
            strings.getOrElse(idx) { "?" }
        }
        val protos = Array(protoIdsSize) { i ->
            val base = protoIdsOff + i * 12
            val shortyIdx = buf.getInt(base)
            val returnTypeIdx = buf.getInt(base + 4)
            val parametersOff = buf.getInt(base + 8)
            val ret = types.getOrElse(returnTypeIdx) { "V" }
            val params = ArrayList<String>()
            if (parametersOff != 0) {
                val size = buf.getInt(parametersOff)
                if (size in 0..10000) {
                    for (p in 0 until size) {
                        val typeIdx = buf.getShort(parametersOff + 4 + p * 2).toInt() and 0xFFFF
                        params.add(types.getOrElse(typeIdx) { "?" })
                    }
                }
            }
            val shorty = strings.getOrElse(shortyIdx) { "" }
            "(" + params.joinToString("") + ")" + ret to shorty
        }
        val fieldIds = Array(fieldIdsSize) { i ->
            val base = fieldIdsOff + i * 8
            val typeIdx = buf.getShort(base + 2).toInt() and 0xFFFF
            val nameIdx = buf.getInt(base + 4)
            Triple(strings.getOrElse(nameIdx) { "?" }, types.getOrElse(typeIdx) { "?" }, i)
        }
        val methodIds = Array(methodIdsSize) { i ->
            val base = methodIdsOff + i * 8
            val protoIdx = buf.getShort(base + 2).toInt() and 0xFFFF
            val nameIdx = buf.getInt(base + 4)
            Triple(strings.getOrElse(nameIdx) { "?" }, protos.getOrElse(protoIdx) { "()V" to "" }.first, i)
        }

        val classes = ArrayList<DexClass>(classDefsSize)
        for (c in 0 until classDefsSize) {
            val base = classDefsOff + c * 32
            val classIdx = buf.getInt(base)
            val accessFlags = buf.getInt(base + 4)
            val superIdx = buf.getInt(base + 8)
            val classDataOff = buf.getInt(base + 24)
            val descriptor = types.getOrElse(classIdx) { "L?;" }
            val superDesc = if (superIdx in types.indices) {
                val s = types[superIdx]
                if (s == "Ljava/lang/Object;") "java.lang.Object" else simpleDescriptor(s)
            } else ""
            val methods = ArrayList<DexMethod>()
            val fields = ArrayList<DexField>()
            if (classDataOff != 0) {
                val cur = Cursor(buf, classDataOff)
                val staticFields = cur.uleb128()
                val instanceFields = cur.uleb128()
                val directMethods = cur.uleb128()
                val virtualMethods = cur.uleb128()
                var fieldIdx = 0
                repeat(staticFields + instanceFields) {
                    fieldIdx += cur.uleb128()
                    val flags = cur.uleb128()
                    val f = fieldIds.getOrNull(fieldIdx)
                    if (f != null) fields.add(DexField(f.first, f.second, flags, fieldIdx))
                }
                var methodIdx = 0
                repeat(directMethods + virtualMethods) {
                    methodIdx += cur.uleb128()
                    val flags = cur.uleb128()
                    val codeOff = cur.uleb128()
                    val m = methodIds.getOrNull(methodIdx)
                    if (m != null) methods.add(DexMethod(m.first, m.second, flags, methodIdx, codeOff != 0))
                }
            }
            classes.add(DexClass(descriptor, superDesc, accessFlags, methods, fields))
        }
        return DexFile(classes, methodIdsSize, stringIdsSize)
    }

    private class Cursor(private val buf: ByteBuffer, var pos: Int) {
        fun uleb128(): Int {
            var result = 0
            var shift = 0
            while (true) {
                if (pos >= buf.limit()) throw DexFormatException("truncated uleb128")
                val b = buf.get(pos).toInt() and 0xFF
                pos++
                result = result or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 35) throw DexFormatException("uleb128 too long")
            }
            return result
        }
    }

    /** Reads a NUL-terminated MUTF-8 string starting at [offset] after skipping its uleb128 utf16_size. */
    private fun readString(bytes: ByteArray, offset: Int): String {
        if (offset <= 0 || offset >= bytes.size) throw DexFormatException("bad string offset: $offset")
        var p = offset
        // skip uleb128
        var guard = 0
        while (p < bytes.size && (bytes[p].toInt() and 0x80) != 0 && guard < 6) { p++; guard++ }
        if (p < bytes.size) p++
        val start = p
        while (p < bytes.size && bytes[p].toInt() != 0) p++
        if (p <= start) return ""
        val out = StringBuilder(p - start)
        var i = start
        while (i < p) {
            val a = bytes[i].toInt() and 0xFF
            when {
                a < 0x80 -> { out.append(a.toChar()); i++ }
                (a and 0xE0) == 0xC0 && i + 1 < p -> {
                    val b = bytes[i + 1].toInt() and 0xFF
                    out.append((((a and 0x1F) shl 6) or (b and 0x3F)).toChar())
                    i += 2
                }
                (a and 0xF0) == 0xE0 && i + 2 < p -> {
                    val b = bytes[i + 1].toInt() and 0xFF
                    val c = bytes[i + 2].toInt() and 0xFF
                    out.append((((a and 0x0F) shl 12) or ((b and 0x3F) shl 6) or (c and 0x3F)).toChar())
                    i += 3
                }
                else -> { out.append('?'); i++ }
            }
        }
        return out.toString()
    }
}