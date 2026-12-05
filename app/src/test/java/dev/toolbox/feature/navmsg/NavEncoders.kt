package dev.toolbox.feature.navmsg

import kotlin.math.roundToLong

/**
 * 测试用的编码器：按位表把字段写进子帧 / 页，再按安卓的打包方式变成字节。和解码器各写各的，
 * 只共用奇偶位和 CRC 的算法（它们另有固定数值的测试）。
 */
internal class LnavFrame(subframeId: Int, tow: Long) {
    /** 十个 24 位数据字。 */
    val d = IntArray(10)

    init {
        put(0, 8, GpsLnav.PREAMBLE.toLong())
        put(30, 17, tow / 6)
        put(49, 3, subframeId.toLong())
    }

    /** 在 300 位子帧的第 [offset] 位写 [len] 位（负数取低 [len] 位，即二进制补码）。 */
    fun put(offset: Int, len: Int, value: Long): LnavFrame {
        for (i in 0 until len) {
            val bit = ((value ushr (len - 1 - i)) and 1L).toInt()
            val pos = offset + i
            val word = pos / 30
            val b = pos % 30
            require(b < 24) { "位 $pos 落在校验位上" }
            d[word] = if (bit == 1) d[word] or (1 shl (23 - b)) else d[word] and (1 shl (23 - b)).inv()
        }
        return this
    }

    /** 跨字的量：高 [hiLen] 位写在 [hi]，低 [loLen] 位写在 [lo]。 */
    fun put2(hi: Int, hiLen: Int, lo: Int, loLen: Int, value: Long): LnavFrame {
        put(hi, hiLen, value ushr loLen)
        return put(lo, loLen, value and ((1L shl loLen) - 1))
    }

    /** 编成十个 30 位字。第 2、10 字的最后两个数据位（t 位）选成让末两位校验位为 0，同规范。 */
    fun words(polarity: LnavPolarity): IntArray {
        val out = IntArray(10)
        var d29 = 0
        var d30 = 0
        for (i in 0 until 10) {
            if (i == 0 || i == 2) {
                d29 = 0
                d30 = 0
            }
            var data = d[i]
            if (i == 1 || i == 9) {
                data = (0..3).map { (d[i] and 3.inv()) or it }.first { GpsLnav.parity(it, d29, d30) and 3 == 0 }
                d[i] = data
            }
            val p = GpsLnav.parity(data, d29, d30)
            val sent = if (polarity == LnavPolarity.TRANSMITTED && d30 == 1) data xor 0xFFFFFF else data
            val w = (sent shl 6) or p
            out[i] = w
            d29 = (w ushr 1) and 1
            d30 = w and 1
        }
        return out
    }

    /** 安卓的 40 字节：每字放在 4 字节的低 30 位。[invert] 把整帧取反（载波相位差 180°）。 */
    fun bytes(polarity: LnavPolarity = LnavPolarity.RESTORED, invert: Boolean = false): ByteArray =
        pack(words(polarity).map { if (invert) it xor 0x3FFF_FFFF else it })

    companion object {
        fun pack(words: List<Int>): ByteArray {
            val out = ByteArray(40)
            words.forEachIndexed { i, w ->
                for (k in 0 until 4) out[i * 4 + k] = (w ushr (24 - 8 * k)).toByte()
            }
            return out
        }

        fun raw(value: Double, exponent: Int): Long = Math.scalb(value, -exponent).roundToLong()

        /** 子帧 1。 */
        fun clock(week10: Int, iodc: Int, health: Int = 0, tow: Long = 6_000): LnavFrame = LnavFrame(1, tow)
            .put(60, 10, week10.toLong())
            .put(72, 4, 2)
            .put(76, 6, health.toLong())
            .put2(82, 2, 210, 8, iodc.toLong())
            .put(196, 8, -11)
            .put(218, 16, 27_000)
            .put(240, 8, 0)
            .put(248, 16, -10)
            .put(270, 22, 12_345)

        /** 子帧 2。 */
        fun ephemeris2(iode: Int, sqrtA: Double = 5153.6, e: Double = 0.0123, tow: Long = 12_000): LnavFrame =
            LnavFrame(2, tow)
                .put(60, 8, iode.toLong())
                .put(68, 16, -1_234)
                .put(90, 16, 12_000)
                .put2(106, 8, 120, 24, -1_000_000_000)
                .put(150, 16, -500)
                .put2(166, 8, 180, 24, raw(e, -33))
                .put(210, 16, 600)
                .put2(226, 8, 240, 24, raw(sqrtA, -19))
                .put(270, 16, 27_000)

        /** 子帧 3。[i0Deg] 是倾角（度）。 */
        fun ephemeris3(iode: Int, i0Deg: Double = 55.1, tow: Long = 18_000): LnavFrame = LnavFrame(3, tow)
            .put(60, 16, 100)
            .put2(76, 8, 90, 24, -1_500_000_000)
            .put(120, 16, -77)
            .put2(136, 8, 150, 24, raw(i0Deg / 180.0, -31))
            .put(180, 16, 9_000)
            .put2(196, 8, 210, 24, 1_234_567_890)
            .put(240, 24, -20_000)
            .put(270, 8, iode.toLong())
            .put(278, 14, -300)

        /** 子帧 4 第 18 页。 */
        fun ionoUtc(deltaTls: Int = 18, deltaTlsf: Int = 19, wnLsf: Int = 2300 % 256, dn: Int = 7, tow: Long = 24_000): LnavFrame =
            LnavFrame(4, tow)
                .put(60, 2, 1)
                .put(62, 6, GpsLnav.IONO_UTC_SV_ID.toLong())
                .put(68, 8, 12)
                .put(76, 8, 1)
                .put(90, 8, -1)
                .put(98, 8, -1)
                .put(106, 8, 44)
                .put(120, 8, 0)
                .put(128, 8, -3)
                .put(136, 8, -1)
                .put(150, 24, 5)
                .put2(180, 24, 210, 8, -12)
                .put(218, 8, 147)
                .put(226, 8, 0x30)
                .put(240, 8, deltaTls.toLong())
                .put(248, 8, wnLsf.toLong())
                .put(256, 8, dn.toLong())
                .put(270, 8, deltaTlsf.toLong())

        /** 子帧 4 / 5 的一页历书。 */
        fun almanac(subframeId: Int, svId: Int): LnavFrame = LnavFrame(subframeId, 30_000)
            .put(60, 2, 1)
            .put(62, 6, svId.toLong())
    }
}

/** Galileo I/NAV 的一个 128 位字和它打包成的 29 字节页。 */
internal class InavWordBuilder(type: Int) {
    val bits = IntArray(128)

    init {
        put(0, 6, type.toLong())
    }

    fun put(offset: Int, len: Int, value: Long): InavWordBuilder {
        for (i in 0 until len) bits[offset + i] = ((value ushr (len - 1 - i)) and 1L).toInt()
        return this
    }

    /**
     * 打包成一页：偶半页在前。[swapHalves] 把奇偶两半对调（顺序反了），[corruptCrc] 把 CRC 改错一位。
     */
    fun page(swapHalves: Boolean = false, corruptCrc: Boolean = false): ByteArray {
        val even = IntArray(114)
        val odd = IntArray(114)
        even[0] = 0
        odd[0] = 1
        for (i in 0 until 112) even[2 + i] = bits[i]
        for (i in 0 until 16) odd[2 + i] = bits[112 + i]
        val buf = IntArray(232)
        val first = if (swapHalves) odd else even
        val second = if (swapHalves) even else odd
        first.copyInto(buf, 0)
        second.copyInto(buf, 114)
        val crc = GalileoInav.crc24q(NavBits.pack(buf), 0, 196) xor (if (corruptCrc) 1 else 0)
        for (i in 0 until 24) buf[196 + i] = (crc ushr (23 - i)) and 1
        return NavBits.pack(buf).copyOf(GalileoInav.PAGE_BYTES)
    }
}
