package dev.toolbox.feature.timegrapher

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一次分析的结果。
 *
 * @property bph 摆频（次/时）。
 * @property autoDetected 摆频是自动认出来的（不是手动选的）。
 * @property rateSecondsPerDay 日差：正数是走快。
 * @property beatErrorMs 偏振：「嘀→嗒」和「嗒→嘀」两种间隔之差的一半。
 * @property amplitudeDegrees 摆幅；嘀嗒声里分辨不出解锁和落下那两下时为 null。
 * @property beats 用上的嘀嗒声数；[spanSeconds] 它们跨了多久。
 * @property jitterMs 每一声相对拟合直线的偏差（均方根），越小越稳。
 * @property plotIndex / [plotMs] / [plotOdd] 走时记录的点：第几声（相对最后一声）、相对标称节拍的偏差（ms，减去了平均值）、
 *   是不是奇数声（嘀、嗒分两列）。
 */
class TickAnalysis(
    val bph: Int,
    val autoDetected: Boolean,
    val rateSecondsPerDay: Double,
    val beatErrorMs: Double,
    val amplitudeDegrees: Double?,
    val beats: Int,
    val spanSeconds: Double,
    val jitterMs: Double,
    val plotIndex: IntArray,
    val plotMs: FloatArray,
    val plotOdd: BooleanArray,
)

/**
 * 校表仪的计算：认摆频、拟合节拍、算日差 / 偏振 / 摆幅。纯函数，单元测试用合成嘀嗒序列验证。
 *
 * - **摆频**：常见的 [STANDARD_BPH]。对每一个候选 B（一声 T = 3600 / B 秒），在 ±[MAX_RATE_FRACTION] 的范围里扫周期，
 *   算所有嘀嗒时刻在这个周期上的相位一致程度（单位向量和的长度 / 个数，1 是完全对齐）。
 *   真的摆频一定对得上；它的两倍（周期一半）也对得上（每两格有一声），所以自动时取「对得上的里面摆频最低的」。
 *   18000 和 36000 正好差两倍：36000 的表要是每隔一声都听不到，会被认成 18000，这时手动选。
 * - **节拍拟合**：按周期给每一声编号，嘀（偶数）和嗒（奇数）各一条直线、斜率相同：t = aₚ + k·T。
 *   日差 = (T标称 / T − 1) × 86400；偏振 = |a嗒 − a嘀|（两种间隔之差的一半）。偏差超过 4 倍 MAD 的点剔掉再拟合一次。
 * - **摆幅**：把嘀、嗒各自的包络按起点对齐平均，找第一下（解锁）和最后一下（落下）的时间差 Δt，
 *   摆幅 A = 提升角 / (2·sin(π·Δt / 摆动周期))，摆动周期 = 两声 = 2T。只在 Δt 落在摆幅 [MIN_AMPLITUDE]–[MAX_AMPLITUDE] 对应的范围里时给。
 */
object TimegrapherMath {
    val STANDARD_BPH = intArrayOf(18_000, 19_800, 21_600, 25_200, 28_800, 36_000)

    /** 日差最多 ±1.2 %（约 ±1000 秒/天）。 */
    const val MAX_RATE_FRACTION = 0.012

    /** 相位一致程度至少这么多才算听出了节拍。 */
    const val MIN_LOCK = 0.5

    /** 自动认摆频时，和最好的那个比，至少这么多才算「也对得上」。 */
    const val LOCK_RATIO = 0.8

    const val MIN_BEATS = 12
    const val MIN_SPAN_SECONDS = 2.5
    const val MIN_PER_PARITY = 4

    const val DEFAULT_LIFT_ANGLE = 52.0
    const val MIN_LIFT_ANGLE = 38.0
    const val MAX_LIFT_ANGLE = 60.0

    const val MIN_AMPLITUDE = 130.0
    const val MAX_AMPLITUDE = 360.0

    /** 走时记录最多画多少声。 */
    const val PLOT_BEATS = 120

    /**
     * @param samples 每一声起点的采样序号（升序）。
     * @param peaks 每一声的峰值，编号重了时留大的。
     * @param snippets 每一声的包络片段（同 [Beat.snippet]），可以是空列表（不算摆幅）。
     * @param sampleRate 输入采样率；[envelopeRate] 包络采样率。
     * @param nominalBph 手动选的摆频；null 时自动认。
     */
    fun analyze(
        samples: DoubleArray,
        peaks: FloatArray,
        snippets: List<FloatArray>,
        sampleRate: Int,
        envelopeRate: Double,
        nominalBph: Int?,
        liftAngle: Double = DEFAULT_LIFT_ANGLE,
    ): TickAnalysis? {
        val n = samples.size
        if (n < MIN_BEATS || sampleRate <= 0) return null
        val t0 = samples[0]
        val times = DoubleArray(n) { (samples[it] - t0) / sampleRate }
        val span = times[n - 1]
        if (span < MIN_SPAN_SECONDS) return null

        // ---- 摆频 ----
        val candidates = if (nominalBph != null) intArrayOf(nominalBph) else STANDARD_BPH
        val locks = candidates.map { bph -> scan(times, 3600.0 / bph, span) }
        val best = locks.maxOf { it.lock }
        if (best < MIN_LOCK) return null
        val chosenIndex = candidates.indices
            .filter { locks[it].lock >= max(MIN_LOCK, LOCK_RATIO * best) }
            .minBy { candidates[it] }
        val bph = candidates[chosenIndex]
        val nominal = 3600.0 / bph
        val period = locks[chosenIndex].period

        // ---- 编号（同一个编号只留最响的一声） ----
        val byIndex = LinkedHashMap<Long, Int>()
        for (i in 0 until n) {
            val k = (times[i] / period).roundToLong()
            val prev = byIndex[k]
            if (prev == null || peaks[i] > peaks[prev]) byIndex[k] = i
        }
        var used = byIndex.entries.map { it.key to it.value }
        var fit = fitParities(used, times) ?: return null
        // 离格子太远的（编号之间的杂音）和偏差过大的剔掉，再拟合一次
        val limit = max(OUTLIER_MADS * 1.4826 * fit.mad, MIN_OUTLIER_SECONDS)
        val kept = used.filter { (k, i) -> abs(fit.residual(k, times[i])) <= min(limit, nominal / 4) }
        if (kept.size < used.size) {
            used = kept
            fit = fitParities(used, times) ?: return null
        }

        val rate = (nominal / fit.period - 1.0) * SECONDS_PER_DAY

        // ---- 摆幅、偏振的修正：嘀、嗒各自的平均包络 ----
        var beatError = abs(fit.offsetOdd - fit.offsetEven)
        var amplitude: Double? = null
        if (snippets.size == n) {
            // 和 TickDetector 截片段时的取整一致
            val lead = max(1, (TickDetector.SNIPPET_LEAD_SECONDS * envelopeRate).roundToInt())
            val even = averageSnippets(used.filter { it.first % 2 == 0L }.map { snippets[it.second] })
            val odd = averageSnippets(used.filter { it.first % 2 != 0L }.map { snippets[it.second] })
            val shapeEven = even?.let { pulseTimes(it, lead, envelopeRate, nominal, liftAngle) }
            val shapeOdd = odd?.let { pulseTimes(it, lead, envelopeRate, nominal, liftAngle) }
            if (shapeEven != null && shapeOdd != null) {
                // 起点按包络的 30 % 定，嘀、嗒的第一下不一样响时会差一点；改用平均包络上的解锁时刻
                beatError = abs((fit.offsetOdd + shapeOdd.unlock) - (fit.offsetEven + shapeEven.unlock))
            }
            val amplitudes = listOfNotNull(shapeEven, shapeOdd).mapNotNull { amplitude(it, nominal, liftAngle) }
            if (amplitudes.isNotEmpty()) amplitude = amplitudes.average()
        }

        // ---- 走时记录 ----
        val last = used.takeLast(PLOT_BEATS)
        val kLast = last.last().first
        val kFirst = last.first().first
        val tFirst = times[last.first().second]
        val raw = DoubleArray(last.size) { j ->
            val (k, i) = last[j]
            (times[i] - tFirst - (k - kFirst) * nominal) * 1000.0
        }
        val mean = raw.average()

        return TickAnalysis(
            bph = bph,
            autoDetected = nominalBph == null,
            rateSecondsPerDay = rate,
            beatErrorMs = beatError * 1000.0,
            amplitudeDegrees = amplitude,
            beats = used.size,
            spanSeconds = times[used.last().second] - times[used.first().second],
            jitterMs = fit.rms * 1000.0,
            plotIndex = IntArray(last.size) { (last[it].first - kLast).toInt() },
            plotMs = FloatArray(last.size) { (raw[it] - mean).toFloat() },
            plotOdd = BooleanArray(last.size) { last[it].first % 2 != 0L },
        )
    }

    /** 由节拍周期和解锁到落下的时间差算摆幅（度）。超出 [MIN_AMPLITUDE]–[MAX_AMPLITUDE] 时为 null。 */
    fun amplitudeFromDelay(delaySeconds: Double, beatSeconds: Double, liftAngle: Double): Double? {
        if (delaySeconds <= 0 || beatSeconds <= 0) return null
        val s = sin(PI * delaySeconds / (2 * beatSeconds))
        if (s <= 0) return null
        val a = liftAngle / (2 * s)
        return a.takeIf { it in MIN_AMPLITUDE..MAX_AMPLITUDE }
    }

    /** 摆幅为 [amplitude] 时解锁到落下的时间差（秒）。 */
    fun delayForAmplitude(amplitude: Double, beatSeconds: Double, liftAngle: Double): Double =
        2 * beatSeconds / PI * asin((liftAngle / (2 * amplitude)).coerceIn(-1.0, 1.0))

    /** 日差（秒/天）换算成节拍周期。 */
    fun periodForRate(bph: Int, rateSecondsPerDay: Double): Double = 3600.0 / bph / (1 + rateSecondsPerDay / SECONDS_PER_DAY)

    // ---------------------------------------------------------------

    private class Lock(val period: Double, val lock: Double)

    /** 在 T·(1 ± 1.2 %) 里扫周期，返回相位最一致的那个。 */
    private fun scan(times: DoubleArray, nominal: Double, span: Double): Lock {
        // 步长：整段时间上相位最多差 0.4 弧度
        val step = 0.4 * nominal / (2 * PI * span)
        val steps = (MAX_RATE_FRACTION / step).toInt() + 1
        var bestPeriod = nominal
        var bestLock = -1.0
        for (s in -steps..steps) {
            val period = nominal * (1 + s * step)
            val z = coherence(times, period)
            if (z > bestLock) {
                bestLock = z
                bestPeriod = period
            }
        }
        // 在最好的一格两边再细扫一遍
        val fine = step / 8
        val center = bestPeriod
        for (s in -8..8) {
            val period = center * (1 + s * fine)
            val z = coherence(times, period)
            if (z > bestLock) {
                bestLock = z
                bestPeriod = period
            }
        }
        return Lock(bestPeriod, bestLock)
    }

    private fun coherence(times: DoubleArray, period: Double): Double {
        var re = 0.0
        var im = 0.0
        val w = 2 * PI / period
        for (t in times) {
            re += cos(w * t)
            im += sin(w * t)
        }
        return hypot(re, im) / times.size
    }

    private class ParityFit(
        val period: Double,
        val offsetEven: Double,
        val offsetOdd: Double,
        val mad: Double,
        val rms: Double,
    ) {
        fun residual(k: Long, t: Double): Double = t - (if (k % 2 == 0L) offsetEven else offsetOdd) - k * period
    }

    /** 嘀、嗒各一条直线、斜率相同的最小二乘。两边都要有至少 [MIN_PER_PARITY] 声。 */
    private fun fitParities(beats: List<Pair<Long, Int>>, times: DoubleArray): ParityFit? {
        val even = beats.filter { it.first % 2 == 0L }
        val odd = beats.filter { it.first % 2 != 0L }
        if (even.size < MIN_PER_PARITY || odd.size < MIN_PER_PARITY) return null
        fun means(group: List<Pair<Long, Int>>): Pair<Double, Double> =
            group.sumOf { it.first.toDouble() } / group.size to group.sumOf { times[it.second] } / group.size
        val (kEven, tEven) = means(even)
        val (kOdd, tOdd) = means(odd)
        var sxy = 0.0
        var sxx = 0.0
        for ((k, i) in even) {
            sxy += (k - kEven) * (times[i] - tEven)
            sxx += (k - kEven) * (k - kEven)
        }
        for ((k, i) in odd) {
            sxy += (k - kOdd) * (times[i] - tOdd)
            sxx += (k - kOdd) * (k - kOdd)
        }
        if (sxx <= 0) return null
        val period = sxy / sxx
        val aEven = tEven - period * kEven
        val aOdd = tOdd - period * kOdd
        val residuals = beats.map { (k, i) -> times[i] - (if (k % 2 == 0L) aEven else aOdd) - k * period }
        val sorted = residuals.map { abs(it) }.sorted()
        val mad = sorted[sorted.size / 2]
        val rms = sqrt(residuals.sumOf { it * it } / residuals.size)
        return ParityFit(period, aEven, aOdd, mad, rms)
    }

    private fun averageSnippets(group: List<FloatArray>): FloatArray? {
        if (group.size < MIN_PER_PARITY) return null
        val length = group.minOf { it.size }
        val out = FloatArray(length)
        for (s in group) for (i in 0 until length) out[i] += s[i]
        for (i in 0 until length) out[i] /= group.size
        return out
    }

    /** 平均包络上的解锁、落下两个时刻（秒，相对片段里的起点；解锁一般是 0 或略早）。 */
    private class PulseTimes(val unlock: Double, val drop: Double?)

    /**
     * @param lead 片段里起点前有多少格。
     * @param beatSeconds 标称的一声多长；[liftAngle] 提升角。两者决定落下那一下该在什么时间窗里找。
     */
    private fun pulseTimes(env: FloatArray, lead: Int, envelopeRate: Double, beatSeconds: Double, liftAngle: Double): PulseTimes? {
        if (env.size <= lead + 2) return null
        // 片段开头、起点前 2 ms 以前的部分当作底噪
        val baseEnd = max(1, lead - (0.002 * envelopeRate).roundToInt())
        var base = 0.0
        for (i in 0 until baseEnd) base += env[i]
        base /= baseEnd
        val top = env.max().toDouble()
        if (top <= base) return null
        val level = base + UNLOCK_FRACTION * (top - base)
        var unlockIndex = -1.0
        for (i in baseEnd until env.size) {
            if (env[i] >= level) {
                val prev = env[i - 1]
                val frac = if (env[i] > prev) ((level - prev) / (env[i] - prev)).coerceIn(0.0, 1.0) else 1.0
                unlockIndex = i - 1 + frac
                break
            }
        }
        if (unlockIndex < 0) return null
        val earliest = delayForAmplitude(MAX_AMPLITUDE, beatSeconds, liftAngle) - DROP_MARGIN_SECONDS
        val latest = delayForAmplitude(MIN_AMPLITUDE, beatSeconds, liftAngle) + DROP_MARGIN_SECONDS
        val drop = dropTime(env, unlockIndex, base, top, envelopeRate, earliest, latest)
        return PulseTimes(
            unlock = (unlockIndex - lead) / envelopeRate,
            drop = drop?.let { (it - lead) / envelopeRate },
        )
    }

    /**
     * 落下那一下：解锁之后 [earliest]–[latest] 秒（摆幅 [MAX_AMPLITUDE]–[MIN_AMPLITUDE] 对应的范围）里最高的那个峰，
     * 要够响才算；时刻取它前沿的半高点。返回包络格序号（带小数）。
     */
    private fun dropTime(
        env: FloatArray,
        unlockIndex: Double,
        base: Double,
        top: Double,
        envelopeRate: Double,
        earliest: Double,
        latest: Double,
    ): Double? {
        val from = (unlockIndex + earliest * envelopeRate).toInt().coerceAtLeast(1)
        val to = min(env.size - 2, (unlockIndex + latest * envelopeRate).toInt())
        if (to < from) return null
        var peakIndex = -1
        for (i in from..to) {
            if (env[i] >= env[i - 1] && env[i] >= env[i + 1] && (peakIndex < 0 || env[i] > env[peakIndex])) peakIndex = i
        }
        if (peakIndex < 0 || env[peakIndex] < base + DROP_MIN_FRACTION * (top - base)) return null
        // 前沿：往回找到峰前的谷底，取谷底和峰之间的半高
        val troughFrom = max(from - 1, peakIndex - (TROUGH_SECONDS * envelopeRate).roundToInt())
        var trough = peakIndex
        for (i in peakIndex downTo troughFrom) if (env[i] < env[trough]) trough = i
        val half = env[trough] + 0.5f * (env[peakIndex] - env[trough])
        for (i in trough + 1..peakIndex) {
            if (env[i] >= half) {
                val prev = env[i - 1]
                val frac = if (env[i] > prev) ((half - prev) / (env[i] - prev)).toDouble().coerceIn(0.0, 1.0) else 1.0
                return i - 1 + frac
            }
        }
        return peakIndex.toDouble()
    }

    private fun amplitude(p: PulseTimes, beatSeconds: Double, liftAngle: Double): Double? {
        val drop = p.drop ?: return null
        return amplitudeFromDelay(drop - p.unlock, beatSeconds, liftAngle)
    }

    private const val SECONDS_PER_DAY = 86_400.0
    private const val OUTLIER_MADS = 4.0
    private const val MIN_OUTLIER_SECONDS = 0.0003
    private const val UNLOCK_FRACTION = 0.15
    private const val DROP_MIN_FRACTION = 0.2

    /** 找落下那一下的时间窗两边各放宽这么多。 */
    private const val DROP_MARGIN_SECONDS = 0.0005
    private const val TROUGH_SECONDS = 0.0015
}
