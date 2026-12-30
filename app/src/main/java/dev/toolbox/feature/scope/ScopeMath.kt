package dev.toolbox.feature.scope

import androidx.compose.runtime.Immutable
import dev.toolbox.core.fixed
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 时基：每格多少毫秒。横向 [ScopeMath.DIVISIONS_X] 格，所以 1 / 5 / 20 ms 每格对应 4 / 20 / 80 ms 的时间窗。 */
enum class Timebase(val millisPerDivision: Int) {
    MS_1(1),
    MS_5(5),
    MS_20(20),
    ;

    /** 整个时间窗（秒）。 */
    val windowSeconds: Double get() = millisPerDivision * ScopeMath.DIVISIONS_X / 1000.0
}

/**
 * 画在屏幕上的一段波形：[ScopeMath.TRACE_POINTS] 个点，从左到右均匀分布在时间窗里，单位是满幅（FS，±1），已去掉直流。
 * 每个点给一个最小值和一个最大值：时间窗里的采样比点多时（80 ms 有 3840 个采样），每个点覆盖的那几个采样取上下包络，
 * 尖峰不会因为抽稀丢掉；比点少时（4 ms 只有 192 个采样）两者相等，是线性插值的值。
 */
@Immutable
class ScopeTrace(val min: FloatArray, val max: FloatArray) {
    val size: Int get() = min.size

    /** 显示的波形离 0 最远有多远（FS），纵向自动量程用。 */
    fun peakAbs(): Float {
        var p = 0f
        for (i in min.indices) p = max(p, max(abs(min[i]), abs(max[i])))
        return p
    }
}

/**
 * 一次分析（一个缓冲）的结果。
 *
 * @property triggered 找到了上升沿触发点；为 false 时是「自由运行」：直接显示最新的一段。
 * @property peakToPeak 时间窗里的峰峰值（FS）。
 * @property meanSquare 整个缓冲去掉直流后的均方（满幅方波 = 1），RMS 用。
 * @property frequencyHz 按缓冲里相邻上升沿的间隔算的频率；上升沿不到三个或间隔不均匀时为 null。
 */
data class ScopeSnapshot(
    val trace: ScopeTrace,
    val triggered: Boolean,
    val peakToPeak: Float,
    val meanSquare: Double,
    val frequencyHz: Double?,
)

/**
 * 示波器的纯计算：触发、取一段波形、峰峰值、RMS、频率、纵向量程和刻度。不碰 Android，全部有单元测试。
 *
 * **触发（上升沿，带回差）**：电平是缓冲的均值（交流耦合）。信号先低于「电平 − 回差」才算准备好，之后第一次
 * 回到电平以上就是一个上升沿，位置在前后两个采样之间线性插值，精确到小数个采样：1 ms / 格时一个采样是 1/48 格，
 * 只按整数采样对齐的话波形会左右抖。回差是缓冲里最大幅度的 [TRIGGER_HYSTERESIS] 倍，噪声和小的泛音起伏
 * 不会在一个周期里多触发几次。每次取 **最新的** 那个后面还放得下整个时间窗的上升沿，所以周期信号每次都从同一个
 * 相位开始画，波形是稳的。
 */
object ScopeMath {
    /** 横向格数。 */
    const val DIVISIONS_X = 4

    /** 纵向格数（上下各两格）。 */
    const val DIVISIONS_Y = 4

    /** 一段波形画多少个点。 */
    const val TRACE_POINTS = 400

    /** 缓冲多长（秒）：最长的时间窗 80 ms，再留 120 ms 找触发点，低到约 10 Hz 的信号也有完整的周期。 */
    const val BUFFER_SECONDS = 0.2

    /** 触发回差：缓冲里最大幅度的这个比例。 */
    const val TRIGGER_HYSTERESIS = 0.2

    /** 幅度（FS）低于它不触发（约 −80 dBFS，接近 16 位采样的噪声）。 */
    const val MIN_TRIGGER_AMPLITUDE = 1e-4f

    /** 频率：相邻上升沿的间隔都在中值的这个比例以内，才算规则。 */
    const val FREQUENCY_TOLERANCE = 0.05

    /** 纵向每格可选的量程（FS），1-2-5 序列。最大一档 1 FS / 格（半屏 2 FS）：去掉直流后接近满幅、又带直流偏置的信号峰值可以超过 1 FS。 */
    val SCALE_STEPS: FloatArray = floatArrayOf(
        0.0001f, 0.0002f, 0.0005f,
        0.001f, 0.002f, 0.005f,
        0.01f, 0.02f, 0.05f,
        0.1f, 0.2f, 0.5f, 1f,
    )

    private val SCALE_LABELS = arrayOf(
        "0.0001", "0.0002", "0.0005",
        "0.001", "0.002", "0.005",
        "0.01", "0.02", "0.05",
        "0.1", "0.2", "0.5", "1",
    )

    /** 波形最多占半屏高度的这个比例（留一点边，不贴着上下沿）。 */
    const val SCALE_FILL = 0.9f

    /**
     * 找缓冲 [x]（前 [count] 个，按时间顺序）里的上升沿，写进 [out]，返回个数。
     *
     * @param level 触发电平。
     * @param hysteresis 回差：先低于 level − hysteresis，再回到 level 以上才算一个上升沿。
     */
    fun risingCrossings(x: FloatArray, count: Int, level: Double, hysteresis: Double, out: DoubleArray): Int {
        var n = 0
        var armed = false
        for (i in 0 until count) {
            val v = x[i] - level
            if (v < -hysteresis) {
                armed = true
            } else if (armed && v >= 0.0 && i > 0) {
                val prev = x[i - 1] - level
                val frac = if (v > prev) (-prev / (v - prev)).coerceIn(0.0, 1.0) else 1.0
                if (n < out.size) out[n++] = i - 1 + frac
                armed = false
            }
        }
        return n
    }

    /**
     * 由上升沿算频率：至少三个上升沿，相邻间隔都在中值的 ±[FREQUENCY_TOLERANCE] 以内；否则 null
     * （有泛音时一个周期里触发了两次，间隔一长一短，宁可不给数）。
     */
    fun frequencyFromCrossings(crossings: DoubleArray, n: Int, sampleRateHz: Int): Double? {
        if (n < 3 || sampleRateHz <= 0) return null
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (i in 1 until n) {
            val d = crossings[i] - crossings[i - 1]
            lo = min(lo, d)
            hi = max(hi, d)
        }
        // 中位数必在 [lo, hi] 内。整段宽度连最小值的容差都没超过时，任何中位数都满足。
        // 宽度大于最大值的两倍容差时，两端不可能同时合格。只提前排除超过三倍的，边界仍按原定义判。
        val width = hi - lo
        if (lo.isFinite() && hi.isFinite() && (lo <= 0 || width > 3 * FREQUENCY_TOLERANCE * hi)) return null
        if (!(lo > 0 && width <= FREQUENCY_TOLERANCE * lo)) {
            val sorted = DoubleArray(n - 1) { crossings[it + 1] - crossings[it] }
            sorted.sort()
            val median = sorted[sorted.size / 2]
            if (median <= 0.0) return null
            for (d in sorted) if (abs(d - median) > FREQUENCY_TOLERANCE * median) return null
        }
        val span = crossings[n - 1] - crossings[0]
        if (span <= 0.0) return null
        return sampleRateHz * (n - 1) / span
    }

    /** 在小数位置 [t] 处线性插值。 */
    fun interpolate(x: FloatArray, count: Int, t: Double): Float {
        if (count <= 0) return 0f
        if (t <= 0.0) return x[0]
        if (t >= count - 1) return x[count - 1]
        val i = t.toInt()
        val f = (t - i).toFloat()
        return x[i] + (x[i + 1] - x[i]) * f
    }

    /**
     * 分析一个缓冲：找触发点，取出时间窗里的波形，算峰峰值、RMS 和频率。
     * 缓冲比时间窗还短时返回 null。
     *
     * @param crossings 放上升沿的数组，可以复用；不够大时多出来的上升沿忽略。
     */
    fun analyze(
        x: FloatArray,
        count: Int,
        sampleRateHz: Int,
        timebase: Timebase,
        crossings: DoubleArray = DoubleArray(count / 2 + 1),
        points: Int = TRACE_POINTS,
    ): ScopeSnapshot? {
        if (sampleRateHz <= 0 || count < 2 || points < 2) return null
        val window = timebase.windowSeconds * sampleRateHz
        if (count < window + 2) return null

        var sum = 0.0
        for (i in 0 until count) sum += x[i]
        val mean = sum / count
        // 非有限输入会使至少一项 (x[i] - mean) 为 NaN，和逐项 max 一样不触发。
        var peakAbs = if (mean.isFinite()) 0.0 else Double.NaN
        var squares = 0.0
        for (i in 0 until count) {
            val v = x[i] - mean
            squares += v * v
            val magnitude = abs(v)
            if (magnitude > peakAbs) peakAbs = magnitude
        }
        val meanSquare = squares / count

        val canTrigger = peakAbs >= MIN_TRIGGER_AMPLITUDE
        val n = if (canTrigger) {
            risingCrossings(x, count, mean, max(TRIGGER_HYSTERESIS * peakAbs, MIN_TRIGGER_AMPLITUDE / 2.0), crossings)
        } else {
            0
        }
        // 最新的、后面还放得下整个时间窗的上升沿
        val latestStart = count - 1 - window
        var start = -1.0
        for (k in n - 1 downTo 0) {
            if (crossings[k] <= latestStart) {
                start = crossings[k]
                break
            }
        }
        val triggered = start >= 0.0
        if (!triggered) start = latestStart

        val mins = FloatArray(points)
        val maxs = FloatArray(points)
        val step = window / (points - 1)
        val half = step / 2
        var lowest = Float.POSITIVE_INFINITY
        var highest = Float.NEGATIVE_INFINITY
        for (k in 0 until points) {
            val t = start + k * step
            val v = interpolate(x, count, t)
            var lo = v
            var hi = v
            if (step > 1.0) {
                // 右端非负，截断就是向下取整。左端取非负范围内第一个不小于边界的整数。
                val from = t - half
                val first = from.toInt()
                val a = if (from <= 0.0) 0 else if (first < from) first + 1 else first
                val b = min(count - 1, (t + half).toInt())
                for (i in a..b) {
                    val s = x[i]
                    if (s < lo) lo = s
                    if (s > hi) hi = s
                }
            }
            mins[k] = (lo - mean).toFloat()
            maxs[k] = (hi - mean).toFloat()
            if (lo < lowest) lowest = lo
            if (hi > highest) highest = hi
        }
        return ScopeSnapshot(
            trace = ScopeTrace(mins, maxs),
            triggered = triggered,
            peakToPeak = (highest - lowest).coerceAtLeast(0f),
            meanSquare = meanSquare,
            frequencyHz = if (canTrigger) frequencyFromCrossings(crossings, n, sampleRateHz) else null,
        )
    }

    /** 放得下 [peak]（FS）的最小纵向量程（每格 FS）：波形最多占半屏的 [SCALE_FILL]。比最大的还大时取最大的。 */
    fun fitScale(peak: Float): Float {
        for (s in SCALE_STEPS) if (peak <= s * (DIVISIONS_Y / 2) * SCALE_FILL) return s
        return SCALE_STEPS.last()
    }

    /** 量程的文字：「0.05」。 */
    fun formatScale(scale: Float): String {
        val i = SCALE_STEPS.indexOfFirst { abs(it - scale) <= it * 1e-3f }
        return if (i >= 0) SCALE_LABELS[i] else fixed(scale, 4)
    }

    /**
     * 纵轴刻度，从上到下 [DIVISIONS_Y] + 1 个，依次对着波形区的上沿、每条横格线、下沿：每格 [scale] FS 时是
     * +2s、+s、0、−s、−2s。同一组刻度的小数位数和量程的文字一样（0.05 → 两位：「+0.10」「+0.05」），
     * 刻度上下对齐时小数点也对齐；正数带「+」，负号用「−」（U+2212），0 不带符号和小数。
     * 不在量程档位里的 [scale] 按四位小数写。
     */
    fun axisLabels(scale: Float): List<String> {
        val i = SCALE_STEPS.indexOfFirst { abs(it - scale) <= it * 1e-3f }
        val decimals = if (i >= 0) SCALE_LABELS[i].substringAfter('.', "").length else 4
        val half = DIVISIONS_Y / 2
        return (half downTo -half).map { k ->
            if (k == 0) "0" else (if (k > 0) "+" else "−") + fixed(abs(k) * scale.toDouble(), decimals)
        }
    }

    /** 均方 → dBFS（满幅方波 = 0 dBFS，满幅正弦 −3 dBFS），下限 −120。 */
    fun meanSquareToDbfs(meanSquare: Double): Float =
        if (meanSquare <= 0.0) -120f else (10.0 * log10(meanSquare)).toFloat().coerceAtLeast(-120f)

    /** 峰峰值（FS）：≥ 0.1 两位小数，再小多一位，最小到四位小数。 */
    fun formatPeakToPeak(fs: Float): String = when {
        fs >= 0.1f -> fixed(fs, 2)
        fs >= 0.01f -> fixed(fs, 3)
        else -> fixed(fs, 4)
    }

    /** dBFS，一位小数，负号用「−」。 */
    fun formatDb(db: Float): String = fixed(db, 1).replace('-', '−')

    /** 频率：100 Hz 以下一位小数，1 kHz 以下取整，再往上换成 kHz（三位有效数字）。返回数字和是不是 kHz。 */
    fun formatFrequency(hz: Double): Pair<String, Boolean> = when {
        hz < 100.0 -> fixed(hz, 1) to false
        hz < 1000.0 -> hz.roundToInt().toString() to false
        hz < 10_000.0 -> fixed(hz / 1000.0, 2) to true
        else -> fixed(hz / 1000.0, 1) to true
    }

    /** 均方根（FS），测试用。 */
    internal fun rms(meanSquare: Double): Double = sqrt(meanSquare)
}

/**
 * 纵向自动量程，带回差：波形放不下时立刻换大一档；能换小时要持续 [SHRINK_AFTER_SECONDS] 才换，
 * 声音一阵大一阵小时量程不来回跳。不是线程安全的。
 */
class ScaleTracker {
    var scale: Float = ScopeMath.SCALE_STEPS.first()
        private set
    private var started = false
    private var shrinkFor = 0.0

    fun update(peak: Float, seconds: Double): Float {
        val fit = ScopeMath.fitScale(peak)
        when {
            !started || fit > scale -> {
                scale = fit
                started = true
                shrinkFor = 0.0
            }
            fit < scale -> {
                shrinkFor += seconds
                if (shrinkFor >= SHRINK_AFTER_SECONDS) {
                    scale = fit
                    shrinkFor = 0.0
                }
            }
            else -> shrinkFor = 0.0
        }
        return scale
    }

    fun reset() {
        started = false
        shrinkFor = 0.0
        scale = ScopeMath.SCALE_STEPS.first()
    }

    companion object {
        const val SHRINK_AFTER_SECONDS = 0.6
    }
}
