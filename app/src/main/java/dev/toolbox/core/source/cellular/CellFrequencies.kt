package dev.toolbox.core.source.cellular

/**
 * 蜂窝信道号 → 下行中心频率、频段名。纯函数，单元测试覆盖。
 *
 * 系统报告的是信道号（LTE 的 EARFCN、NR 的 NR-ARFCN、WCDMA / TD-SCDMA 的 UARFCN、GSM 的 ARFCN），
 * 频率按 3GPP 的换算公式算出来。信道号表外、或者同一个号可能属于两个频段（GSM 512–810 在 DCS 1800 和 PCS 1900 里都有）
 * 时返回 null，不猜。
 */
object CellFrequencies {

    /**
     * 下行中心频率（MHz），按小区的制式选公式；算不出来为 null。
     */
    fun downlinkMhz(rat: CellRat, channel: Int?): Double? {
        val n = channel ?: return null
        return when (rat) {
            CellRat.LTE -> lteDownlinkMhz(n)
            CellRat.NR -> nrMhz(n)
            CellRat.WCDMA -> utraDownlinkMhz(n)
            CellRat.TDSCDMA -> tdscdmaMhz(n)
            CellRat.GSM -> gsmDownlinkMhz(n)
            CellRat.CDMA -> null
        }
    }

    /**
     * 频段文字：LTE「B3」、NR「n78」（同 [CellularMath.bandLabel]，系统报告的优先），
     * WCDMA「B1」（按 UARFCN 推），GSM「GSM 900」「DCS 1800」「GSM 850」（按 ARFCN 推），TD-SCDMA「A」「F」「E」频段。
     */
    fun bandLabel(cell: CellIdentityInfo): String? = when (cell.rat) {
        CellRat.LTE, CellRat.NR -> CellularMath.bandLabel(cell)
        CellRat.WCDMA -> cell.channel?.let(::utraBandOf)?.let { "B$it" }
        CellRat.TDSCDMA -> cell.channel?.let(::tdscdmaBandOf)
        CellRat.GSM -> cell.channel?.let(::gsmBandOf)
        CellRat.CDMA -> null
    }

    // ── LTE ──

    /** LTE 频段号 → 下行最低频率 F_DL_low（MHz），3GPP TS 36.101 表 5.7.3-1。N_Offs-DL 是 [CellularMath.lteBandOf] 那张表每段的起点。 */
    private val LTE_DL_LOW: Map<Int, Double> = mapOf(
        1 to 2110.0, 2 to 1930.0, 3 to 1805.0, 4 to 2110.0, 5 to 869.0, 6 to 875.0, 7 to 2620.0, 8 to 925.0,
        9 to 1844.9, 10 to 2110.0, 11 to 1475.9, 12 to 729.0, 13 to 746.0, 14 to 758.0, 17 to 734.0, 18 to 860.0,
        19 to 875.0, 20 to 791.0, 21 to 1495.9, 22 to 3510.0, 23 to 2180.0, 24 to 1525.0, 25 to 1930.0, 26 to 859.0,
        27 to 852.0, 28 to 758.0, 29 to 717.0, 30 to 2350.0, 31 to 462.5, 32 to 1452.0, 33 to 1900.0, 34 to 2010.0,
        35 to 1850.0, 36 to 1930.0, 37 to 1910.0, 38 to 2570.0, 39 to 1880.0, 40 to 2300.0, 41 to 2496.0, 42 to 3400.0,
        43 to 3600.0, 44 to 703.0, 45 to 1447.0, 46 to 5150.0, 47 to 5855.0, 48 to 3550.0, 49 to 3550.0, 50 to 1432.0,
        51 to 1427.0, 52 to 3300.0, 53 to 2483.5, 65 to 2110.0, 66 to 2110.0, 67 to 738.0, 68 to 753.0, 69 to 2570.0,
        70 to 1995.0, 71 to 617.0, 72 to 461.0, 73 to 460.0, 74 to 1475.0, 75 to 1432.0, 76 to 1427.0, 85 to 728.0,
        87 to 420.0, 88 to 422.0,
    )

    /** LTE 频段号 → 下行 EARFCN 的起点 N_Offs-DL。和 [CellularMath.lteBandOf] 用的是同一张表（单元测试对齐）。 */
    private val LTE_DL_OFFSET: Map<Int, Int> = mapOf(
        1 to 0, 2 to 600, 3 to 1200, 4 to 1950, 5 to 2400, 6 to 2650, 7 to 2750, 8 to 3450, 9 to 3800, 10 to 4150,
        11 to 4750, 12 to 5010, 13 to 5180, 14 to 5280, 17 to 5730, 18 to 5850, 19 to 6000, 20 to 6150, 21 to 6450,
        22 to 6600, 23 to 7500, 24 to 7700, 25 to 8040, 26 to 8690, 27 to 9040, 28 to 9210, 29 to 9660, 30 to 9770,
        31 to 9870, 32 to 9920, 33 to 36_000, 34 to 36_200, 35 to 36_350, 36 to 36_950, 37 to 37_550, 38 to 37_750,
        39 to 38_250, 40 to 38_650, 41 to 39_650, 42 to 41_590, 43 to 43_590, 44 to 45_590, 45 to 46_590, 46 to 46_790,
        47 to 54_540, 48 to 55_240, 49 to 56_740, 50 to 58_240, 51 to 59_090, 52 to 59_140, 53 to 60_140, 65 to 65_536,
        66 to 66_436, 67 to 67_336, 68 to 67_536, 69 to 67_836, 70 to 68_336, 71 to 68_586, 72 to 68_936, 73 to 68_986,
        74 to 69_036, 75 to 69_466, 76 to 70_316, 85 to 70_366, 87 to 70_546, 88 to 70_596,
    )

    /** 有下行频率表的 LTE 频段（单元测试用来和 [CellularMath.lteBandOf] 对齐）。 */
    internal val lteBands: Set<Int> get() = LTE_DL_LOW.keys

    /** 下行 EARFCN 的起点（单元测试用）。 */
    internal fun lteOffset(band: Int): Int? = LTE_DL_OFFSET[band]

    /** F_DL = F_DL_low + 0.1 ×（N_DL − N_Offs-DL）。 */
    fun lteDownlinkMhz(earfcn: Int): Double? {
        val band = CellularMath.lteBandOf(earfcn) ?: return null
        val low = LTE_DL_LOW[band] ?: return null
        val offset = LTE_DL_OFFSET[band] ?: return null
        return round1(low + 0.1 * (earfcn - offset))
    }

    // ── NR ──

    /**
     * NR-ARFCN → 频率（MHz），3GPP TS 38.104 的全局频率栅格，上下行通用：
     * 0–599 999 每格 5 kHz；600 000–2 016 666 从 3000 MHz 起每格 15 kHz；2 016 667–3 279 165 从 24 250.08 MHz 起每格 60 kHz。
     */
    fun nrMhz(arfcn: Int): Double? = when (arfcn) {
        in 0 until 600_000 -> round3(arfcn * 0.005)
        in 600_000 until 2_016_667 -> round3(3000.0 + 0.015 * (arfcn - 600_000))
        in 2_016_667..3_279_165 -> round3(24_250.08 + 0.06 * (arfcn - 2_016_667))
        else -> null
    }

    // ── WCDMA ──

    /** （频段号，下行 UARFCN 范围，频率偏移 MHz），3GPP TS 25.101 表 5.2。F = 偏移 + UARFCN / 5。按表的顺序找第一个。 */
    private val UTRA_DL: List<Triple<Int, IntRange, Double>> = listOf(
        Triple(1, 10_562..10_838, 0.0),
        Triple(2, 9662..9938, 0.0),
        Triple(3, 1162..1513, 1575.0),
        Triple(4, 1537..1738, 1805.0),
        Triple(5, 4357..4458, 0.0),
        Triple(7, 2237..2563, 2175.0),
        Triple(8, 2937..3088, 340.0),
        Triple(9, 9237..9387, 0.0),
        Triple(10, 3112..3388, 1490.0),
        Triple(11, 3712..3787, 736.0),
        Triple(19, 712..763, 735.0),
        Triple(20, 4512..4638, -109.0),
        Triple(21, 862..912, 1326.0),
    )

    fun utraBandOf(uarfcn: Int): Int? = UTRA_DL.firstOrNull { uarfcn in it.second }?.first

    fun utraDownlinkMhz(uarfcn: Int): Double? {
        val row = UTRA_DL.firstOrNull { uarfcn in it.second } ?: return null
        return round1(row.third + uarfcn / 5.0)
    }

    // ── TD-SCDMA ──

    /** TD-SCDMA：F = UARFCN / 5（上下行同频）。 */
    fun tdscdmaMhz(uarfcn: Int): Double? = (uarfcn / 5.0).takeIf { it in 1800.0..2700.0 }?.let(::round1)

    /** 国内 TD-SCDMA 的三个频段：A（2010–2025 MHz）、F（1880–1920 MHz）、E（2300–2400 MHz）。 */
    fun tdscdmaBandOf(uarfcn: Int): String? {
        val f = uarfcn / 5.0
        return when {
            f in 2010.0..2025.0 -> "A"
            f in 1880.0..1920.0 -> "F"
            f in 2300.0..2400.0 -> "E"
            else -> null
        }
    }

    // ── GSM ──

    /**
     * GSM 下行频率（MHz），3GPP TS 45.005：
     * 0–124 和 955–1023 是 900 MHz（P / E / R-GSM），128–251 是 850 MHz，811–885 是 DCS 1800。
     * 512–810 在 DCS 1800 和 PCS 1900 里都有，系统不报告是哪一个，返回 null。
     */
    fun gsmDownlinkMhz(arfcn: Int): Double? = when (arfcn) {
        in 0..124 -> round1(935.0 + 0.2 * arfcn)
        in 955..1023 -> round1(935.0 + 0.2 * (arfcn - 1024))
        in 128..251 -> round1(869.2 + 0.2 * (arfcn - 128))
        in 811..885 -> round1(1805.2 + 0.2 * (arfcn - 512))
        else -> null
    }

    fun gsmBandOf(arfcn: Int): String? = when (arfcn) {
        in 0..124, in 955..1023 -> "GSM 900"
        in 128..251 -> "GSM 850"
        in 811..885 -> "DCS 1800"
        else -> null
    }

    /** 频率文字：去掉多余的 0，「1815」「2496.5」「3549.96」。 */
    fun mhzText(mhz: Double): String {
        val r = round3(mhz)
        return if (r == Math.rint(r)) r.toLong().toString() else r.toBigDecimal().stripTrailingZeros().toPlainString()
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0
}
