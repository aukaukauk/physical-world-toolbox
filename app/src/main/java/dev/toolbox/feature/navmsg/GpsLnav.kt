package dev.toolbox.feature.navmsg

/**
 * GPS（和 QZSS）L1 C/A 的一个子帧解出来的内容。各量都是卫星播发的原值换算成国际单位：
 * 角度是「半周」（× 180 得度），时间是秒，长度是米。
 *
 * @property tow 周内时：下一个子帧开始时刻的周内秒（HOW 里的 17 位 × 6）。
 */
sealed interface LnavSubframe {
    val subframeId: Int
    val tow: Long
}

/** 子帧 1：周数（10 位，未还原整周）、精度、健康、钟差。 */
data class LnavClock(
    override val tow: Long,
    val week10: Int,
    val uraIndex: Int,
    val health: Int,
    val iodc: Int,
    val tgd: Double,
    val toc: Long,
    val af2: Double,
    val af1: Double,
    val af0: Double,
) : LnavSubframe {
    override val subframeId: Int get() = 1
}

/** 子帧 2：星历第一页。 */
data class LnavEphemeris2(
    override val tow: Long,
    val iode: Int,
    val crs: Double,
    val deltaN: Double,
    val m0: Double,
    val cuc: Double,
    val e: Double,
    val cus: Double,
    val sqrtA: Double,
    val toe: Long,
) : LnavSubframe {
    override val subframeId: Int get() = 2
}

/** 子帧 3：星历第二页。 */
data class LnavEphemeris3(
    override val tow: Long,
    val cic: Double,
    val omega0: Double,
    val cis: Double,
    val i0: Double,
    val crc: Double,
    val omega: Double,
    val omegaDot: Double,
    val iode: Int,
    val idot: Double,
) : LnavSubframe {
    override val subframeId: Int get() = 3
}

/**
 * 子帧 4 第 18 页（SV ID 56）：Klobuchar 电离层八项和 UTC 参数。
 *
 * @property alpha α0–α3（秒、秒/半周、秒/半周²、秒/半周³）。
 * @property beta β0–β3（秒、秒/半周…）。
 * @property wnLsf 闰秒生效周（8 位，未还原）；[dn] 是那一周的第几天（1 = 周日），闰秒在这一天末尾生效。
 */
data class LnavIonoUtc(
    override val tow: Long,
    val alpha: List<Double>,
    val beta: List<Double>,
    val a1: Double,
    val a0: Double,
    val tot: Long,
    val wnt: Int,
    val deltaTls: Int,
    val wnLsf: Int,
    val dn: Int,
    val deltaTlsf: Int,
) : LnavSubframe {
    override val subframeId: Int get() = 4
}

/** 子帧 4、5 里其余的页：只认出数据标识和 SV ID（1–32 是那颗星的历书）。 */
data class LnavPage(
    override val subframeId: Int,
    override val tow: Long,
    val dataId: Int,
    val svId: Int,
) : LnavSubframe

/** 解一条 GPS 子帧的结果。 */
sealed interface LnavResult {
    /** 长度不是 40 字节、前导既不是 0x8B 也不是 0x74、子帧号不在 1–5。 */
    data object BadFormat : LnavResult

    /** 前导对，但有字没过奇偶校验：不出数值。 */
    data object ParityFailed : LnavResult

    /**
     * 解出来了。
     *
     * @property polarity 通过校验的是哪种位极性假设。
     * @property inverted 整帧是反相的（前导 0x74），已经取反后再解。
     * @property trusted 自己的校验没过，按「信任芯片」直接取位解出来的（见 [GpsLnav.decode]）。
     */
    data class Decoded(
        val subframe: LnavSubframe,
        val polarity: LnavPolarity,
        val inverted: Boolean,
        val trusted: Boolean,
    ) : LnavResult
}

/** 数据位交上来时有没有按上一字的 D30 还原过。 */
enum class LnavPolarity {
    /** 已经还原过：数据位就是 d1..d24（谷歌参考实现的取法）。 */
    RESTORED,

    /** 原样发送的位：上一字 D30 为 1 时数据位是取反的，要先异或回来。 */
    TRANSMITTED,
}

/**
 * GPS L1 C/A 导航电文（LNAV）。安卓把一个子帧打包成 40 字节：十个 30 位字，每字放在 4 字节的低 30 位。
 *
 * 校验：每个字的 24 个数据位连同上一字的末两位（D29*、D30*）按六个掩码算出六个奇偶位，要等于字尾的六位。
 * 各家芯片交上来的数据位有没有按 D30* 还原过不清楚，两种都试（先试已还原的）；第 1、3 字的上一字末两位按 0 算
 * （规范让第 2、10 字末两位恒为 0）。前导是 0x74 时说明整帧反相（载波相位差了 180°），先把十个字全部取反。
 */
object GpsLnav {
    const val PREAMBLE: Int = 0x8B
    const val PREAMBLE_INVERTED: Int = 0x74
    const val SUBFRAME_BYTES: Int = 40

    /** 第 18 页在子帧 4 里的 SV ID。 */
    const val IONO_UTC_SV_ID: Int = 56

    private const val WORD_MASK = 0x3FFF_FFFF
    private const val DATA_MASK = 0xFF_FFFF

    /** 六个奇偶位依次对应的掩码（作用在「D29* D30* d1..d24 000000」这个 32 位字上）。 */
    private val PARITY_MASKS = intArrayOf(
        0xBB1F3480.toInt(),
        0x5D8F9A40,
        0xAEC7CD00.toInt(),
        0x5763E680,
        0x6BB1F340,
        0x8B7A89C0.toInt(),
    )

    /** 40 字节 → 十个 30 位字；长度不对返回 null。 */
    fun words(data: ByteArray): IntArray? {
        if (data.size != SUBFRAME_BYTES) return null
        return IntArray(10) { NavBits.unsigned(data, it * 32 + 2, 30).toInt() }
    }

    /** 24 位数据 [d] 在上一字末两位为 [d29]、[d30] 时的六个奇偶位（D25 在最高位）。 */
    fun parity(d: Int, d29: Int, d30: Int): Int {
        val word = (d29 shl 31) or (d30 shl 30) or ((d and DATA_MASK) shl 6)
        var p = 0
        for (mask in PARITY_MASKS) p = (p shl 1) or (Integer.bitCount(word and mask) and 1)
        return p
    }

    /**
     * 按 [polarity] 校验十个字（已处理过整帧反相）。全部通过返回还原后的十个 24 位数据字，否则 null。
     */
    fun checkParity(words: IntArray, polarity: LnavPolarity): IntArray? {
        val out = IntArray(10)
        var d29 = 0
        var d30 = 0
        for (i in 0 until 10) {
            if (i == 0 || i == 2) {
                d29 = 0
                d30 = 0
            }
            val w = words[i]
            val received = (w ushr 6) and DATA_MASK
            val d = if (polarity == LnavPolarity.TRANSMITTED && d30 == 1) received xor DATA_MASK else received
            if (parity(d, d29, d30) != (w and 0x3F)) return null
            out[i] = d
            // 下一字的 D29*、D30* 永远取本字收到的末两位
            d29 = (w ushr 1) and 1
            d30 = w and 1
        }
        return out
    }

    /**
     * 解一条子帧。
     *
     * @param trustSubframe 不为 null 时启用「信任芯片」：自己的校验没过、前导是 0x8B、HOW 里的子帧号等于它，
     *   就按已还原的假设直接取位解（有的芯片把校验位清零或不原样给）。调用方决定什么时候启用。
     */
    fun decode(data: ByteArray, trustSubframe: Int? = null): LnavResult {
        val raw = words(data) ?: return LnavResult.BadFormat
        val inverted = when ((raw[0] ushr 22) and 0xFF) {
            PREAMBLE -> false
            PREAMBLE_INVERTED -> true
            else -> return LnavResult.BadFormat
        }
        val words = if (inverted) IntArray(10) { raw[it] xor WORD_MASK } else raw
        for (polarity in LnavPolarity.entries) {
            val d = checkParity(words, polarity) ?: continue
            val subframe = parse(d) ?: return LnavResult.BadFormat
            return LnavResult.Decoded(subframe, polarity, inverted, trusted = false)
        }
        if (trustSubframe != null && !inverted) {
            val d = IntArray(10) { (words[it] ushr 6) and DATA_MASK }
            if (subframeIdOf(d) == trustSubframe) {
                val subframe = parse(d) ?: return LnavResult.ParityFailed
                return LnavResult.Decoded(subframe, LnavPolarity.RESTORED, inverted = false, trusted = true)
            }
        }
        return LnavResult.ParityFailed
    }

    /** HOW（第 2 字）里的子帧号。 */
    private fun subframeIdOf(d: IntArray): Int = (d[1] ushr 2) and 0x7

    /** 十个数据字 → 子帧内容；子帧号不在 1–5 时返回 null。偏移按 300 位子帧（含每字 6 位校验）数。 */
    fun parse(d: IntArray): LnavSubframe? {
        val bits = IntArray(300)
        for (i in 0 until 10) for (b in 0 until 24) bits[i * 30 + b] = (d[i] ushr (23 - b)) and 1
        val f = NavBits.pack(bits)
        fun u(start: Int, len: Int) = NavBits.unsigned(f, start, len)
        fun s(start: Int, len: Int) = NavBits.signed(f, start, len)

        // 跨字的量：高位段接低位段
        fun u2(hi: Int, hiLen: Int, lo: Int, loLen: Int) = (u(hi, hiLen) shl loLen) or u(lo, loLen)
        fun s2(hi: Int, hiLen: Int, lo: Int, loLen: Int) = NavBits.toSigned(u2(hi, hiLen, lo, loLen), hiLen + loLen)

        val tow = u(30, 17) * 6
        return when (val id = u(49, 3).toInt()) {
            1 -> LnavClock(
                tow = tow,
                week10 = u(60, 10).toInt(),
                uraIndex = u(72, 4).toInt(),
                health = u(76, 6).toInt(),
                iodc = u2(82, 2, 210, 8).toInt(),
                tgd = scale(s(196, 8), -31),
                toc = u(218, 16) * 16,
                af2 = scale(s(240, 8), -55),
                af1 = scale(s(248, 16), -43),
                af0 = scale(s(270, 22), -31),
            )
            2 -> LnavEphemeris2(
                tow = tow,
                iode = u(60, 8).toInt(),
                crs = scale(s(68, 16), -5),
                deltaN = scale(s(90, 16), -43),
                m0 = scale(s2(106, 8, 120, 24), -31),
                cuc = scale(s(150, 16), -29),
                e = scale(u2(166, 8, 180, 24), -33),
                cus = scale(s(210, 16), -29),
                sqrtA = scale(u2(226, 8, 240, 24), -19),
                toe = u(270, 16) * 16,
            )
            3 -> LnavEphemeris3(
                tow = tow,
                cic = scale(s(60, 16), -29),
                omega0 = scale(s2(76, 8, 90, 24), -31),
                cis = scale(s(120, 16), -29),
                i0 = scale(s2(136, 8, 150, 24), -31),
                crc = scale(s(180, 16), -5),
                omega = scale(s2(196, 8, 210, 24), -31),
                omegaDot = scale(s(240, 24), -43),
                iode = u(270, 8).toInt(),
                idot = scale(s(278, 14), -43),
            )
            4, 5 -> {
                val svId = u(62, 6).toInt()
                if (id == 4 && svId == IONO_UTC_SV_ID) {
                    LnavIonoUtc(
                        tow = tow,
                        alpha = listOf(scale(s(68, 8), -30), scale(s(76, 8), -27), scale(s(90, 8), -24), scale(s(98, 8), -24)),
                        beta = listOf(scale(s(106, 8), 11), scale(s(120, 8), 14), scale(s(128, 8), 16), scale(s(136, 8), 16)),
                        a1 = scale(s(150, 24), -50),
                        a0 = scale(s2(180, 24, 210, 8), -30),
                        tot = u(218, 8) shl 12,
                        wnt = u(226, 8).toInt(),
                        deltaTls = s(240, 8).toInt(),
                        wnLsf = u(248, 8).toInt(),
                        dn = u(256, 8).toInt(),
                        deltaTlsf = s(270, 8).toInt(),
                    )
                } else {
                    LnavPage(subframeId = id, tow = tow, dataId = u(60, 2).toInt(), svId = svId)
                }
            }
            else -> null
        }
    }

    private fun scale(value: Long, exponent: Int): Double = Math.scalb(value.toDouble(), exponent)
}
