package dev.toolbox.feature.navmsg

/** Galileo I/NAV 一个 128 位「字」解出来的内容。角度是半周，时间是秒。 */
sealed interface InavWord {
    val wordType: Int
}

/** 字类型 0：时间。[timeValid] 为 true（时间标志 = 2）时 [week]、[tow] 有效。 */
data class InavTime(val timeValid: Boolean, val week: Int, val tow: Long) : InavWord {
    override val wordType: Int get() = 0
}

/** 字类型 1：星历第一页（只取显示要用的几项）。 */
data class InavEphemeris1(val iodNav: Int, val toe: Long, val m0: Double, val e: Double, val sqrtA: Double) : InavWord {
    override val wordType: Int get() = 1
}

/** 字类型 2：星历第二页。 */
data class InavEphemeris2(val iodNav: Int, val omega0: Double, val i0: Double, val omega: Double, val idot: Double) : InavWord {
    override val wordType: Int get() = 2
}

/** 字类型 3、4：只记 IODnav（四页 IODnav 相同才算完整星历）。 */
data class InavEphemerisRest(override val wordType: Int, val iodNav: Int) : InavWord

/**
 * 字类型 5：NeQuick 电离层三项、群延迟、健康、周数和周内秒。
 *
 * @property e1bHealth E1-B 信号健康（0 = 健康）。
 */
data class InavIono(
    val ai0: Double,
    val ai1: Double,
    val ai2: Double,
    val bgdE5a: Double,
    val bgdE5b: Double,
    val e5bHealth: Int,
    val e1bHealth: Int,
    val week: Int,
    val tow: Long,
) : InavWord {
    override val wordType: Int get() = 5
}

/** 字类型 6：UTC 参数和闰秒。周数都是 Galileo 周（GPS 周 = Galileo 周 + 1024）的低 8 位。 */
data class InavUtc(
    val a0: Double,
    val a1: Double,
    val deltaTls: Int,
    val tot: Long,
    val wn0t: Int,
    val wnLsf: Int,
    val dn: Int,
    val deltaTlsf: Int,
    val tow: Long,
) : InavWord {
    override val wordType: Int get() = 6
}

/** 字类型 10：Galileo 系统时和 GPS 时的差（GGTO）。 */
data class InavGgto(val a0g: Double, val a1g: Double, val t0g: Long, val wn0g: Int) : InavWord {
    override val wordType: Int get() = 10
}

/** 其余字类型：不解。 */
data class InavOther(override val wordType: Int) : InavWord

/** 解一条 Galileo I/NAV 电文的结果。 */
sealed interface InavResult {
    /** 长度不是 29 字节、偶奇标志不对（顺序反了）、是告警页。 */
    data object BadFormat : InavResult

    /** CRC-24Q 没对上：不出数值（打包方式可能和文档不同，宁可不显示）。 */
    data object CrcFailed : InavResult

    data class Decoded(val word: InavWord) : InavResult
}

/**
 * Galileo E1-B I/NAV。安卓把一页（偶、奇两个半页各 114 位，不含同步头和尾比特）打包成 29 字节，最后 4 位不用：
 * `[0]` 偶奇标志（0）、`[1]` 页类型、`[2..113]` 数据前 112 位；`[114]` 偶奇标志（1）、`[115]` 页类型、
 * `[116..131]` 数据后 16 位、`[132..195]` 保留和搜救、`[196..219]` CRC、`[220..227]` 保留。
 * CRC-24Q 算在 `[0..195]` 上。
 */
object GalileoInav {
    const val PAGE_BYTES: Int = 29
    private const val CRC_COVERED_BITS = 196
    private const val CRC_START = 196
    private const val CRC24Q_POLY = 0x864CFB
    private const val CRC_MASK = 0xFF_FFFF

    /** CRC-24Q（多项式 0x1864CFB，初值 0，不反转），从第 [startBit] 位起算 [bitCount] 位。 */
    fun crc24q(data: ByteArray, startBit: Int, bitCount: Int): Int {
        var crc = 0
        for (i in 0 until bitCount) {
            val top = ((crc ushr 23) and 1) xor NavBits.bit(data, startBit + i)
            crc = (crc shl 1) and CRC_MASK
            if (top == 1) crc = crc xor CRC24Q_POLY
        }
        return crc
    }

    /** 偶、奇两半页拼成的 128 位字（打包成 16 字节）；不检查格式。 */
    fun word(data: ByteArray): ByteArray {
        val bits = IntArray(128) { i -> NavBits.bit(data, if (i < 112) 2 + i else 4 + i) }
        return NavBits.pack(bits)
    }

    fun decode(data: ByteArray): InavResult {
        if (data.size != PAGE_BYTES) return InavResult.BadFormat
        val even = NavBits.bit(data, 0)
        val odd = NavBits.bit(data, 114)
        if (even != 0 || odd != 1 || NavBits.bit(data, 1) != 0 || NavBits.bit(data, 115) != 0) return InavResult.BadFormat
        if (crc24q(data, 0, CRC_COVERED_BITS) != NavBits.unsigned(data, CRC_START, 24).toInt()) return InavResult.CrcFailed
        return InavResult.Decoded(parse(word(data)))
    }

    /** 128 位字 → 内容。 */
    fun parse(w: ByteArray): InavWord {
        fun u(start: Int, len: Int) = NavBits.unsigned(w, start, len)
        fun s(start: Int, len: Int) = NavBits.signed(w, start, len)
        return when (val type = u(0, 6).toInt()) {
            0 -> InavTime(timeValid = u(6, 2) == 2L, week = u(96, 12).toInt(), tow = u(108, 20))
            1 -> InavEphemeris1(
                iodNav = u(6, 10).toInt(),
                toe = u(16, 14) * 60,
                m0 = scale(s(30, 32), -31),
                e = scale(u(62, 32), -33),
                sqrtA = scale(u(94, 32), -19),
            )
            2 -> InavEphemeris2(
                iodNav = u(6, 10).toInt(),
                omega0 = scale(s(16, 32), -31),
                i0 = scale(s(48, 32), -31),
                omega = scale(s(80, 32), -31),
                idot = scale(s(112, 14), -43),
            )
            3, 4 -> InavEphemerisRest(type, u(6, 10).toInt())
            5 -> InavIono(
                ai0 = scale(u(6, 11), -2),
                ai1 = scale(s(17, 11), -8),
                ai2 = scale(s(28, 14), -15),
                bgdE5a = scale(s(47, 10), -32),
                bgdE5b = scale(s(57, 10), -32),
                e5bHealth = u(67, 2).toInt(),
                e1bHealth = u(69, 2).toInt(),
                week = u(73, 12).toInt(),
                tow = u(85, 20),
            )
            6 -> InavUtc(
                a0 = scale(s(6, 32), -30),
                a1 = scale(s(38, 24), -50),
                deltaTls = s(62, 8).toInt(),
                tot = u(70, 8) * 3600,
                wn0t = u(78, 8).toInt(),
                wnLsf = u(86, 8).toInt(),
                dn = u(94, 3).toInt(),
                deltaTlsf = s(97, 8).toInt(),
                tow = u(105, 20),
            )
            10 -> InavGgto(
                a0g = scale(s(86, 16), -35),
                a1g = scale(s(102, 12), -51),
                t0g = u(114, 8) * 3600,
                wn0g = u(122, 6).toInt(),
            )
            else -> InavOther(type)
        }
    }

    private fun scale(value: Long, exponent: Int): Double = Math.scalb(value.toDouble(), exponent)
}
