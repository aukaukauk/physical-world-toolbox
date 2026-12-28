package dev.toolbox.feature.noiserng

import java.math.BigInteger

/** 256 位：四个 `Long`，第 0 位是第一个 `Long` 的最高位。不可变。 */
class Bits256(private val a: Long, private val b: Long, private val c: Long, private val d: Long) {
    /** 第 [i] 位（0..255）。 */
    operator fun get(i: Int): Boolean {
        val word = when (i ushr 6) {
            0 -> a
            1 -> b
            2 -> c
            else -> d
        }
        return (word ushr (63 - (i and 63))) and 1L == 1L
    }

    infix fun xor(o: Bits256) = Bits256(a xor o.a, b xor o.b, c xor o.c, d xor o.d)

    /** 有几个 1。 */
    val ones: Int get() = a.countOneBits() + b.countOneBits() + c.countOneBits() + d.countOneBits()

    /** 当成一个大整数，第 0 位最高。 */
    fun toBigInteger(): BigInteger {
        val out = ByteArray(BYTES)
        for (i in 0 until BYTES) {
            val word = when (i ushr 3) {
                0 -> a
                1 -> b
                2 -> c
                else -> d
            }
            out[i] = (word ushr (56 - 8 * (i and 7))).toByte()
        }
        return BigInteger(1, out)
    }

    override fun equals(other: Any?) = other is Bits256 && a == other.a && b == other.b && c == other.c && d == other.d

    override fun hashCode() = (((a.hashCode() * 31) + b.hashCode()) * 31 + c.hashCode()) * 31 + d.hashCode()

    /** 只写位数：万一进了日志，不带出内容。 */
    override fun toString() = "Bits256"

    companion object {
        const val BYTES = 32
        val ZERO = Bits256(0, 0, 0, 0)

        /** [bytes] 的前 32 个字节，高位在前。 */
        fun of(bytes: ByteArray): Bits256 {
            require(bytes.size >= BYTES) { "不够 256 位" }
            fun word(w: Int): Long {
                var v = 0L
                for (k in 0 until 8) v = (v shl 8) or (bytes[w * 8 + k].toLong() and 0xFF)
                return v
            }
            return Bits256(word(0), word(1), word(2), word(3))
        }
    }
}

/**
 * Toeplitz 哈希，和 `proofs/EntropyFusion/Toeplitz.lean` 里的 `toeplitz` 是同一个定义：
 * 输入第 j 位是 x[j]、种子第 t 位是 s[t]，输出第 i 位是 `⊕ⱼ s[i + j] · x[j]`。
 *
 * 种子是公开的，随应用发布。证明要的是它当初随机选、和数据无关，不要它保密。
 *
 * @param seedBytes 种子，每个字节高位在前；至少 `256 + 输入位数` 位。
 */
class ToeplitzHash(seedBytes: ByteArray) {
    /** 种子有多少位。 */
    val seedBits = seedBytes.size * 8

    // 末尾多垫一个 0：取最后一个窗口时会往后多看一个 Long
    private val seed = LongArray((seedBytes.size + 7) / 8 + 1).also { words ->
        for (i in seedBytes.indices) {
            words[i ushr 3] = words[i ushr 3] or ((seedBytes[i].toLong() and 0xFF) shl (56 - 8 * (i and 7)))
        }
    }

    /**
     * [data] 放在输入的第 [offset] 位起（[offset] 是 8 的倍数），其余位都是零时的哈希。
     * 哈希对输入是线性的（`toeplitz_add`），各段分开算、再异或，和整条一起算一样。
     */
    fun hash(data: ByteArray, offset: Int): Bits256 {
        require(offset >= 0 && offset % 8 == 0) { "没对齐" }
        require(OUT_BITS + offset + data.size * 8 <= seedBits) { "种子不够长" }
        var a = 0L
        var b = 0L
        var c = 0L
        var d = 0L
        for (n in data.indices) {
            var rest = data[n].toInt() and 0xFF
            while (rest != 0) {
                // 剩下的 1 里最靠前的那个：从左数第几位
                val lead = Integer.numberOfLeadingZeros(rest) - (Int.SIZE_BITS - 8)
                rest = rest and (0x80 ushr lead).inv()
                val t = offset + n * 8 + lead
                val w = t ushr 6
                val shift = t and 63
                a = a xor window(w, shift)
                b = b xor window(w + 1, shift)
                c = c xor window(w + 2, shift)
                d = d xor window(w + 3, shift)
            }
        }
        return Bits256(a, b, c, d)
    }

    /** 输入第 [j] 位变了，输出跟着翻哪几位：种子从第 [j] 位起的 256 位。 */
    fun column(j: Int): Bits256 {
        require(j >= 0 && OUT_BITS + j <= seedBits) { "超出输入" }
        val w = j ushr 6
        val shift = j and 63
        return Bits256(window(w, shift), window(w + 1, shift), window(w + 2, shift), window(w + 3, shift))
    }

    /** 种子从第 `w · 64 + shift` 位起的 64 位。 */
    private fun window(w: Int, shift: Int): Long =
        if (shift == 0) seed[w] else (seed[w] shl shift) or (seed[w + 1] ushr (Long.SIZE_BITS - shift))

    companion object {
        const val OUT_BITS = 256
    }
}
