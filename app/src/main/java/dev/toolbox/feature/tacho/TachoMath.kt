package dev.toolbox.feature.tacho

import dev.toolbox.feature.sound.SoundMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 频谱里一条明显高出底噪的谱线。
 *
 * @property frequencyHz 抛物线插值后的频率。
 * @property prominenceDb 比所在那一块的底噪（中位数）高多少。
 * @property harmonics 它的 2 到 5 倍处有几个也是谱线（0..4）。
 * @property score 排序用的分数：[prominenceDb] 加上每个倍频 [TachoMath.HARMONIC_BONUS_DB]。
 * @property nearMains 离 50 Hz 或 60 Hz 的整数倍很近，像电源嗡声（[TachoMath.isNearMains]）。
 */
data class SpectralLine(
    val frequencyHz: Double,
    val prominenceDb: Double,
    val harmonics: Int,
    val score: Double,
    val nearMains: Boolean,
)

/** 转动的机器每转一圈响几次怎么算：叶片（每片一次）、四冲程（每缸两转点一次火）、二冲程（每缸每转一次）。 */
enum class TachoKind(val minCount: Int, val maxCount: Int) {
    BLADES(1, 24),
    FOUR_STROKE(1, 12),
    TWO_STROKE(1, 12),
}

/** 声学转速表的纯计算：找谱线、每转次数、换算、格式化。不碰 Android，全部有单元测试。 */
object TachoMath {
    /** 只在这个范围里找谱线：再低是次声和直流的残余，再高的机器声没有意义。 */
    const val MIN_LINE_HZ = 20.0
    const val MAX_LINE_HZ = 10_000.0

    /** 底噪按这么多个 bin 一块取中位数：一条谱线只占几个 bin，中位数不受它影响，又跟得上底噪随频率的起伏。 */
    const val FLOOR_BLOCK_BINS = 64

    /** 比底噪高这么多才算谱线。 */
    const val MIN_PROMINENCE_DB = 10.0

    /** 局部最大的判断范围：两侧各几个 bin。Hann 窗主瓣是 ±2 个 bin，再多一个免得主瓣的肩膀被当成另一条。 */
    const val PEAK_HALF_WIDTH_BINS = 3

    /** 先按突出程度留这么多个候选，再数倍频、排分数。 */
    const val MAX_CANDIDATES = 12

    /** 最后交给页面的谱线条数。 */
    const val MAX_LINES = 5

    /** 每个倍频给的加分。真的转动声常带一串倍频，电源嗡声以外的孤立噪声峰一般没有。 */
    const val HARMONIC_BONUS_DB = 3.0

    /** 数倍频时看到第几倍。 */
    const val MAX_HARMONIC = 5

    /** 倍频的容差：至少 2 个 bin，频率高了按 1 % 放宽（转速稍有起伏时高次倍频会散开）。 */
    const val HARMONIC_TOLERANCE_BINS = 2.0
    const val HARMONIC_TOLERANCE_RATIO = 0.01

    /** 「像电源嗡声」：离 50 / 60 Hz 的整数倍不超过这么多，而且不高于 [MAINS_MAX_HZ]。 */
    const val MAINS_TOLERANCE_HZ = 0.5
    const val MAINS_MAX_HZ = 650.0

    /**
     * 在（平均过的）单边功率谱 [power] 里找谱线：底噪按块取中位数；候选是局部最大且比底噪高 [MIN_PROMINENCE_DB] 的 bin，
     * 按突出程度留 [MAX_CANDIDATES] 个；每个候选数倍频、算分数；取分数最高的 [MAX_LINES] 条，按频率从低到高返回。
     * 单次的功率谱起伏大，噪声里会冒出假的谱线，所以输入要先平均几次。
     */
    fun findLines(power: DoubleArray, binHz: Double): List<SpectralLine> {
        if (binHz <= 0.0 || power.size < 2 * PEAK_HALF_WIDTH_BINS + 2) return emptyList()
        val blocks = (power.size + FLOOR_BLOCK_BINS - 1) / FLOOR_BLOCK_BINS
        val floors = DoubleArray(blocks) { b ->
            val from = b * FLOOR_BLOCK_BINS
            median(power, from, min(power.size, from + FLOOR_BLOCK_BINS))
        }
        val first = max(PEAK_HALF_WIDTH_BINS + 1, ceil(MIN_LINE_HZ / binHz).toInt())
        val last = min(power.size - 1 - PEAK_HALF_WIDTH_BINS, floor(MAX_LINE_HZ / binHz).toInt())
        val threshold = 10.0.pow(MIN_PROMINENCE_DB / 10)

        class Candidate(val bin: Int, val prominenceDb: Double)
        val candidates = ArrayList<Candidate>()
        for (k in first..last) {
            val floorPower = floors[k / FLOOR_BLOCK_BINS]
            if (floorPower <= 0.0) continue
            val p = power[k]
            if (p < floorPower * threshold) continue
            if (!isLocalMax(power, k)) continue
            candidates += Candidate(k, 10 * log10(p / floorPower))
        }
        val top = candidates.sortedByDescending { it.prominenceDb }.take(MAX_CANDIDATES)
        val freqs = DoubleArray(top.size) { SoundMath.interpolatedPeakHz(power, top[it].bin, binHz.toFloat()).toDouble() }
        val lines = top.mapIndexed { i, c ->
            val f = freqs[i]
            val harmonics = (2..MAX_HARMONIC).count { h ->
                val target = h * f
                val tolerance = max(HARMONIC_TOLERANCE_BINS * binHz, HARMONIC_TOLERANCE_RATIO * target)
                freqs.indices.any { j -> j != i && abs(freqs[j] - target) <= tolerance }
            }
            SpectralLine(
                frequencyHz = f,
                prominenceDb = c.prominenceDb,
                harmonics = harmonics,
                score = c.prominenceDb + HARMONIC_BONUS_DB * harmonics,
                nearMains = isNearMains(f),
            )
        }
        return lines.sortedByDescending { it.score }.take(MAX_LINES).sortedBy { it.frequencyHz }
    }

    /** [k] 是两侧各 [PEAK_HALF_WIDTH_BINS] 个 bin 里的最大值；一样大时左边那个算。 */
    private fun isLocalMax(power: DoubleArray, k: Int): Boolean {
        val p = power[k]
        for (j in k - PEAK_HALF_WIDTH_BINS..k + PEAK_HALF_WIDTH_BINS) {
            if (j == k) continue
            if (power[j] > p || (power[j] == p && j < k)) return false
        }
        return true
    }

    /** 离 50 Hz 或 60 Hz 的最近整数倍不超过 [MAINS_TOLERANCE_HZ]，并且不高于 [MAINS_MAX_HZ]。 */
    fun isNearMains(hz: Double): Boolean {
        if (hz <= 0.0 || hz > MAINS_MAX_HZ) return false
        return nearMultiple(hz, 50.0) || nearMultiple(hz, 60.0)
    }

    private fun nearMultiple(hz: Double, base: Double): Boolean {
        val n = (hz / base).roundToLong()
        return n >= 1 && abs(hz - n * base) <= MAINS_TOLERANCE_HZ
    }

    /** 每转一圈响几次。四冲程每缸两转点一次火，所以是缸数的一半。 */
    fun eventsPerRev(kind: TachoKind, count: Int): Double = when (kind) {
        TachoKind.BLADES -> count.toDouble()
        TachoKind.FOUR_STROKE -> count / 2.0
        TachoKind.TWO_STROKE -> count.toDouble()
    }

    /** 把数夹进这一种的范围（换种类时用）。 */
    fun clampCount(kind: TachoKind, count: Int): Int = count.coerceIn(kind.minCount, kind.maxCount)

    /** 谱线频率 → 每分钟转数。 */
    fun rpm(lineHz: Double, eventsPerRev: Double): Double = lineHz * 60.0 / eventsPerRev

    /** 一个 bin 折成多少转每分：读数的粗细。 */
    fun stepRpm(binHz: Double, eventsPerRev: Double): Double = rpm(binHz, eventsPerRev)

    /** 转速取整。 */
    fun formatRpm(rpm: Double): String = rpm.roundToLong().toString()

    /** 谱线频率，一位小数。 */
    fun formatHz(hz: Double): String = String.format(Locale.ROOT, "%.1f", hz)

    /** 每转次数：整数不带小数，四冲程奇数缸是半数（「0.5」「1.5」）。 */
    fun formatEvents(events: Double): String =
        if (events == floor(events)) events.toLong().toString() else String.format(Locale.ROOT, "%.1f", events)

    /** 每秒转数，两位小数。 */
    fun formatRps(rpm: Double): String = String.format(Locale.ROOT, "%.2f", rpm / 60.0)

    /** [values] 下标 [from] 到 [to]（不含）的中位数。 */
    private fun median(values: DoubleArray, from: Int, to: Int): Double {
        val part = values.copyOfRange(from, to)
        part.sort()
        val mid = part.size / 2
        return if (part.size % 2 == 1) part[mid] else (part[mid - 1] + part[mid]) / 2
    }
}
