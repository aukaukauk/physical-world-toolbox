package dev.toolbox.feature.audiocheck

import dev.toolbox.feature.sound.PowerSpectrum
import dev.toolbox.feature.sound.SoundMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * 一个频段的测量结果。读数是整段的功率比，段内哪一部分响、哪一部分不响分不出来。
 *
 * @property lowHz 频段下沿。
 * @property highHz 频段上沿。
 * @property relativeDb 相对中频（1–4 kHz 的中位数）的电平；算不出来时为 null。不会是 NaN。
 * @property snrDb 这一段的信噪比；没有信号时为 −∞，没有噪声时为 +∞。
 * @property valid 能不能拿来下结论：信噪比够、没超出录音采样率能表示的范围、时间门完整。
 */
data class BandLevel(val lowHz: Double, val highHz: Double, val relativeDb: Double?, val snrDb: Double, val valid: Boolean) {
    /** 频段中心（上下沿的几何平均）。 */
    val centerHz: Double get() = sqrt(lowHz * highHz)
}

/**
 * 一次测频响的结论。
 *
 * @property upperLimitHz 可用上限：相对电平不低于 [ResponseMath.USABLE_DB] 的最高有效频段的下沿；没有时为 null。
 * @property nearUltrasoundDb 中心在 18–21 kHz 的有效频段按功率平均的相对电平；没有有效频段时为 null。
 *   这几段实际覆盖的范围见 [ResponseMath.nearUltrasoundSpan]。
 * @property highDb 中心在 8–16 kHz 的，同上。
 * @property clipped 录音里出现过接近满幅的采样。
 * @property gated 时间门用上了（中频各段估出的延迟足够一致）；为 false 时退回整段累加，高频读数可能被失真带高。
 * @property delayWindows 估出的延迟（窗）。只用于日志。
 * @property agree 中频段里互相一致的有几段。只用于日志。
 */
data class ResponseResult(
    val bands: List<BandLevel>,
    val upperLimitHz: Double?,
    val nearUltrasoundDb: Double?,
    val highDb: Double?,
    val clipped: Boolean,
    val gated: Boolean,
    val delayWindows: Int = 0,
    val agree: Int = 0,
)

/** 测频响的结果：测到了，或者没录到扫频。 */
sealed interface ResponseOutcome {
    data class Measured(val result: ResponseResult) : ResponseOutcome
    data object NotHeard : ResponseOutcome
}

/** 读数卡下面的一档说明。 */
enum class ResponseGrade { OK, WEAK, NONE, UNKNOWN }

/** 估出来的延迟：[windows] 是信号段里峰值相对参考峰值晚了几窗；[agree] 是互相一致的段数。 */
data class DelayEstimate(val windows: Int, val agree: Int, val gated: Boolean)

/**
 * 按窗算功率谱（Hann、[fftSize] 点、步长 [hop]），每一窗马上并成 [edges] 那几段，留一行。不存原始采样。
 * 步长取窗长的四分之一，Hann² 叠加为常数，所以把各行加起来不随窗和信号的相对位置起伏。
 * 不是线程安全的，一次测量在同一个协程里用。
 */
class WelchAccumulator(
    sampleRate: Int,
    val fftSize: Int = ResponseMath.FFT_SIZE,
    val hop: Int = ResponseMath.HOP,
    private val edges: FloatArray = ResponseMath.bandEdges(),
) {
    private val spectrum = PowerSpectrum(fftSize)
    private val binHz = sampleRate.toFloat() / fftSize
    private val window = FloatArray(fftSize)
    private val power = DoubleArray(fftSize / 2)
    private var filled = 0
    private val rowList = ArrayList<DoubleArray>()

    /** 每一窗一行，一行 `edges.size − 1` 个数（各段的功率）。 */
    val rows: List<DoubleArray> get() = rowList

    /** 接着喂 [samples] 里 [from] 到 [to] 的采样。 */
    fun push(samples: FloatArray, from: Int = 0, to: Int = samples.size) {
        var i = from
        while (i < to) {
            val take = min(to - i, fftSize - filled)
            System.arraycopy(samples, i, window, filled, take)
            filled += take
            i += take
            if (filled == fftSize) {
                spectrum.compute(window, power)
                rowList += SoundMath.aggregateBands(power, binHz, edges)
                System.arraycopy(window, hop, window, 0, fftSize - hop)
                filled = fftSize - hop
            }
        }
    }
}

/**
 * 一次测频响的录音处理：从收到的第一帧起按累计采样数把录音分给噪声段（[ResponseMath.NOISE_FROM_S]–[ResponseMath.NOISE_TO_S]）
 * 和信号段（[ResponseMath.SIGNAL_FROM_S]–[ResponseMath.SIGNAL_TO_S]），其余丢掉。收满（[done]）后 [finish]。
 * 放音在收到第一帧之后才开始，扫频不可能早于前导静音结束时到，所以噪声段里只有环境声。
 * 纯计算，不是线程安全的。
 */
class ResponseAnalyzer(val sampleRate: Int) {
    private val noiseFrom = (ResponseMath.NOISE_FROM_S * sampleRate).roundToLong()
    private val noiseTo = (ResponseMath.NOISE_TO_S * sampleRate).roundToLong()
    private val signalFrom = (ResponseMath.SIGNAL_FROM_S * sampleRate).roundToLong()
    private val signalTo = (ResponseMath.SIGNAL_TO_S * sampleRate).roundToLong()
    private val noise = WelchAccumulator(sampleRate)
    private val signal = WelchAccumulator(sampleRate)
    private var received = 0L
    private var clipped = false

    /** 信号段收满了。 */
    val done: Boolean get() = received >= signalTo

    fun push(samples: FloatArray) {
        val start = received
        val end = start + samples.size
        overlap(start, end, noiseFrom, noiseTo)?.let { (a, b) -> noise.push(samples, a, b) }
        overlap(start, end, signalFrom, signalTo)?.let { (a, b) ->
            signal.push(samples, a, b)
            if (!clipped && SoundMath.isClipping(samples, a, b)) clipped = true
        }
        received = end
    }

    /** 离线渲染同样长的参考扫频，算出结论。约两百多次 FFT，放在计算线程上调。 */
    fun finish(): ResponseOutcome {
        val reference = WelchAccumulator(sampleRate)
        val generator = CheckSweepGenerator(sampleRate)
        val total = signalTo - signalFrom
        val block = FloatArray(RENDER_BLOCK)
        var frame = 0L
        while (frame < total) {
            val n = min(RENDER_BLOCK.toLong(), total - frame).toInt()
            generator.render(block, n, frame)
            reference.push(block, 0, n)
            frame += n
        }
        return ResponseMath.evaluate(signal.rows, noise.rows, reference.rows, sampleRate, clipped)
    }

    /** [start, end) 这一块里落在 [from, to) 的部分，换成块内下标；不相交为 null。 */
    private fun overlap(start: Long, end: Long, from: Long, to: Long): Pair<Int, Int>? {
        val a = max(start, from)
        val b = min(end, to)
        return if (a < b) (a - start).toInt() to (b - start).toInt() else null
    }

    private companion object {
        const val RENDER_BLOCK = 1024
    }
}

/** 频响估计的纯函数：分段、估延迟、时间门、分档、格式化。单元测试覆盖。 */
object ResponseMath {
    const val FFT_SIZE = 4096
    const val HOP = 1024
    const val BANDS = 40
    const val LOW_HZ = 220f
    const val HIGH_HZ = 22_000f

    const val NOISE_FROM_S = 0.05
    const val NOISE_TO_S = 0.45
    const val SIGNAL_FROM_S = 0.5
    const val SIGNAL_TO_S = 6.05

    /** 时间门的半宽（窗）。扫频在一个频段里停约 4.5 窗，二次谐波早约 27 窗，两头都有余量。 */
    const val GATE_HALF_WIDTH = 12

    /** 中频各段估出的延迟相差不超过这么多窗算一致。 */
    const val AGREE_TOLERANCE = 4

    /** 信噪比低于它的频段不出数。 */
    const val MIN_SNR_DB = 6.0

    /** 频段上沿超过录音采样率的这个倍数就不出数（接近奈奎斯特，录音通路的抗混叠滤波已经在压了）。 */
    const val MAX_EDGE_FRACTION = 0.46

    /** 中频（参考电平和估延迟用）：中心频率在这个范围里的频段。 */
    const val MID_LOW_HZ = 1_000.0
    const val MID_HIGH_HZ = 4_000.0

    /** 参考电平至少要几段有效中频，不然算没录到。 */
    const val MIN_MID_BANDS = 3

    const val NEAR_ULTRASOUND_LOW_HZ = 18_000.0
    const val NEAR_ULTRASOUND_HIGH_HZ = 21_000.0
    const val HIGH_LOW_HZ = 8_000.0
    const val HIGH_HIGH_HZ = 16_000.0

    /** 「能用」的下限，也是可用上限的标准。 */
    const val USABLE_DB = -20.0

    /** 「偏弱」的下限。 */
    const val WEAK_DB = -35.0

    /** 曲线纵轴：这两个分贝值分别画在底和顶。 */
    const val PLOT_BOTTOM_DB = -50.0
    const val PLOT_TOP_DB = 10.0

    private const val MINUS = '−'
    private const val NBSP = '\u00A0'

    /** 40 段的边界：220 Hz–22 kHz 两个十倍程，按对数均分。 */
    fun bandEdges(): FloatArray = SoundMath.logBandEdges(BANDS, LOW_HZ, HIGH_HZ)

    /** 各段中心频率：上下沿的几何平均。 */
    fun centers(edges: FloatArray): DoubleArray =
        DoubleArray(edges.size - 1) { b -> sqrt(edges[b].toDouble() * edges[b + 1].toDouble()) }

    /** 中心频率落在 1–4 kHz 的频段下标。 */
    fun midBands(edges: FloatArray): IntArray {
        val c = centers(edges)
        return c.indices.filter { c[it] in MID_LOW_HZ..MID_HIGH_HZ }.toIntArray()
    }

    /**
     * 在各中频段估出的延迟（窗，可以是负数）里挑「最多段同意」的那个：对每个候选数一下相差不超过 [tolerance] 的段数，
     * 最高票数记 agree；得最高票的候选排序后取中间那个（偶数个取靠前的）。有一半以上同意才用时间门。
     * 不直接用全部的中位数：一半的段被别的响声带偏时，中位数会落到偏的那一边。
     */
    fun estimateDelay(offsets: IntArray, tolerance: Int = AGREE_TOLERANCE): DelayEstimate {
        if (offsets.isEmpty()) return DelayEstimate(0, 0, false)
        val votes = IntArray(offsets.size) { i -> offsets.count { abs(it - offsets[i]) <= tolerance } }
        val agree = votes.max()
        val winners = offsets.filterIndexed { i, _ -> votes[i] == agree }.sorted()
        val windows = winners[(winners.size - 1) / 2]
        return DelayEstimate(windows, agree, agree * 2 >= offsets.size)
    }

    /**
     * 由信号段、噪声段、参考扫频的逐窗分段功率算结论。
     *
     * 每段的功率比 = 录到的（减去噪声）/ 发出的。时间门用上时只累加「扫频正经过这一段」前后 [GATE_HALF_WIDTH] 窗：
     * 扬声器失真带出的谐波出现在扫频到达之前（低一个倍频程的时候），被挡在外面。
     * 延迟由录音自己估（中频各段的峰值窗相对参考的峰值窗），不靠系统给的时间戳；估不稳时退回整段累加。
     */
    fun evaluate(
        signal: List<DoubleArray>,
        noise: List<DoubleArray>,
        reference: List<DoubleArray>,
        sampleRate: Int,
        clipped: Boolean,
        edges: FloatArray = bandEdges(),
    ): ResponseOutcome {
        val bands = edges.size - 1
        if (signal.isEmpty() || reference.isEmpty()) return ResponseOutcome.NotHeard
        val noiseMean = DoubleArray(bands) { b -> if (noise.isEmpty()) 0.0 else noise.sumOf { it[b] } / noise.size }
        val peakRef = IntArray(bands) { b -> argMaxRow(reference, b) }
        val mid = midBands(edges)
        val delay = estimateDelay(IntArray(mid.size) { i -> argMaxRow(signal, mid[i]) - peakRef[mid[i]] })
        val k = GATE_HALF_WIDTH
        val gainDb = DoubleArray(bands)
        val snrDb = DoubleArray(bands)
        val valid = BooleanArray(bands)
        for (b in 0 until bands) {
            var s0 = 0.0
            var n = 0.0
            var ref = 0.0
            var inRange = true
            if (delay.gated) {
                val from = peakRef[b] + delay.windows - k
                val to = peakRef[b] + delay.windows + k
                if (from < 0 || to >= signal.size) {
                    inRange = false
                } else {
                    for (w in from..to) s0 += signal[w][b]
                    n = noiseMean[b] * (to - from + 1)
                }
                for (w in max(0, peakRef[b] - k)..min(reference.size - 1, peakRef[b] + k)) ref += reference[w][b]
            } else {
                for (row in signal) s0 += row[b]
                n = noiseMean[b] * signal.size
                for (row in reference) ref += row[b]
            }
            val s = if (s0.isFinite() && n.isFinite()) max(s0 - n, 0.0) else 0.0
            snrDb[b] = when {
                s <= 0.0 -> Double.NEGATIVE_INFINITY
                n <= 0.0 -> Double.POSITIVE_INFINITY
                else -> 10 * log10(s / n)
            }
            val usableRef = ref.isFinite() && ref > 0.0
            gainDb[b] = if (s > 0.0 && usableRef) 10 * log10(s / ref) else Double.NEGATIVE_INFINITY
            valid[b] = inRange && usableRef && gainDb[b].isFinite() && snrDb[b] >= MIN_SNR_DB &&
                edges[b + 1] <= MAX_EDGE_FRACTION * sampleRate
        }
        val midLevels = mid.filter { valid[it] }.map { gainDb[it] }
        if (midLevels.size < MIN_MID_BANDS) return ResponseOutcome.NotHeard
        val reference0 = median(midLevels)
        val levels = List(bands) { b ->
            BandLevel(
                lowHz = edges[b].toDouble(),
                highHz = edges[b + 1].toDouble(),
                relativeDb = if (gainDb[b].isFinite()) gainDb[b] - reference0 else null,
                snrDb = snrDb[b],
                valid = valid[b],
            )
        }
        return ResponseOutcome.Measured(summarize(levels, clipped, delay))
    }

    /** 由各段结果算可用上限、近超声、高频三个结论。 */
    fun summarize(bands: List<BandLevel>, clipped: Boolean, delay: DelayEstimate): ResponseResult =
        ResponseResult(
            bands = bands,
            upperLimitHz = upperLimit(bands),
            nearUltrasoundDb = powerAverage(bands, NEAR_ULTRASOUND_LOW_HZ, NEAR_ULTRASOUND_HIGH_HZ),
            highDb = powerAverage(bands, HIGH_LOW_HZ, HIGH_HIGH_HZ),
            clipped = clipped,
            gated = delay.gated,
            delayWindows = delay.windows,
            agree = delay.agree,
        )

    /**
     * 相对电平不低于 [USABLE_DB] 的最高有效频段的下沿。一段达标只说明段里有地方达标：截止点落在段内时
     * （重采样、编解码的数字滤波器就是这种陡降），哪怕只有最下面一小截有声，整段也可能达标。
     * 取下沿，读数就不会高过实际能出声的地方；取中心最多会偏高一千多赫。
     */
    fun upperLimit(bands: List<BandLevel>): Double? =
        bands.filter { it.valid && (it.relativeDb ?: Double.NEGATIVE_INFINITY) >= USABLE_DB }.maxOfOrNull { it.lowHz }

    /** 中心在 [lowHz]–[highHz] 的有效频段按功率平均（先换回功率比再平均）的相对电平；没有时为 null。 */
    fun powerAverage(bands: List<BandLevel>, lowHz: Double, highHz: Double): Double? {
        val picked = bands.filter { it.valid && it.centerHz in lowHz..highHz }.mapNotNull { it.relativeDb }
        if (picked.isEmpty()) return null
        val mean = picked.sumOf { 10.0.pow(it / 10) } / picked.size
        return if (mean > 0) 10 * log10(mean) else null
    }

    /**
     * 近超声那一格实际覆盖的频率范围（下沿, 上沿，Hz）：读数用上的那几段有效频段，从最低的下沿到最高的上沿。
     * 频段约 1/6 倍频程宽，按中心在 18–21 kHz 选出来的两段实际覆盖约 17.5–22 kHz；录音是 44.1 kHz、
     * 或者最高一段太吵、没声时只剩下面一段，范围跟着缩。还没测、一段都没用上时，是按中心选中的全部频段。
     */
    fun nearUltrasoundSpan(result: ResponseResult?, edges: FloatArray = bandEdges()): Pair<Double, Double> {
        val used = result?.bands.orEmpty().filter { it.valid && it.centerHz in NEAR_ULTRASOUND_LOW_HZ..NEAR_ULTRASOUND_HIGH_HZ }
        if (used.isNotEmpty()) return used.minOf { it.lowHz } to used.maxOf { it.highHz }
        val c = centers(edges)
        val picked = c.indices.filter { c[it] in NEAR_ULTRASOUND_LOW_HZ..NEAR_ULTRASOUND_HIGH_HZ }
        return edges[picked.first()].toDouble() to edges[picked.last() + 1].toDouble()
    }

    /** 读数卡下面的一档：≥ −20 dB 能用、−20…−35 dB 偏弱、更低基本没有、没测到为「测不到」。 */
    fun grade(db: Double?): ResponseGrade = when {
        db == null -> ResponseGrade.UNKNOWN
        db >= USABLE_DB -> ResponseGrade.OK
        db >= WEAK_DB -> ResponseGrade.WEAK
        else -> ResponseGrade.NONE
    }

    /** 可用上限、频率范围的读数：「17.5」（kHz，一位小数）。 */
    fun formatKhz(hz: Double?): String? = hz?.let { String.format(Locale.ROOT, "%.1f", it / 1000) }

    /** 相对电平：「−23 dB」「+2 dB」「0 dB」，整数，负号 U+2212，数字和单位间不换行。 */
    fun formatRelativeDb(db: Double?): String? {
        if (db == null || !db.isFinite()) return null
        val v = db.roundToInt()
        val number = when {
            v < 0 -> "$MINUS${-v}"
            v > 0 -> "+$v"
            else -> "0"
        }
        return "$number${NBSP}dB"
    }

    /** 曲线横坐标（0..1）：220 Hz 到 22 kHz 按对数。 */
    fun plotX(hz: Double): Float = (ln(hz / LOW_HZ) / ln(HIGH_HZ.toDouble() / LOW_HZ)).toFloat().coerceIn(0f, 1f)

    /** 曲线纵坐标（0 = 底，1 = 顶）：[PLOT_BOTTOM_DB]…[PLOT_TOP_DB]，超出的夹住。 */
    fun plotY(db: Double): Float =
        ((db - PLOT_BOTTOM_DB) / (PLOT_TOP_DB - PLOT_BOTTOM_DB)).toFloat().coerceIn(0f, 1f)

    /**
     * 曲线上的点（x、y 都是 0..1）：只画有效频段，中间隔着无效频段的地方断开，所以是一串线段。
     */
    fun plotSegments(bands: List<BandLevel>): List<List<Pair<Float, Float>>> {
        val segments = mutableListOf<List<Pair<Float, Float>>>()
        var current = mutableListOf<Pair<Float, Float>>()
        for (band in bands) {
            val db = band.relativeDb
            if (band.valid && db != null) {
                current += plotX(band.centerHz) to plotY(db)
            } else if (current.isNotEmpty()) {
                segments += current
                current = mutableListOf()
            }
        }
        if (current.isNotEmpty()) segments += current
        return segments
    }

    /** 点画在频段中心，离图的两边还差半个频段：头尾的频段有效时平着接到边上。 */
    fun reachEdges(segments: List<List<Pair<Float, Float>>>): List<List<Pair<Float, Float>>> {
        val first = segments.firstOrNull()?.first() ?: return segments
        val last = segments.last().last()
        return segments.mapIndexed { i, points ->
            buildList {
                if (i == 0 && first.first in 0f..EDGE_GAP) add(0f to first.second)
                addAll(points)
                if (i == segments.lastIndex && last.first in 1f - EDGE_GAP..1f) add(1f to last.second)
            }
        }
    }

    /** 离边这么近算是头一个、最后一个频段（图宽的比例）。 */
    private const val EDGE_GAP = 0.04f

    /** 中位数（偶数个取中间两个的平均）。 */
    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    private fun argMaxRow(rows: List<DoubleArray>, band: Int): Int {
        var best = 0
        var bestValue = Double.NEGATIVE_INFINITY
        rows.forEachIndexed { w, row ->
            if (row[band] > bestValue) {
                bestValue = row[band]
                best = w
            }
        }
        return best
    }
}
