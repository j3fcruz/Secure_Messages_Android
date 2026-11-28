package com.patronhubdevs.securemessages.messaging

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Raised for any structurally invalid input (wire text, card, vault file). Never carries secret material. */
class MalformedException(message: String) : Exception(message)

/** Big-endian, length-prefixed binary writer. */
internal class ByteWriter {
    private val buffer = ByteArrayOutputStream()
    private val out = DataOutputStream(buffer)

    fun u8(v: Int) = apply { require(v in 0..255); out.writeByte(v) }
    fun u16(v: Int) = apply { require(v in 0..65535); out.writeShort(v) }
    fun u32(v: Long) = apply { require(v in 0..0xFFFF_FFFFL); out.writeInt(v.toInt()) }
    fun u64(v: Long) = apply { out.writeLong(v) }
    fun raw(b: ByteArray) = apply { out.write(b) }
    fun lp8(b: ByteArray) = apply { u8(b.size); raw(b) }
    fun lp16(b: ByteArray) = apply { u16(b.size); raw(b) }
    fun lp32(b: ByteArray) = apply { u32(b.size.toLong()); raw(b) }
    fun str8(s: String) = lp8(s.toByteArray(Charsets.UTF_8))
    fun str16(s: String) = lp16(s.toByteArray(Charsets.UTF_8))
    fun toByteArray(): ByteArray = buffer.toByteArray()
}

/** Bounds-checked reader: every read either succeeds fully or throws [MalformedException]. */
internal class ByteReader(private val buf: ByteArray) {
    var position = 0
        private set
    val remaining: Int get() = buf.size - position

    private fun need(n: Int) {
        if (n < 0 || n > remaining) throw MalformedException("truncated input")
    }

    fun u8(): Int { need(1); return buf[position++].toInt() and 0xFF }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun u64(): Long = (u32() shl 32) or u32()
    fun take(n: Int): ByteArray { need(n); return buf.copyOfRange(position, position + n).also { position += n } }
    fun lp8(): ByteArray = take(u8())
    fun lp16(): ByteArray = take(u16())
    fun lp32(max: Int): ByteArray {
        val n = u32()
        if (n > max) throw MalformedException("field too large")
        return take(n.toInt())
    }
    fun str8(): String = String(lp8(), Charsets.UTF_8)
    fun str16(): String = String(lp16(), Charsets.UTF_8)
    fun expectEnd() { if (remaining != 0) throw MalformedException("trailing bytes") }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.hexToBytes(): ByteArray {
    if (length % 2 != 0 || !all { it in '0'..'9' || it in 'a'..'f' }) throw MalformedException("bad hex")
    return ByteArray(length / 2) { ((this[it * 2].digitToInt(16) shl 4) or this[it * 2 + 1].digitToInt(16)).toByte() }
}

/** Constant-time comparison for secrets/ids. */
internal fun ByteArray.constantTimeEquals(other: ByteArray): Boolean = java.security.MessageDigest.isEqual(this, other)
