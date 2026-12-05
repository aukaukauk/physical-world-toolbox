package dev.toolbox.feature.navmsg

/**
 * 按位取数：字节数组看成一串位，大端、每个字节高位在前（导航电文的打包方式）。位号从 0 数。
 * 越界的位按 0 算（调用方先查过长度，这里不抛）。
 */
object NavBits {

    /** 第 [index] 位，0 或 1。 */
    fun bit(data: ByteArray, index: Int): Int {
        val byte = index ushr 3
        if (index < 0 || byte >= data.size) return 0
        return (data[byte].toInt() ushr (7 - (index and 7))) and 1
    }

    /** 从第 [start] 位起的 [len] 位当无符号整数（[len] ≤ 63）。 */
    fun unsigned(data: ByteArray, start: Int, len: Int): Long {
        require(len in 0..63) { "len = $len" }
        var value = 0L
        for (i in 0 until len) value = (value shl 1) or bit(data, start + i).toLong()
        return value
    }

    /** 从第 [start] 位起的 [len] 位当二进制补码（[len] 在 1..63）。 */
    fun signed(data: ByteArray, start: Int, len: Int): Long = toSigned(unsigned(data, start, len), len)

    /** 把 [len] 位的无符号值按二进制补码解释。 */
    fun toSigned(value: Long, len: Int): Long {
        require(len in 1..63) { "len = $len" }
        val sign = 1L shl (len - 1)
        return if (value and sign != 0L) value - (1L shl len) else value
    }

    /** 把 [bits]（每个元素 0 或 1）按高位在前打包成字节数组，最后一个字节不满的低位补 0。 */
    fun pack(bits: IntArray): ByteArray {
        val out = ByteArray((bits.size + 7) / 8)
        bits.forEachIndexed { i, b ->
            if (b != 0) out[i ushr 3] = (out[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
        }
        return out
    }
}
