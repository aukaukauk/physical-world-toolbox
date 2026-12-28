package dev.toolbox.feature.noiserng

import java.io.File
import java.math.BigInteger
import java.security.MessageDigest

/**
 * 测试用的固定位序列：`SHA-256("noiserng-test" ‖ u32be(i))`，i = 0, 1, 2…，每个字节高位在前展开。
 * 文中的估计值都是按这串位算出来的。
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
}

/** 应用里那份公开种子。 */
internal val SEED: ByteArray by lazy { File("src/main/res/raw/noiserng_seed.bin").readBytes() }

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/** 第 [t] 位，每个字节高位在前。 */
internal fun ByteArray.bit(t: Int): Int = (this[t / 8].toInt() ushr (7 - t % 8)) and 1

/** 256 位对应的整数是 [v]。 */
internal fun bits256(v: BigInteger): Bits256 {
    val raw = v.toByteArray()
    val out = ByteArray(Bits256.BYTES)
    for (i in 0 until minOf(raw.size, out.size)) out[out.size - 1 - i] = raw[raw.size - 1 - i]
    return Bits256.of(out)
}
