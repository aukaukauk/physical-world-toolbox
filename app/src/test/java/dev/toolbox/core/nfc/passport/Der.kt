package dev.toolbox.core.nfc.passport

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** 测试里拼 DER 用的小工具：只管拼字节，不做校验。 */
internal object Der {
    fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { acc, b -> acc + b }
        val out = ByteArrayOutputStream()
        if (tag > 0xFF) out.write(tag shr 8)
        out.write(tag and 0xFF)
        out.write(length(body.size))
        out.write(body)
        return out.toByteArray()
    }

    fun length(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n <= 0xFF -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }

    fun seq(vararg parts: ByteArray) = tlv(0x30, *parts)
    fun set(vararg parts: ByteArray) = tlv(0x31, *parts)
    fun ctx(n: Int, vararg parts: ByteArray) = tlv(0xA0 + n, *parts)
    fun octets(bytes: ByteArray) = tlv(0x04, bytes)
    fun int(value: Long) = tlv(0x02, BigInteger.valueOf(value).toByteArray())
    fun int(value: BigInteger) = tlv(0x02, value.toByteArray())
    fun bits(bytes: ByteArray) = tlv(0x03, byteArrayOf(0) + bytes)
    fun utf8(text: String) = tlv(0x0C, text.toByteArray())

    fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { BigInteger(it) }
        val out = ByteArrayOutputStream()
        out.write(base128(parts[0] * BigInteger.valueOf(40) + parts[1]))
        parts.drop(2).forEach { out.write(base128(it)) }
        return tlv(0x06, out.toByteArray())
    }

    private fun base128(value: BigInteger): ByteArray {
        if (value.signum() == 0) return byteArrayOf(0)
        val groups = mutableListOf<Int>()
        var v = value
        while (v.signum() > 0) {
            groups += v.toInt() and 0x7F
            v = v.shiftRight(7)
        }
        groups.reverse()
        return ByteArray(groups.size) { i -> (groups[i] or if (i < groups.size - 1) 0x80 else 0).toByte() }
    }
}
