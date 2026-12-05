package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.adrStateOf
import dev.toolbox.core.source.gnss.bandOf

/*
 * 双频的基本换算：两个频点的伪距差、载波相位差 → 电离层总电子含量（TEC）。
 *
 * 电离层延迟和频率的平方成反比：L1 上的延迟是 40.3 × TEC / f1²（米，TEC 单位是电子数每平方米）。
 * 伪距被推迟、载波相位被提前，两者大小相同。所以：
 * - 伪距差 P5 − P1 = 40.3 × TEC × (1/f5² − 1/f1²)，几何距离、两边共同的钟差全部消掉；
 * - 相位差 ADR1 − ADR5 是同一个量（同号），只差一个未知的常数（整周模糊度和硬件时延），但噪声小两个数量级。
 * 1 TECU = 1e16 电子 / 平方米。
 */
object DualFreqMath {
    /** L1 / E1 / B1C 的载波频率（Hz）。 */
    const val F1_HZ: Double = 1575.42e6

    /** L5 / E5a / B2a 的载波频率（Hz）。 */
    const val F5_HZ: Double = 1176.45e6

    /** γ = (f1 / f5)²：同样的 TEC 在 L5 上的延迟是 L1 上的 γ 倍。 */
    const val GAMMA: Double = (F1_HZ / F5_HZ) * (F1_HZ / F5_HZ)

    /** 两频点的距离差 1 米对应多少 TECU：f1² f5² / (40.3e16 × (f1² − f5²))，约 7.76。 */
    const val TECU_PER_METER: Double =
        F1_HZ * F1_HZ * F5_HZ * F5_HZ / (40.3e16 * (F1_HZ * F1_HZ - F5_HZ * F5_HZ))

    /** 距离差（米）→ 斜路径 TEC（TECU）。 */
    fun tecu(geometryFreeMeters: Double): Double = geometryFreeMeters * TECU_PER_METER

    /** 距离差（米）→ L1 上多走的路（米）：P5 − P1 = (γ − 1) × L1 延迟。 */
    fun l1DelayMeters(geometryFreeMeters: Double): Double = geometryFreeMeters / (GAMMA - 1.0)
}

/** 低频点那一档：L1（GPS、QZSS、SBAS）、E1（Galileo）、B1C（北斗）。 */
private val LOW_BANDS = setOf("L1", "E1", "B1C")

/** 高频点那一档：L5、E5a、B2a，中心频率都是 1176.45 MHz。 */
private val HIGH_BANDS = setOf("L5", "E5a", "B2a")

/** 一颗卫星在一个历元的编号：星座 × 1000 + 编号，在一个页面里唯一。 */
fun satelliteKey(constellationType: Int, svid: Int): Int = constellationType * 1000 + svid

/** 这条观测量的载波相位这一刻能不能用：状态是「有效」（不带重置、周跳）而且数值有限。 */
fun hasUsablePhase(o: GnssObservation): Boolean = adrStateOf(o.adrState) == AdrState.VALID && o.adrMeters.isFinite()

/**
 * 同一颗卫星同一历元的一对双频观测量。
 *
 * @property gfCodeMeters 伪距差 P5 − P1（米），无几何、无钟差。
 * @property gfPhaseMeters 载波相位差 ADR1 − ADR5（米），和伪距差同号、差一个常数；任一条的载波相位不能用时为 null。
 */
data class FreqPair(
    val constellationType: Int,
    val svid: Int,
    val lowBand: String,
    val highBand: String,
    val gfCodeMeters: Double,
    val gfPhaseMeters: Double?,
) {
    val key: Int get() = satelliteKey(constellationType, svid)
}

/**
 * 从一个历元的观测量里配出双频对：每颗星取低频档一条、高频档一条，两条都要有伪距。
 * 同一颗星同一个频段出现多条（I / Q 两路分开报）时留载噪比高的。按卫星编号排序，顺序每次一样。
 */
fun dualPairs(observations: List<GnssObservation>): List<FreqPair> =
    observations
        .filter { it.pseudorangeMeters?.isFinite() == true }
        .groupBy { satelliteKey(it.constellationType, it.svid) }
        .toSortedMap()
        .mapNotNull { (_, list) ->
            val byBand = list.groupBy { bandOf(it.constellationType, it.carrierFrequencyHz) }
            val low = byBand.filterKeys { it in LOW_BANDS }.values.flatten().maxByOrNull { it.cn0DbHz }
            val high = byBand.filterKeys { it in HIGH_BANDS }.values.flatten().maxByOrNull { it.cn0DbHz }
            if (low == null || high == null) return@mapNotNull null
            val p1 = low.pseudorangeMeters ?: return@mapNotNull null
            val p5 = high.pseudorangeMeters ?: return@mapNotNull null
            FreqPair(
                constellationType = low.constellationType,
                svid = low.svid,
                lowBand = bandOf(low.constellationType, low.carrierFrequencyHz),
                highBand = bandOf(high.constellationType, high.carrierFrequencyHz),
                gfCodeMeters = p5 - p1,
                gfPhaseMeters = if (hasUsablePhase(low) && hasUsablePhase(high)) low.adrMeters - high.adrMeters else null,
            )
        }

/** 低频档的频段名（给「每颗星取一条载波相位，优先 L1 档」用）。 */
fun isLowBand(band: String): Boolean = band in LOW_BANDS
