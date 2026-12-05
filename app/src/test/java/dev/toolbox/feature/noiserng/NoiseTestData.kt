package dev.toolbox.feature.noiserng

import java.security.MessageDigest

/**
 * 测试用的固定位序列：`SHA-256("noiserng-test" ‖ u32be(i))`，i = 0, 1, 2…，每个字节高位在前展开。
 * 文中的估计值、统计值、骰子计数都是按这串位算出来的。
 */
internal object TestBits {
    fun bits(n: Int): IntArray {
        val out = IntArray(n)
        var filled = 0
        var i = 0
        val md = MessageDigest.getInstance("SHA-256")
        while (filled < n) {
            md.update("noiserng-test".toByteArray(Charsets.US_ASCII))
            md.update(byteArrayOf((i ushr 24).toByte(), (i ushr 16).toByte(), (i ushr 8).toByte(), i.toByte()))
            for (b in md.digest()) {
                for (k in 7 downTo 0) {
                    if (filled < n) out[filled++] = (b.toInt() ushr k) and 1
                }
            }
            i++
        }
        return out
    }

    /** 同一串位，当 [BitSource] 用：按顺序高位在前拼数。 */
    fun source(n: Int): BitSource = ArraySource(bits(n))
}

/** 按顺序吐出给定的位。 */
internal class ArraySource(private val bits: IntArray) : BitSource {
    var position = 0
        private set

    override val availableBits: Int get() = bits.size - position

    override fun take(bits: Int): Long? {
        if (bits > availableBits) return null
        var v = 0L
        repeat(bits) { v = (v shl 1) or this.bits[position++].toLong() }
        return v
    }
}

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
