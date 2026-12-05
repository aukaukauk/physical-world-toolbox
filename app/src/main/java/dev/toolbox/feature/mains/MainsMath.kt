package dev.toolbox.feature.mains

import androidx.compose.runtime.Immutable
import dev.toolbox.feature.actimer.formatFixed
import dev.toolbox.feature.actimer.formatSigned
import dev.toolbox.feature.sonar.SonarMath
import dev.toolbox.feature.sound.Fft
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 一条谐波（电网频率的 [multiplier] 倍）在细化频谱里找到的峰。
 *
 * @property mainsHz 按这条谱线折算的电网频率（谱线频率 ÷ [multiplier]）。
 * @property snrDb 峰高出附近底噪多少 dB。
 */
@Immutable
data class HarmonicLine(val multiplier: Int, val mainsHz: Double, val snrDb: Double)

/** 估计的可信程度。 */
enum class MainsQuality {
    /** 至少两条谱线算出来的频率互相一致。 */
    GOOD,

    /** 只有一条谱线，没有别的谱线印证。 */
    SINGLE,
}

/**
 * 电网频率的估计。
 *
 * @property multipliers 用到的谱线是电网频率的几倍，从小到大。
 * @property snrDb 用到的谱线里最强那条高出底噪多少 dB。
 * @property decimals 显示几位小数：一致、够强、听够久时 3 位，否则 2 位。
 */
@Immutable
data class MainsEstimate(
    val mainsHz: Double,
    val quality: MainsQuality,
    val multipliers: List<Int>,
    val snrDb: Double,
    val decimals: Int,
)

/** 一次估计的结论。 */
sealed interface MainsOutcome {
    /** 有读数。 */
    data class Reading(val estimate: MainsEstimate) : MainsOutcome

    /** 一条够强的谱线都没有。 */
    data object None : MainsOutcome

    /** 有几条谱线，但算出来的频率两两都对不上。 */
    data object Conflict : MainsOutcome

    /** 只有 [MainsMath.AMBIGUOUS_HZ] 这一条：它既是 50 Hz 的 6 倍也是 60 Hz 的 5 倍，标称选错时会给出假读数。 */
    data object Ambiguous : MainsOutcome
}

/** 细化 FFT 要用的缓冲和 FFT 表，每个分析器一份（不是线程安全的）。 */
class ZoomWorkspace {
    internal val fft = Fft(MainsMath.ZOOM_FFT)
    internal val re = DoubleArray(MainsMath.ZOOM_FFT)
    internal val im = DoubleArray(MainsMath.ZOOM_FFT)
    internal val power = DoubleArray(MainsMath.ZOOM_FFT)
    internal val noise = DoubleArray(MainsMath.ZOOM_FFT)
    private var window = FloatArray(0)

    /** [count] 点的 Hann 窗；点数没变时复用上一次的。 */
    internal fun window(count: Int): FloatArray {
        if (window.size != count) window = SoundMath.hannWindow(count)
        return window
    }
}

/**
 * 电网频率表的纯计算：在每条谐波搬到 0 频后的基带序列上做补零 FFT 找峰（[zoomPeak]），再把几条谐波的结果合起来（[combine]）。
 *
 * 基带采样率是标称频率的一半（[MainsDemodulator] 每两个标称周期出一个点）。基带里的频率就是「谱线频率 − 倍数 × 标称」，
 * 除以倍数就是电网频率偏离标称多少。
 */
object MainsMath {
    /** 默认的标称频率（中国大陆）。 */
    const val DEFAULT_NOMINAL_HZ = 50

    /** 页面上能选的两种标称频率。 */
    val NOMINALS = listOf(50, 60)

    /** 听电网频率的 1 到这么多倍（50 Hz 时到 400 Hz）。 */
    const val HARMONICS = 8

    /** 基带缓冲最多留这么多秒，细化 FFT 用最近这么长。 */
    const val MAX_SECONDS = 16

    /** 攒够这么多秒才出第一个读数。 */
    const val MIN_SECONDS = 4

    /** 听够这么多秒才可能给三位小数。 */
    const val FINE_SECONDS = 12

    /** 补零后的 FFT 点数。 */
    const val ZOOM_FFT = 4096

    /** 在标称频率 ± 这么多赫兹里找（按电网频率算，基带里要乘倍数）。 */
    const val SEARCH_HZ = 0.5

    /** 估底噪的范围至少是基带 ± 这么多赫兹（倍数小时搜索范围太窄，中位数会被峰本身抬高）。 */
    const val NOISE_HALF_WIDTH_HZ = 2.5

    /** 峰要高出底噪这么多才算一条谱线。没有在真机上验证过的经验值。 */
    const val MIN_SNR_DB = 15.0

    /** 两条谱线折算的电网频率相差不超过这么多算一致。 */
    const val AGREE_HZ = 0.015

    /** 给三位小数要求最强谱线高出底噪这么多。没有在真机上验证过的经验值。 */
    const val FINE_SNR_DB = 20.0

    /** 算权重时信噪比最多按这么多 dB 算，免得一条特别强的线独占。 */
    const val MAX_WEIGHT_SNR_DB = 40.0

    /** 50 和 60 唯一的公倍数（在听的范围里）：只有这一条时分不出标称是哪个。 */
    const val AMBIGUOUS_HZ = 300

    /** 基带至少要这么多点才做细化 FFT。 */
    const val MIN_ZOOM_POINTS = 16

    /** 基带采样率：每两个标称周期一个点。 */
    fun basebandRate(nominalHz: Int): Double = nominalHz / 2.0

    /** 最多留多少个基带点。 */
    fun basebandCapacity(nominalHz: Int): Int = MAX_SECONDS * nominalHz / 2

    /**
     * 在第 [multiplier] 条谐波的基带序列（[re]、[im] 的前 [count] 个点，按时间从旧到新）里找峰：
     * 乘 Hann 窗、补零到 [ZOOM_FFT] 做 FFT，在基带 ±`multiplier × SEARCH_HZ` 里找功率最大的那格，
     * 对数功率三点抛物线插值细化，和附近的底噪（中位数）比。
     *
     * @return 找到的谱线；峰落在搜索范围最边上（真正的峰在范围外）、不够强、点数不够时为 null。
     */
    fun zoomPeak(
        re: DoubleArray,
        im: DoubleArray,
        count: Int,
        multiplier: Int,
        nominalHz: Int,
        workspace: ZoomWorkspace = ZoomWorkspace(),
    ): HarmonicLine? {
        if (count < MIN_ZOOM_POINTS || count > ZOOM_FFT || count > re.size || count > im.size) return null
        if (multiplier < 1 || nominalHz <= 0) return null
        val n = ZOOM_FFT
        val w = workspace.window(count)
        val xr = workspace.re
        val xi = workspace.im
        for (i in 0 until count) {
            xr[i] = re[i] * w[i]
            xi[i] = im[i] * w[i]
        }
        xr.fill(0.0, count, n)
        xi.fill(0.0, count, n)
        workspace.fft.transform(xr, xi)
        val p = workspace.power
        for (k in 0 until n) p[k] = xr[k] * xr[k] + xi[k] * xi[k]

        val binHz = basebandRate(nominalHz) / n
        val searchBins = min(floor(multiplier * SEARCH_HZ / binHz).toInt(), n / 2 - 2)
        var best = 0
        var bestPower = -1.0
        for (b in -searchBins..searchBins) {
            val v = p[index(b)]
            if (v > bestPower) {
                bestPower = v
                best = b
            }
        }
        if (bestPower <= 0.0 || abs(best) == searchBins) return null

        val noiseBins = min(floor(max(NOISE_HALF_WIDTH_HZ, multiplier * SEARCH_HZ) / binHz).toInt(), n / 2 - 1)
        val noiseCount = 2 * noiseBins + 1
        for (j in 0 until noiseCount) workspace.noise[j] = p[index(j - noiseBins)]
        val floorPower = SonarMath.median(workspace.noise, 0, noiseCount)
        val snrDb = if (floorPower > 0.0) min(10 * log10(bestPower / floorPower), SNR_CEILING_DB) else SNR_CEILING_DB
        if (snrDb < MIN_SNR_DB) return null

        val offset = SonarMath.parabolicOffset(
            ln(max(p[index(best - 1)], TINY)),
            ln(bestPower),
            ln(max(p[index(best + 1)], TINY)),
        )
        val basebandHz = (best + offset) * binHz
        return HarmonicLine(multiplier, nominalHz + basebandHz / multiplier, snrDb)
    }

    /** 有符号的 bin 号 → FFT 数组下标（负频率在后半段）。 */
    private fun index(bin: Int): Int = if (bin >= 0) bin else ZOOM_FFT + bin

    /** 一条谱线在合并时的权重：倍数越高、越强越可信（同样的基带误差折到电网频率要除以倍数）。 */
    fun weight(line: HarmonicLine): Double =
        line.multiplier.toDouble() * line.multiplier * 10.0.pow(min(line.snrDb, MAX_WEIGHT_SNR_DB) / 10)

    /**
     * 把各条谐波的结果合成一个结论。以每条线为中心，找和它相差不超过 [AGREE_HZ] 的线组成一簇，
     * 取成员最多的簇（一样多时取总权重大的）：
     * - 簇里至少两条：[MainsQuality.GOOD]，簇内加权平均；
     * - 总共只有一条：[MainsQuality.SINGLE]；这条是 [AMBIGUOUS_HZ] 时不给数（[MainsOutcome.Ambiguous]）；
     * - 有几条但两两对不上：[MainsOutcome.Conflict]；一条都没有：[MainsOutcome.None]。
     *
     * @param seconds 已经连续听了多少秒，决定能不能给三位小数。
     */
    fun combine(lines: List<HarmonicLine>, nominalHz: Int, seconds: Int): MainsOutcome {
        if (lines.isEmpty()) return MainsOutcome.None
        var best: List<HarmonicLine> = emptyList()
        var bestWeight = 0.0
        for (center in lines) {
            val cluster = lines.filter { abs(it.mainsHz - center.mainsHz) <= AGREE_HZ }
            val w = cluster.sumOf(::weight)
            if (cluster.size > best.size || (cluster.size == best.size && w > bestWeight)) {
                best = cluster
                bestWeight = w
            }
        }
        if (best.size >= 2) {
            val hz = best.sumOf { weight(it) * it.mainsHz } / bestWeight
            val snr = best.maxOf { it.snrDb }
            val decimals = if (snr >= FINE_SNR_DB && seconds >= FINE_SECONDS) 3 else 2
            return MainsOutcome.Reading(
                MainsEstimate(hz, MainsQuality.GOOD, best.map { it.multiplier }.sorted(), snr, decimals),
            )
        }
        if (lines.size == 1) {
            val line = lines.single()
            if (line.multiplier * nominalHz == AMBIGUOUS_HZ) return MainsOutcome.Ambiguous
            return MainsOutcome.Reading(
                MainsEstimate(line.mainsHz, MainsQuality.SINGLE, listOf(line.multiplier), line.snrDb, decimals = 2),
            )
        }
        return MainsOutcome.Conflict
    }

    /**
     * 最近 [windowMillis] 里读数的最高减最低（Hz）。窗口按最后一个点的时间算，断点（NaN）不算；
     * 有效的点不到 [minPoints] 个时为 null。
     */
    fun swing(points: List<MainsPoint>, windowMillis: Long = SWING_WINDOW_MILLIS, minPoints: Int = SWING_MIN_POINTS): Double? {
        val latest = points.lastOrNull()?.timeMillis ?: return null
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        var n = 0
        for (i in points.indices.reversed()) {
            val pt = points[i]
            if (pt.timeMillis < latest - windowMillis) break
            if (!pt.hz.isFinite()) continue
            lo = min(lo, pt.hz)
            hi = max(hi, pt.hz)
            n++
        }
        return if (n >= minPoints) hi - lo else null
    }

    /** 参照刻度条上的位置：标称 ± [SCALE_HALF_SPAN_HZ] 对应 0..1。 */
    fun scalePosition(mainsHz: Double, nominalHz: Int): Float =
        ((mainsHz - nominalHz) / (2 * SCALE_HALF_SPAN_HZ) + 0.5).toFloat()

    /** 读数：按估计给的小数位数。 */
    fun formatHz(estimate: MainsEstimate): String = formatFixed(estimate.mainsHz, estimate.decimals)

    /** 偏差（Hz）→ 带符号的整数毫赫兹，如「+12」「−2」；四舍五入为 0 时不带符号。 */
    fun formatDeviation(deviationHz: Double): String = formatSigned(deviationHz * 1000, 0)

    /** 一段频率差（Hz）→ 整数毫赫兹。 */
    fun formatMilliHz(hz: Double): String = formatFixed(hz * 1000, 0)

    /** 信噪比，整数 dB。 */
    fun formatDb(db: Double): String = formatFixed(db, 0)

    /** 用到的谱线的频率，如「100、200、300」（[separator] 由页面从资源里取）。 */
    fun harmonicList(multipliers: List<Int>, nominalHz: Int, separator: String): String =
        multipliers.joinToString(separator) { (it * nominalHz).toString() }

    /** 刻度条两端离标称多远。 */
    const val SCALE_HALF_SPAN_HZ = 0.25

    /** 「一分钟波动」看多长。 */
    const val SWING_WINDOW_MILLIS = 60_000L

    /** 「一分钟波动」至少要这么多个读数。 */
    const val SWING_MIN_POINTS = 10

    /** 底噪是 0（合成的纯音）时信噪比按这么多算，免得出现无穷大。 */
    const val SNR_CEILING_DB = 99.0

    private const val TINY = 1e-300
}
