package com.andhook.app.core.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DexParserTest {

    /** Builds a tiny but structurally valid DEX with two classes (Test + Helper). */
    private fun buildDex(): ByteArray {
        val strings = listOf(
            "Lcom/demo/Test;", "Ljava/lang/Object;", "V", "add", "VII", "I", "count", "Lcom/demo/Helper;",
        )
        val types = listOf(0, 1, 2, 5, 7) // indices into strings
        val out = ByteArrayOutputStream()
        fun u32(v: Int) { out.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())) }
        fun u16(v: Int) { out.write(byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())) }
        fun u8(v: Int) { out.write(v and 0xFF) }
        fun uleb(v: Int) { var x = v; while (true) { if (x and 0x7F.inv() == 0) { u8(x); break }; u8((x and 0x7F) or 0x80); x = x ushr 7 } }

        // header placeholder
        val bytes = ByteArrayOutputStream()
        repeat(112) { bytes.write(0) }

        // 1) string_data
        val stringDataOff = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            stringDataOff[i] = bytes.size()
            val b = ByteArrayOutputStream(); var x = s.length
            while (true) { if (x and 0x7F.inv() == 0) { b.write(x); break }; b.write((x and 0x7F) or 0x80); x = x ushr 7 }
            b.write(s.toByteArray(Charsets.UTF_8)); b.write(0)
            bytes.write(b.toByteArray())
        }
        while (bytes.size() % 4 != 0) bytes.write(0)

        // 2) type_list for proto1 params [I, I]
        val typeListOff = bytes.size()
        run { val t = ByteArrayOutputStream(); t.write(byteArrayOf(2, 0, 0, 0, 3, 0, 3, 0)); bytes.write(t.toByteArray()) }
        while (bytes.size() % 4 != 0) bytes.write(0)

        // 3) string_ids
        val stringIdsOff = bytes.size()
        for (off in stringDataOff) { bytes.write(byteArrayOf(off.toByte(), (off ushr 8).toByte(), (off ushr 16).toByte(), (off ushr 24).toByte())) }

        // 4) type_ids
        val typeIdsOff = bytes.size()
        for (s in types) { bytes.write(byteArrayOf(s.toByte(), 0, 0, 0)) }

        // 5) proto_ids
        val protoIdsOff = bytes.size()
        fun u32b(v: Int) { bytes.write(byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())) }
        // proto0: shorty 2, return 2, params 0
        u32b(2); u32b(2); u32b(0)
        // proto1: shorty 4, return 2, params typeListOff
        u32b(4); u32b(2); u32b(typeListOff)

        // 6) field_ids: [class 0, type 3, name 6]
        val fieldIdsOff = bytes.size()
        bytes.write(byteArrayOf(0, 0, 3, 0)); u32b(6)

        // 7) method_ids
        val methodIdsOff = bytes.size()
        fun method(cls: Int, proto: Int, name: Int) {
            bytes.write(byteArrayOf(cls.toByte(), 0, proto.toByte(), 0)); u32b(name)
        }
        method(0, 0, 3) // 0: Test.add()V
        method(0, 1, 3) // 1: Test.add(II)V
        method(0, 0, 6) // 2: Test.count()V
        method(4, 0, 3) // 3: Helper.add()V

        // 8) class_data (for Test)
        val classDataOff = bytes.size()
        run {
            val d = ByteArrayOutputStream()
            fun u(v: Int) { var x = v; while (true) { if (x and 0x7F.inv() == 0) { d.write(x); break }; d.write((x and 0x7F) or 0x80); x = x ushr 7 } }
            u(0); u(1); u(1); u(1) // static, instance, direct, virtual
            u(0); u(0x1)            // field diff 0 (count), flags public
            u(0); u(0x9); u(0)      // method diff 0 (add()V), flags public static, code_off 0
            u(1); u(0x1); u(0)      // method diff 1 -> idx 1 (add(II)V), flags public
            bytes.write(d.toByteArray())
        }
        while (bytes.size() % 4 != 0) bytes.write(0)

        // 9) class_defs
        val classDefsOff = bytes.size()
        fun classDef(cls: Int, superIdx: Int, dataOff: Int) {
            u32b(cls); u32b(0x1); u32b(superIdx); u32b(0); u32b(0xFFFFFFFF.toInt()); u32b(0); u32b(dataOff); u32b(0)
        }
        classDef(0, 1, classDataOff)
        classDef(4, 1, 0)

        val raw = bytes.toByteArray()
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        // header
        raw[0] = 'd'.code.toByte(); raw[1] = 'e'.code.toByte(); raw[2] = 'x'.code.toByte(); raw[3] = '\n'.code.toByte()
        u32b(0) // placeholder
        buf.putInt(0x20, raw.size)      // file_size
        buf.putInt(0x24, 112)           // header_size
        buf.putInt(0x28, 0x12345678)    // endian_tag
        buf.putInt(0x38, strings.size); buf.putInt(0x3C, stringIdsOff)
        buf.putInt(0x40, types.size); buf.putInt(0x44, typeIdsOff)
        buf.putInt(0x48, 2); buf.putInt(0x4C, protoIdsOff)
        buf.putInt(0x50, 1); buf.putInt(0x54, fieldIdsOff)
        buf.putInt(0x58, 4); buf.putInt(0x5C, methodIdsOff)
        buf.putInt(0x60, 2); buf.putInt(0x64, classDefsOff)
        buf.putInt(0x68, classDataOff); buf.putInt(0x6C, classDataOff + 16) // data_size/data_off (approx)
        return raw
    }

    @Test fun parsesClassesMethodsAndFields() {
        val dex = DexParser.parse(buildDex())
        assertEquals(2, dex.classes.size)
        assertEquals(4, dex.methodCount)
        val test = dex.findClass("com.demo.Test")!!
        assertEquals("Lcom/demo/Test;", test.descriptor)
        assertEquals("java.lang.Object", test.superclass)
        assertEquals("com.demo.Test", test.javaName)
        assertEquals("Test", test.simpleName)
        assertEquals("com.demo", test.packageName)
        assertFalse(test.isInterface)
        assertEquals(listOf("add()V", "add(II)V"), test.methods.map { it.name + it.descriptor })
        assertEquals(listOf("count:I"), test.fields.map { it.name + ":" + it.descriptor })
        assertEquals(0x8, test.methods[0].accessFlags and 0x8)

        val helper = dex.findClass("Lcom/demo/Helper;")!!
        assertEquals("com.demo.Helper", helper.javaName)
        assertTrue(helper.methods.isEmpty())
        assertNull(dex.findClass("com.demo.Missing"))
        assertNotNull(dex.findClass("Lcom/demo/Helper;"))
    }

    @Test fun descriptorHelpers() {
        assertEquals("Lcom/demo/Test;", DexParser.normalizeDesc("com.demo.Test"))
        assertEquals("Lcom/demo/Test;", DexParser.normalizeDesc("Lcom/demo/Test;"))
        assertEquals("com.demo.Test", DexParser.simpleDescriptor("Lcom/demo/Test;"))
        assertEquals("I", DexParser.simpleDescriptor("I"))
        assertEquals("[B", DexParser.simpleDescriptor("[B"))
    }

    @Test fun rejectsInvalidInput() {
        try { DexParser.parse(ByteArray(10)); fail("expected exception") } catch (e: DexParser.DexFormatException) { assertTrue(e.message!!.contains("too small")) }
        val junk = ByteArray(200)
        try { DexParser.parse(junk); fail("expected exception") } catch (e: DexParser.DexFormatException) { assertTrue(e.message!!.contains("magic")) }
    }
}