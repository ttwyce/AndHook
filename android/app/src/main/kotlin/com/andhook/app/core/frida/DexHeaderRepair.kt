package com.andhook.app.core.frida

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * Repairs a DEX header found by the deep scanner. Some packers erase the
 * `dex\n` magic (and occasionally header size / endian tag / string ids offset)
 * while keeping the rest of the in-memory DEX intact, which is enough for ART
 * to load it. This mirrors what frida-dexdump's `fix_header` does, plus a
 * conservative fallback that derives the standard table offsets from sizes
 * when individual offset fields were zeroed.
 *
 * Returns null if the candidate cannot be made structurally plausible; the
 * normal [com.andhook.app.core.hook.DexParser] still has to parse the result.
 */
object DexHeaderRepair {
    private const val HEADER_SIZE = 0x70
    private const val ENDIAN_TAG = 0x12345678
    private const val MAX_STRINGS = 5_000_000
    private const val MAX_TYPES = 1_000_000
    private const val MAX_PROTOS = 1_000_000
    private const val MAX_FIELDS = 2_000_000
    private const val MAX_METHODS = 2_000_000
    private const val MAX_CLASSES = 1_000_000

    private fun align4(value: Long): Long = (value + 3L) and 3L.inv()

    private fun validTable(off: Int, count: Int, entry: Int, fileSize: Int): Boolean {
        if (count < 0 || count > 10_000_000) return false
        if (count == 0) return true
        val start = off.toLong()
        val end = start + count.toLong() * entry.toLong()
        return start >= HEADER_SIZE && start <= fileSize.toLong() && end >= start && end <= fileSize.toLong()
    }

    private fun validOff(off: Int): Boolean = off >= HEADER_SIZE

    private fun hasValidMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        if (bytes[0] != 'd'.code.toByte() || bytes[1] != 'e'.code.toByte() ||
            bytes[2] != 'x'.code.toByte() || bytes[3] != '\n'.code.toByte()
        ) return false
        val v0 = bytes[4].toInt() and 0xFF
        val v1 = bytes[5].toInt() and 0xFF
        val v2 = bytes[6].toInt() and 0xFF
        if (v0 < '0'.code || v0 > '9'.code || v1 < '0'.code || v1 > '9'.code || v2 < '0'.code || v2 > '9'.code) return false
        val ver = (v0 - '0'.code) * 100 + (v1 - '0'.code) * 10 + (v2 - '0'.code)
        return ver in 35..41 && bytes[7].toInt() == 0
    }

    fun repair(raw: ByteArray): ByteArray? {
        if (raw.size < HEADER_SIZE) return null
        val bytes = raw.copyOf()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val strSize = buf.getInt(0x38)
        val typeSize = buf.getInt(0x40)
        val protoSize = buf.getInt(0x48)
        val fieldSize = buf.getInt(0x50)
        val methodSize = buf.getInt(0x58)
        val classDefsSize = buf.getInt(0x60)
        if (strSize <= 0 || strSize > MAX_STRINGS) return null
        if (typeSize <= 0 || typeSize > MAX_TYPES) return null
        if (protoSize < 0 || protoSize > MAX_PROTOS) return null
        if (fieldSize < 0 || fieldSize > MAX_FIELDS) return null
        if (methodSize < 0 || methodSize > MAX_METHODS) return null
        if (classDefsSize <= 0 || classDefsSize > MAX_CLASSES) return null

        // Magic: fill in a benign standard version when wiped or malformed.
        if (!hasValidMagic(bytes)) {
            bytes[0] = 'd'.code.toByte()
            bytes[1] = 'e'.code.toByte()
            bytes[2] = 'x'.code.toByte()
            bytes[3] = '\n'.code.toByte()
            bytes[4] = '0'.code.toByte()
            bytes[5] = '3'.code.toByte()
            bytes[6] = '5'.code.toByte()
            bytes[7] = 0
        }
        buf.putInt(0x20, bytes.size)
        buf.putInt(0x24, HEADER_SIZE)
        buf.putInt(0x28, ENDIAN_TAG)

        // string_ids: spec requires them at 0x70 (immediately after the header).
        var strOff = buf.getInt(0x3C)
        if (!validTable(strOff, strSize, 4, bytes.size)) {
            strOff = HEADER_SIZE
            buf.putInt(0x3C, strOff)
        }
        if (!validTable(strOff, strSize, 4, bytes.size)) return null

        // type_ids: keep a valid original offset, otherwise derive standard layout.
        var typeOff = buf.getInt(0x44)
        if (!validOff(typeOff) || !validTable(typeOff, typeSize, 4, bytes.size)) {
            typeOff = align4(strOff.toLong() + strSize.toLong() * 4L).toInt()
            buf.putInt(0x44, typeOff)
        }
        if (!validTable(typeOff, typeSize, 4, bytes.size)) return null

        var protoOff = buf.getInt(0x4C)
        if (!validOff(protoOff) || !validTable(protoOff, protoSize, 12, bytes.size)) {
            protoOff = align4(typeOff.toLong() + typeSize.toLong() * 4L).toInt()
            buf.putInt(0x4C, protoOff)
        }
        if (!validTable(protoOff, protoSize, 12, bytes.size)) return null

        var fieldOff = buf.getInt(0x54)
        if (!validOff(fieldOff) || !validTable(fieldOff, fieldSize, 8, bytes.size)) {
            fieldOff = align4(protoOff.toLong() + protoSize.toLong() * 12L).toInt()
            buf.putInt(0x54, fieldOff)
        }
        if (!validTable(fieldOff, fieldSize, 8, bytes.size)) return null

        var methodOff = buf.getInt(0x5C)
        if (!validOff(methodOff) || !validTable(methodOff, methodSize, 8, bytes.size)) {
            methodOff = align4(fieldOff.toLong() + fieldSize.toLong() * 8L).toInt()
            buf.putInt(0x5C, methodOff)
        }
        if (!validTable(methodOff, methodSize, 8, bytes.size)) return null

        var classDefsOff = buf.getInt(0x64)
        if (!validOff(classDefsOff) || !validTable(classDefsOff, classDefsSize, 32, bytes.size)) {
            classDefsOff = align4(methodOff.toLong() + methodSize.toLong() * 8L).toInt()
            buf.putInt(0x64, classDefsOff)
        }
        if (!validTable(classDefsOff, classDefsSize, 32, bytes.size)) return null

        // Recompute signature (SHA-1 over bytes[32..]) and checksum (Adler-32 over bytes[12..]).
        val md = MessageDigest.getInstance("SHA-1")
        md.update(bytes, 32, bytes.size - 32)
        val sha1 = md.digest()
        System.arraycopy(sha1, 0, bytes, 12, 20)
        val adler = Adler32()
        adler.update(bytes, 12, bytes.size - 12)
        val checksum = adler.value.toInt()
        bytes[8] = (checksum and 0xFF).toByte()
        bytes[9] = (checksum ushr 8 and 0xFF).toByte()
        bytes[10] = (checksum ushr 16 and 0xFF).toByte()
        bytes[11] = (checksum ushr 24 and 0xFF).toByte()
        return bytes
    }
}