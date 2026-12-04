package dev.toolbox.feature.reverb

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 一次测量为什么没有结果。 */
enum class ReverbFailure {
    /** 冲击声比环境噪声高得不够（不到 [ReverbMath.MIN_RANGE_DB]），什么都算不出来。 */
    TOO_QUIET,

    /** 衰减太快（不到几十毫秒就落到噪声里），或者根本没有衰减。 */
    TOO_SHORT,

    /** 衰减途中又来了一声（第二次拍手、关门），这次作废。 */
    INTERFERED,
}

/**
 * 一次测量的结果。时间都是秒；某一项的动态范围不够或者曲线上找不到那一段时为 null。
 *
 * @property t20 Schroeder 积分曲线 −5 到 −25 dB 一段的斜率外推到 60 dB。要求动态范围至少 35 dB。
 * @property t30 −5 到 −35 dB 外推，要求至少 45 dB。
 * @property edt 早期衰减时间：0 到 −10 dB 外推，要求至少 20 dB。
 * @property dynamicRangeDb 冲击声的峰值（10 ms 平均）比环境噪声高多少。
 * @property t20Linearity T20 那一段拟合的相关系数（−1..1 取绝对值），越接近 1 越直；没有 T20 时为 null。
 * @property clipped 冲击声削波了：峰值被削平，EDT 偏大、动态范围偏小。
 * @property curveDb 衰减曲线：从峰值起每 [curveStepSeconds] 一点的能量（相对峰值，dB），封底 [CURVE_FLOOR_DB]。
 */
class ReverbResult(
    val t20: Double?,
    val t30: Double?,
    val edt: Double?,
    val dynamicRangeDb: Double,
    val t20Linearity: Double?,
    val clipped: Boolean,
    val curveDb: FloatArray,
    val curveStepSeconds: Double,
) {
    /** 页面上的 RT60：用 T20 外推（手机的动态范围一般只够 T20）。 */
    val rt60: Double? get() = t20

    /** T20 那一段不够直（房间里有两段不同的衰减、或者混进了别的声音），结果只能粗看。 */
    val curved: Boolean get() = (t20Linearity ?: 1.0) < MIN_LINEARITY

    companion object {
        const val CURVE_FLOOR_DB = -60f

        /** 相关系数低于它就提示曲线不直。ISO 3382 用非线性参数 ξ 判断，这里用相关系数近似。 */
        const val MIN_LINEARITY = 0.99
    }
}

/** 分析的结果：成了，或者为什么没成。 */
sealed interface ReverbOutcome {
    data class Success(val result: ReverbResult) : ReverbOutcome
    data class Failure(val reason: ReverbFailure) : ReverbOutcome
}

/**
 * 混响时间的计算（ISO 3382 的冲击声积分法，简化版）。纯函数，单元测试用已知 RT60 的指数衰减噪声验证。
 *
 * 输入是带通滤波后的能量，按 [binSeconds]（约 0.5 ms）一格累加好的序列，和事先测好的环境噪声（每格的能量）。
 *
 * 1. 峰值：能量最大的一格，衰减从这里算起（直达声到达的时刻）。
 * 2. 截断点（Lundeby 法的简化版）：10 ms 一块的能量曲线（dB）上，从峰值到「噪声 + 10 dB」之间做直线拟合，
 *    直线落到噪声电平的时刻就是截断点；再按拟合出的斜率调整块长，重做两遍。
 * 3. Schroeder 反向积分：从截断点往回累加「能量 − 噪声」，加上截断点之后按拟合直线推算的尾巴能量，
 *    得到能量衰减曲线 EDC，以起点归一化成 dB。
 * 4. 在 EDC 上对 0…−10 dB（EDT）、−5…−25 dB（T20）、−5…−35 dB（T30）各做最小二乘直线拟合，斜率换算成衰减 60 dB 的时间。
 *    每一项要求动态范围比这一段的下端再低 10 dB（ISO 3382-2），不够的给 null，不硬算。
 */
object ReverbMath {
    /** 比这还小就什么都不算。EDT 需要 20 dB。 */
    const val MIN_RANGE_DB = 20.0
    const val T20_RANGE_DB = 35.0
    const val T30_RANGE_DB = 45.0

    /** 第一遍拟合用的块长、块长的上下限。 */
    const val BLOCK_SECONDS = 0.010
    const val MIN_BLOCK_SECONDS = 0.005
    const val MAX_BLOCK_SECONDS = 0.050
    private const val BLOCKS_PER_10_DB = 4
    private const val STOP_BLOCKS = 3

    /** 曲线的点距。 */
    const val CURVE_STEP_SECONDS = 0.010

    /** 能算的范围：太短（< 50 ms）、太长（> 20 s）都不可信。 */
    const val MIN_RT_SECONDS = 0.05
    const val MAX_RT_SECONDS = 20.0

    /**
     * @param energy 每格的能量（带通滤波后采样的平方和），从冲击声之前一点开始。
     * @param count 有效格数。
     * @param binSeconds 一格多长。
     * @param noisePerBin 环境噪声每格的能量（冲击声之前测的）。
     */
    fun analyze(energy: DoubleArray, count: Int, binSeconds: Double, noisePerBin: Double, clipped: Boolean = false): ReverbOutcome {
        val n = min(count, energy.size)
        if (n <= 0 || binSeconds <= 0) return ReverbOutcome.Failure(ReverbFailure.TOO_QUIET)
        var peak = 0
        for (i in 1 until n) if (energy[i] > energy[peak]) peak = i

        val noise = max(noisePerBin, TINY)
        // 参考电平：峰值起第一个 10 ms 块的平均
        val firstBlock = max(1, (BLOCK_SECONDS / binSeconds).roundToInt())
        val reference = blockMean(energy, peak, min(n, peak + firstBlock))
        if (reference <= 0) return ReverbOutcome.Failure(ReverbFailure.TOO_QUIET)
        val noiseRelDb = db(noise / reference)
        val range = -noiseRelDb
        if (range < MIN_RANGE_DB) return ReverbOutcome.Failure(ReverbFailure.TOO_QUIET)

        // ---- 截断点 ----
        var blockBins = firstBlock
        var fit = envelopeFit(energy, peak, n, blockBins, binSeconds, reference, noiseRelDb + 10.0)
            ?: return ReverbOutcome.Failure(ReverbFailure.TOO_SHORT)
        repeat(LUNDEBY_ITERATIONS) {
            if (fit.slope >= 0) return ReverbOutcome.Failure(ReverbFailure.TOO_SHORT)
            // 每 10 dB 的衰减分成 4 块
            val seconds = (10.0 / -fit.slope / BLOCKS_PER_10_DB).coerceIn(MIN_BLOCK_SECONDS, MAX_BLOCK_SECONDS)
            blockBins = max(1, (seconds / binSeconds).roundToInt())
            fit = envelopeFit(energy, peak, n, blockBins, binSeconds, reference, noiseRelDb + 7.0) ?: fit
        }
        if (fit.slope >= 0) return ReverbOutcome.Failure(ReverbFailure.TOO_SHORT)
        val crossSeconds = ((noiseRelDb - fit.intercept) / fit.slope).coerceAtLeast(0.0)
        val end = min(n, peak + (crossSeconds / binSeconds).roundToInt()).coerceAtLeast(peak + 1)

        // ---- Schroeder 反向积分，减去噪声，补上截断点之后的尾巴 ----
        val tail = noise * 10.0 / (-fit.slope * LN10) / binSeconds
        val length = end - peak
        val edc = DoubleArray(length)
        var sum = tail
        for (i in length - 1 downTo 0) {
            sum += energy[peak + i] - noise
            edc[i] = sum
        }
        val total = edc[0]
        if (total <= 0) return ReverbOutcome.Failure(ReverbFailure.TOO_QUIET)
        for (i in 0 until length) edc[i] = db(max(edc[i], total * 1e-12) / total)

        val edt = if (range >= MIN_RANGE_DB) edcFit(edc, binSeconds, 0.0, -10.0) else null
        val t20 = if (range >= T20_RANGE_DB) edcFit(edc, binSeconds, -5.0, -25.0) else null
        val t30 = if (range >= T30_RANGE_DB) edcFit(edc, binSeconds, -5.0, -35.0) else null
        if (edt == null && t20 == null && t30 == null) return ReverbOutcome.Failure(ReverbFailure.TOO_SHORT)

        return ReverbOutcome.Success(
            ReverbResult(
                t20 = t20?.seconds,
                t30 = t30?.seconds,
                edt = edt?.seconds,
                dynamicRangeDb = range,
                t20Linearity = t20?.correlation,
                clipped = clipped,
                curveDb = curve(energy, peak, n, binSeconds, reference),
                curveStepSeconds = CURVE_STEP_SECONDS,
            ),
        )
    }

    /** 一段直线拟合：dB = intercept + slope·t（t 从峰值算起，秒）。 */
    private class Line(val slope: Double, val intercept: Double)

    /**
     * 块平均的能量曲线（相对 [reference]，dB），从峰值拟合到连续 [STOP_BLOCKS] 块都不高于 [stopDb] 之前
     * （带通噪声的块平均会上下跳几 dB，单独一块掉下去不算到头）。少于 3 个点时为 null。
     */
    private fun envelopeFit(
        energy: DoubleArray,
        peak: Int,
        n: Int,
        blockBins: Int,
        binSeconds: Double,
        reference: Double,
        stopDb: Double,
    ): Line? {
        val blocks = (n - peak) / blockBins
        if (blocks < 3) return null
        val levels = DoubleArray(blocks) { db(blockMean(energy, peak + it * blockBins, peak + (it + 1) * blockBins) / reference) }
        var stop = blocks
        for (i in 0 until blocks) {
            var below = true
            for (j in i until min(blocks, i + STOP_BLOCKS)) if (levels[j] > stopDb) below = false
            if (below) {
                stop = i
                break
            }
        }
        if (stop < 3) return null
        val acc = Regression()
        for (i in 0 until stop) acc.add((i + 0.5) * blockBins * binSeconds, levels[i])
        return Line(acc.slope(), acc.intercept())
    }

    private class EdcFit(val seconds: Double, val correlation: Double)

    /** 在 EDC 上从第一次降到 [high] dB 拟合到第一次降到 [low] dB，换算成 60 dB 的时间。找不到这一段时为 null。 */
    private fun edcFit(edc: DoubleArray, binSeconds: Double, high: Double, low: Double): EdcFit? {
        var from = -1
        var to = -1
        for (i in edc.indices) {
            if (from < 0 && edc[i] <= high) from = i
            if (edc[i] <= low) {
                to = i
                break
            }
        }
        if (from < 0 || to < 0 || to - from < 3) return null
        val acc = Regression()
        for (i in from..to) acc.add(i * binSeconds, edc[i])
        val slope = acc.slope()
        if (slope >= 0) return null
        val seconds = -60.0 / slope
        if (seconds !in MIN_RT_SECONDS..MAX_RT_SECONDS) return null
        return EdcFit(seconds, abs(acc.correlation()))
    }

    /** 界面上的衰减曲线：每 [CURVE_STEP_SECONDS] 一点，相对参考电平，封底 −60 dB。 */
    private fun curve(energy: DoubleArray, peak: Int, n: Int, binSeconds: Double, reference: Double): FloatArray {
        val step = max(1, (CURVE_STEP_SECONDS / binSeconds).roundToInt())
        val points = (n - peak) / step
        return FloatArray(points) { k ->
            val from = peak + k * step
            db(blockMean(energy, from, from + step) / reference).toFloat().coerceIn(ReverbResult.CURVE_FLOOR_DB, 0f)
        }
    }

    private fun blockMean(energy: DoubleArray, from: Int, to: Int): Double {
        if (to <= from) return 0.0
        var s = 0.0
        for (i in from until to) s += energy[i]
        return s / (to - from)
    }

    private fun db(ratio: Double): Double = if (ratio > 0) 10.0 * log10(ratio) else -300.0

    /** 简单的最小二乘累加器。 */
    private class Regression {
        var count = 0
        private var sx = 0.0
        private var sy = 0.0
        private var sxx = 0.0
        private var sxy = 0.0
        private var syy = 0.0

        fun add(x: Double, y: Double) {
            count++
            sx += x
            sy += y
            sxx += x * x
            sxy += x * y
            syy += y * y
        }

        fun slope(): Double {
            val d = count * sxx - sx * sx
            return if (d != 0.0) (count * sxy - sx * sy) / d else 0.0
        }

        fun intercept(): Double = (sy - slope() * sx) / count

        fun correlation(): Double {
            val vx = count * sxx - sx * sx
            val vy = count * syy - sy * sy
            return if (vx > 0 && vy > 0) (count * sxy - sx * sy) / sqrt(vx * vy) else 0.0
        }
    }

    private const val LUNDEBY_ITERATIONS = 2
    private const val TINY = 1e-30
    private val LN10 = ln(10.0)
}
