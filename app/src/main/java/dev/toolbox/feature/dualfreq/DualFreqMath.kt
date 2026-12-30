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
 * 从一个历元的观测量里配出双频对（只看这一个历元，没有记忆）：见 [DualPairer]。
 */
fun dualPairs(observations: List<GnssObservation>): List<FreqPair> = DualPairer().pairs(observations)

/**
 * 逐历元配双频对：每颗星取低频档一条、高频档一条，两条都要有伪距。按卫星编号排序，顺序每次一样。
 *
 * - 伪距差：同一颗星同一个频段出现多条（I / Q 两路分开报）时，取这一历元载噪比高的。
 * - 载波相位差：每颗星固定用选定的那两路（频段 + 码）。I / Q 两路的 ADR 差一个常数（常是四分之一周，
 *   L1 上约 4.8 cm，低于弧段的跳变阈值），历元之间换路会让相位差凭空跳一截而弧段不断。
 *   选定的一路这一历元缺了或不能用，相位差为 null（弧段在这里断开），并且忘掉选择；
 *   下一次重新挑（载波相位能用的优先，再按载噪比），反正弧段已经从头开始。
 *
 * 纯类，不是线程安全的，只在一个协程里用。
 */
class DualPairer {
    private data class Signal(val band: String, val codeType: String?) {
        fun find(list: List<GnssObservation>): GnssObservation? =
            list.strongestSignal { it.codeType == codeType && bandOf(it.constellationType, it.carrierFrequencyHz) == band }
    }

    private class Lock(val low: Signal, val high: Signal)

    private val locks = HashMap<Int, Lock>()

    fun reset() = locks.clear()

    fun pairs(observations: List<GnssObservation>): List<FreqPair> =
        pairs(groupSignals(observations))

    internal fun pairs(groups: Map<Int, List<GnssObservation>>): List<FreqPair> {
        val result = ArrayList<FreqPair>(groups.size)
        for ((key, list) in groups) pair(key, list)?.let(result::add)
        result.sortBy { it.key }
        return result
    }

    private fun pair(key: Int, list: List<GnssObservation>): FreqPair? {
        var lo: GnssObservation? = null
        var hi: GnssObservation? = null
        for (o in list) {
            if (o.pseudorangeMeters?.isFinite() != true) continue
            when (bandOf(o.constellationType, o.carrierFrequencyHz)) {
                in LOW_BANDS -> if (lo == null || o.cn0DbHz.compareTo(lo.cn0DbHz) > 0) lo = o
                in HIGH_BANDS -> if (hi == null || o.cn0DbHz.compareTo(hi.cn0DbHz) > 0) hi = o
            }
        }
        val low = lo ?: return null
        val high = hi ?: return null
        val p1 = low.pseudorangeMeters ?: return null
        val p5 = high.pseudorangeMeters ?: return null
        val lock = locks[key] ?: Lock(
            low = signalOf(phaseCandidate(list, LOW_BANDS) ?: low),
            high = signalOf(phaseCandidate(list, HIGH_BANDS) ?: high),
        )
        val lowPhase = lock.low.find(list)?.takeIf(::hasUsablePhase)
        val highPhase = lock.high.find(list)?.takeIf(::hasUsablePhase)
        val gfPhase = if (lowPhase != null && highPhase != null) lowPhase.adrMeters - highPhase.adrMeters else null
        if (gfPhase != null) locks[key] = lock else locks.remove(key)
        return FreqPair(
            constellationType = low.constellationType,
            svid = low.svid,
            lowBand = bandOf(low.constellationType, low.carrierFrequencyHz),
            highBand = bandOf(high.constellationType, high.carrierFrequencyHz),
            gfCodeMeters = p5 - p1,
            gfPhaseMeters = gfPhase,
        )
    }

    /** 挑载波相位用哪一路：能用的优先，再按载噪比。 */
    private fun phaseCandidate(list: List<GnssObservation>, bands: Set<String>): GnssObservation? =
        list.filter { bandOf(it.constellationType, it.carrierFrequencyHz) in bands }
            .maxWithOrNull(compareBy<GnssObservation> { hasUsablePhase(it) }.thenBy { it.cn0DbHz })

    private fun signalOf(o: GnssObservation) = Signal(bandOf(o.constellationType, o.carrierFrequencyHz), o.codeType)
}

/** 同一历元的双频配对、位移和能力判断只按卫星分一次组。 */
internal fun groupSignals(observations: List<GnssObservation>) =
    observations.groupBy { satelliteKey(it.constellationType, it.svid) }

/** 选最强且符合指定信号的观测量，同分留先来的。 */
internal inline fun List<GnssObservation>.strongestSignal(
    matches: (GnssObservation) -> Boolean,
): GnssObservation? {
    var best: GnssObservation? = null
    for (o in this) {
        if (matches(o) && (best == null || o.cn0DbHz.compareTo(best.cn0DbHz) > 0)) best = o
    }
    return best
}

/** 低频档的频段名（给「每颗星取一条载波相位，优先 L1 档」用）。 */
fun isLowBand(band: String): Boolean = band in LOW_BANDS
