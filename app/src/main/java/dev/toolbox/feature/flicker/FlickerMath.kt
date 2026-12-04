package dev.toolbox.feature.flicker

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一次分析的结果。
 *
 * @property percentFlicker 调制深度（IES 的 percent flicker）：(最大 − 最小) / (最大 + 最小)，0..1。
 * @property flickerIndex IES 闪烁指数：一个周期里高于平均值的那部分面积 / 总面积，0..1。
 * @property amplitude 基波的相对幅度（相对平均亮度），已按曝光时间修正。
 * @property fit 正弦模型解释了去掉缓变趋势后多少比例的起伏（0..1）；越接近 1 越像真闪烁，画面纹理会让它变小。
 */
data class FlickerResult(
    val frequencyHz: Double,
    val percentFlicker: Double,
    val flickerIndex: Double,
    val amplitude: Double,
    val fit: Double,
)

/** 判断结果。 */
sealed interface FlickerVerdict {
    data class Detected(val result: FlickerResult) : FlickerVerdict

    /** 测到了，但没有达到闪烁的门槛（明确的「未检测到闪烁」）。 */
    data object None : FlickerVerdict

    /** 太暗，信号淹没在噪声里，不下结论。 */
    data object TooDark : FlickerVerdict
}

/**
 * 频闪检测的纯计算：卷帘快门条纹法。
 *
 * 曝光时间很短（约 1/4000 s）时，传感器逐行开始曝光，每一行看到的是不同时刻的亮度：灯在闪，画面上就出现
 * 横条纹。第 r 行的时刻 ≈ r × 行时间（行时间 = 卷帘读出时间 `SENSOR_ROLLING_SHUTTER_SKEW` / 行数），
 * 于是「每行的平均亮度」就是一段按行时间采样的亮度波形。
 *
 * 1. 每帧：每行平均（线性亮度）→ 除以二次拟合的缓变趋势（暗角、画面的明暗过渡）→ 相对起伏。
 * 2. 去掉静止的部分：各帧相对起伏的平均值是画面本身的明暗（门框、百叶窗、文字），闪烁条纹因为帧间隔
 *    不是闪烁周期的整数倍，每帧位置都不同，平均后基本抵消。频率搜索和「是不是闪烁」的判断只看减掉平均后的
 *    「会动的」部分，画面纹理不会被当成闪烁。（帧时长定在 37.3 ms，常见的闪烁频率在帧间都会移动。）
 * 3. 频率：在 50 Hz–2.5 kHz 上按 0.5% 的间隔，对每个候选频率做「趋势 + 正弦」最小二乘拟合，
 *    各帧的相位各自拟合、频率共用；解释的方差最大的那个频率再用黄金分割细化。
 *    一帧里只有几个周期（100 Hz 在 30 ms 的读出时间里只有 3 个周期）时，直接拟合比 FFT 取峰值准得多。
 * 4. 波形：在找到的频率上连同 2–5 次谐波一起拟合（用没减平均的相对起伏，幅度不受影响），
 *    每次谐波按曝光时间的方框积分（sinc）修正幅度，重建一个周期的相对波形，算调制深度和闪烁指数（各帧平均）。
 */
internal object FlickerMath {

    const val MIN_HZ = 50.0
    const val MAX_HZ = 2500.0
    const val MAX_HARMONICS = 5

    /** 基波相对幅度达到 0.5%、并且拟合解释了 40% 以上的起伏，才算检测到闪烁。 */
    const val DETECT_AMPLITUDE = 0.005
    const val DETECT_FIT = 0.4

    /** 曝光积分把这次谐波压到 20% 以下就不用了（修正会把噪声放大 5 倍以上）。 */
    private const val MIN_SINC = 0.2
    private const val GRID_RATIO = 1.005
    private const val WAVE_POINTS = 720

    /**
     * @param profiles 每帧每行的平均线性亮度，行数相同，按时间顺序。
     * @param rowTimeNanos 相邻两行开始曝光的时间差。
     * @param exposureNanos 曝光时间；不知道时为 null（不修正）。
     * @return 数据不够（少于 2 帧、行数太少、频率范围为空）时为 null。
     */
    fun analyze(profiles: List<FloatArray>, rowTimeNanos: Double, exposureNanos: Double?): FlickerResult? {
        if (profiles.isEmpty() || rowTimeNanos <= 0) return null
        val h = profiles[0].size
        if (h < 32 || profiles.any { it.size != h }) return null
        val rowSec = rowTimeNanos * 1e-9
        val fMin = max(MIN_HZ, 1.5 / (h * rowSec))
        var fMax = min(MAX_HZ, 0.35 / rowSec)
        if (exposureNanos != null && exposureNanos > 0) fMax = min(fMax, upperLimitHz(exposureNanos * 1e-9))
        if (fMin >= fMax) return null

        val trend = trendBasis(h)
        val residuals = profiles.mapNotNull { relative(it, trend) }
        if (residuals.size < MIN_FRAMES) return null
        // 静止部分（画面本身）= 各帧平均；会动的部分 = 每帧减去它
        val still = DoubleArray(h) { r -> residuals.sumOf { it[r] } / residuals.size }
        val moving = residuals.map { e -> DoubleArray(h) { e[it] - still[it] } }
        val movingTotal = moving.sumOf { e -> e.sumOf { it * it } }
        if (movingTotal <= 0) return null

        // 粗搜
        var bestF = fMin
        var bestScore = -1.0
        var f = fMin
        while (f <= fMax) {
            val s = score(f * rowSec, moving, trend)
            if (s > bestScore) {
                bestScore = s
                bestF = f
            }
            f *= GRID_RATIO
        }
        // 细化（黄金分割求最大值）
        var a = max(fMin, bestF / GRID_RATIO)
        var b = min(fMax, bestF * GRID_RATIO)
        val g = (sqrt(5.0) - 1) / 2
        var c = b - g * (b - a)
        var d = a + g * (b - a)
        var sc = score(c * rowSec, moving, trend)
        var sd = score(d * rowSec, moving, trend)
        while (b - a > 1e-4 * bestF) {
            if (sc > sd) {
                b = d
                d = c
                sd = sc
                c = b - g * (b - a)
                sc = score(c * rowSec, moving, trend)
            } else {
                a = c
                c = d
                sc = sd
                d = a + g * (b - a)
                sd = score(d * rowSec, moving, trend)
            }
        }
        val freq = (a + b) / 2
        val exposureSec = exposureNanos?.times(1e-9)
        val dynamic = harmonicFit(freq, rowSec, exposureSec, moving, trend)
        val shape = harmonicFit(freq, rowSec, exposureSec, residuals, trend)
        return FlickerResult(
            frequencyHz = freq,
            percentFlicker = shape.percent,
            flickerIndex = shape.index,
            amplitude = shape.amplitude,
            fit = (dynamic.explained / movingTotal).coerceIn(0.0, 1.0),
        )
    }

    /** 至少要几帧：少了「静止部分」估不准。 */
    const val MIN_FRAMES = 4

    /** 判断：太暗不下结论；基波幅度和拟合度都过门槛才算闪烁。 */
    fun verdict(result: FlickerResult?, tooDark: Boolean): FlickerVerdict = when {
        tooDark -> FlickerVerdict.TooDark
        result != null && result.amplitude >= DETECT_AMPLITUDE && result.fit >= DETECT_FIT -> FlickerVerdict.Detected(result)
        else -> FlickerVerdict.None
    }

    /** 两次结果的频率相差不到 3% 才算稳定（避免一次偶然的误判）。 */
    fun agrees(a: FlickerResult, b: FlickerResult): Boolean =
        abs(a.frequencyHz - b.frequencyHz) <= 0.03 * max(a.frequencyHz, b.frequencyHz)

    /** 曝光时间是方框积分：频率 f 的幅度被乘上 sinc(f·T)。 */
    fun exposureGain(hz: Double, exposureSec: Double?): Double {
        if (exposureSec == null || exposureSec <= 0) return 1.0
        val x = PI * hz * exposureSec
        return if (x < 1e-9) 1.0 else sin(x) / x
    }

    /** 这个曝光时间下还能测到的最高频率（基波的 sinc 不低于 0.2）。 */
    fun upperLimitHz(exposureSec: Double): Double {
        // x = π f T。sinc(x) = 0.2 在 x ≈ 2.6 处；这里取 2.4（sinc ≈ 0.28），偏保守
        return min(MAX_HZ, 2.4 / (PI * exposureSec))
    }

    // ── 显示 ──

    /** 「120.0」；1000 Hz 以上取整「1250」。 */
    fun formatHz(hz: Double): String =
        if (hz < 1000) String.format(Locale.ROOT, "%.1f", hz) else hz.roundToInt().toString()

    fun formatPercent(fraction: Double): String = "${(fraction * 100).roundToInt()}%"

    fun formatIndex(index: Double): String = String.format(Locale.ROOT, "%.2f", index)

    /** 毫秒，一位小数：「30.2」。 */
    fun formatMillis(nanos: Long): String = String.format(Locale.ROOT, "%.1f", nanos / 1e6)

    /** 「1/4000」「1/250」；曝光时间的倒数取整。 */
    fun formatExposure(nanos: Long): String {
        val inv = 1e9 / nanos
        return if (inv >= 1.5) "1/${inv.roundToInt()}" else String.format(Locale.ROOT, "%.1f", nanos / 1e9)
    }

    // ── 内部 ──

    /** 行坐标上 1、x、x² 的正交归一基（x 把行号映射到 −1..1）。 */
    private fun trendBasis(h: Int): Array<DoubleArray> {
        val mid = (h - 1) / 2.0
        val raw = arrayOf(
            DoubleArray(h) { 1.0 },
            DoubleArray(h) { (it - mid) / mid },
            DoubleArray(h) { ((it - mid) / mid).let { x -> x * x } },
        )
        val out = ArrayList<DoubleArray>(3)
        for (v in raw) {
            val w = v.copyOf()
            for (q in out) {
                val p = dot(w, q)
                for (i in w.indices) w[i] -= p * q[i]
            }
            val n = sqrt(dot(w, w))
            for (i in w.indices) w[i] /= n
            out += w
        }
        return out.toTypedArray()
    }

    /** 一帧的相对起伏：除以二次趋势再减 1，然后去掉趋势分量。太暗、有坏值的帧返回 null。 */
    private fun relative(profile: FloatArray, trend: Array<DoubleArray>): DoubleArray? {
        val p = DoubleArray(profile.size) { profile[it].toDouble() }
        if (p.any { !it.isFinite() }) return null
        val fit = project(p, trend)
        val floor = (fit.maxOrNull() ?: 0.0) * 0.05
        if (floor <= 0) return null
        val q = DoubleArray(p.size) { p[it] / max(fit[it], floor) - 1 }
        val back = project(q, trend)
        for (i in q.indices) q[i] -= back[i]
        return q
    }

    /** v 在趋势基上的投影。 */
    private fun project(v: DoubleArray, basis: Array<DoubleArray>): DoubleArray {
        val out = DoubleArray(v.size)
        for (q in basis) {
            val p = dot(v, q)
            for (i in out.indices) out[i] += p * q[i]
        }
        return out
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var s = 0.0
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /**
     * 频率 [cyclesPerRow] 的正弦（去掉趋势分量后）在各帧里解释的方差之和。
     * 各帧的残差已经和趋势正交，所以和 cos、sin 的内积不必先投影；格拉姆矩阵要用投影后的。
     */
    private fun score(cyclesPerRow: Double, residuals: List<DoubleArray>, trend: Array<DoubleArray>): Double {
        val h = residuals[0].size
        val w = 2 * PI * cyclesPerRow
        val cw = cos(w)
        val sw = sin(w)
        var c = 1.0
        var s = 0.0
        var cc = 0.0
        var ss = 0.0
        var cs = 0.0
        val qc = DoubleArray(trend.size)
        val qs = DoubleArray(trend.size)
        val ec = DoubleArray(residuals.size)
        val es = DoubleArray(residuals.size)
        for (r in 0 until h) {
            cc += c * c
            ss += s * s
            cs += c * s
            for (j in trend.indices) {
                qc[j] += trend[j][r] * c
                qs[j] += trend[j][r] * s
            }
            for (k in residuals.indices) {
                val e = residuals[k][r]
                ec[k] += e * c
                es[k] += e * s
            }
            // 旋转到下一行
            val nc = c * cw - s * sw
            s = s * cw + c * sw
            c = nc
        }
        for (j in trend.indices) {
            cc -= qc[j] * qc[j]
            ss -= qs[j] * qs[j]
            cs -= qc[j] * qs[j]
        }
        val det = cc * ss - cs * cs
        if (det <= 1e-9 * max(cc * ss, 1e-30)) return 0.0
        var explained = 0.0
        for (k in residuals.indices) {
            // bᵀ G⁻¹ b
            explained += (ss * ec[k] * ec[k] - 2 * cs * ec[k] * es[k] + cc * es[k] * es[k]) / det
        }
        return explained
    }

    /** 谐波拟合的结果：解释的平方和、基波幅度、调制深度、闪烁指数（后三项是各帧平均）。 */
    private class HarmonicFit(val explained: Double, val amplitude: Double, val percent: Double, val index: Double)

    /** 在频率 [hz] 上连同谐波一起拟合，重建一个周期的波形，算调制深度和闪烁指数。 */
    private fun harmonicFit(
        hz: Double,
        rowSec: Double,
        exposureSec: Double?,
        residuals: List<DoubleArray>,
        trend: Array<DoubleArray>,
    ): HarmonicFit {
        val h = residuals[0].size
        val nyquistSafe = 0.4 / rowSec
        val gains = ArrayList<Double>()
        for (n in 1..MAX_HARMONICS) {
            if (n * hz > nyquistSafe) break
            val gain = exposureGain(n * hz, exposureSec)
            if (abs(gain) < MIN_SINC) break
            gains += gain
        }
        val harmonics = max(1, gains.size)
        if (gains.isEmpty()) gains += exposureGain(hz, exposureSec)
        // 设计矩阵：趋势 3 列 + 每次谐波 cos、sin 两列
        val cols = trend.size + 2 * harmonics
        val design = Array(cols) { DoubleArray(h) }
        for (j in trend.indices) trend[j].copyInto(design[j])
        for (n in 1..harmonics) {
            val w = 2 * PI * hz * rowSec * n
            for (r in 0 until h) {
                design[trend.size + 2 * (n - 1)][r] = cos(w * r)
                design[trend.size + 2 * (n - 1) + 1][r] = sin(w * r)
            }
        }
        val gram = Array(cols) { i -> DoubleArray(cols) { j -> dot(design[i], design[j]) } }
        var explained = 0.0
        var amplitude = 0.0
        var percent = 0.0
        var index = 0.0
        for (e in residuals) {
            val rhs = DoubleArray(cols) { dot(design[it], e) }
            val coef = solve(gram, rhs) ?: continue
            explained += coef.indices.sumOf { coef[it] * rhs[it] }
            // 各次谐波按曝光积分修正后的系数
            val a = DoubleArray(harmonics) { coef[trend.size + 2 * it] / gains[it] }
            val b = DoubleArray(harmonics) { coef[trend.size + 2 * it + 1] / gains[it] }
            amplitude += sqrt(a[0] * a[0] + b[0] * b[0])
            val wave = DoubleArray(WAVE_POINTS) { p ->
                val t = 2 * PI * p / WAVE_POINTS
                var v = 1.0
                for (n in 0 until harmonics) v += a[n] * cos((n + 1) * t) + b[n] * sin((n + 1) * t)
                max(v, 0.0)
            }
            val hi = wave.max()
            val lo = wave.min()
            percent += if (hi + lo > 0) (hi - lo) / (hi + lo) else 0.0
            val mean = wave.average()
            val sum = wave.sum()
            index += if (sum > 0) wave.sumOf { max(it - mean, 0.0) } / sum else 0.0
        }
        val k = residuals.size
        return HarmonicFit(
            explained = explained,
            amplitude = amplitude / k,
            percent = (percent / k).coerceIn(0.0, 1.0),
            index = (index / k).coerceIn(0.0, 1.0),
        )
    }

    /** 小型线性方程组（高斯消元，部分主元）；奇异时返回 null。 */
    private fun solve(m: Array<DoubleArray>, rhs: DoubleArray): DoubleArray? {
        val n = rhs.size
        val a = Array(n) { m[it].copyOf() }
        val b = rhs.copyOf()
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-12) return null
            if (pivot != col) {
                val t = a[pivot]
                a[pivot] = a[col]
                a[col] = t
                val tb = b[pivot]
                b[pivot] = b[col]
                b[col] = tb
            }
            for (r in col + 1 until n) {
                val f = a[r][col] / a[col][col]
                if (f == 0.0) continue
                for (c in col until n) a[r][c] -= f * a[col][c]
                b[r] -= f * b[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = b[r]
            for (c in r + 1 until n) s -= a[r][c] * x[c]
            x[r] = s / a[r][r]
        }
        return x
    }
}

/** 一组手动曝光参数。 */
data class FlickerExposure(val exposureNanos: Long, val iso: Int)

/**
 * 手动曝光的可调范围和调整规则（纯计算）。
 *
 * 曝光时间越短，能测的频率越高（曝光是一段时间里的积分，会把快的闪烁抹平），所以先用 1/4000 s。
 * 画面太暗时依次：ISO 加到最大模拟增益 → 曝光时间加长到 1/1000 s → ISO 加到最大（数字增益）；
 * 太亮时按相反的顺序减。目标是线性亮度的平均值落在 [LOW_LEVEL]..[HIGH_LEVEL]：
 * 留出余量，100% 调制的闪烁亮的时候也不过曝。
 */
data class FlickerExposureLimits(
    val shortestNanos: Long,
    val longestNanos: Long,
    val isoMin: Int,
    val isoMax: Int,
    val isoAnalogMax: Int,
) {
    /** 起点：最短曝光 + 最大模拟增益（再往上是数字增益，噪声大）。 */
    val start: FlickerExposure get() = FlickerExposure(shortestNanos, isoAnalogMax)

    /** 曝光时间和 ISO 都到头了，不能再亮。 */
    fun maxed(e: FlickerExposure): Boolean = e.iso >= isoMax && e.exposureNanos >= longestNanos

    /** 按画面的线性亮度调一步；不用调或调不动时返回 null。 */
    fun adjust(level: Double, e: FlickerExposure): FlickerExposure? = when {
        level < LOW_LEVEL -> when {
            e.iso < isoAnalogMax -> e.copy(iso = min(isoAnalogMax, (e.iso * UP).roundToInt()))
            e.exposureNanos < longestNanos -> e.copy(exposureNanos = min(longestNanos, e.exposureNanos * 2))
            e.iso < isoMax -> e.copy(iso = min(isoMax, (e.iso * UP).roundToInt()))
            else -> null
        }
        level > HIGH_LEVEL -> when {
            e.iso > isoAnalogMax -> e.copy(iso = max(isoAnalogMax, (e.iso * DOWN).roundToInt()))
            e.exposureNanos > shortestNanos -> e.copy(exposureNanos = max(shortestNanos, e.exposureNanos / 2))
            e.iso > isoMin -> e.copy(iso = max(isoMin, (e.iso * DOWN).roundToInt()))
            else -> null
        }
        else -> null
    }

    companion object {
        const val TARGET_EXPOSURE_NANOS = 250_000L
        const val LONGEST_EXPOSURE_NANOS = 1_000_000L
        const val LOW_LEVEL = 0.08
        const val HIGH_LEVEL = 0.4
        private const val UP = 1.6
        private const val DOWN = 0.6

        /** 从相机能力算范围；设备不报告手动曝光范围时返回 null。 */
        fun of(exposureRange: LongRange?, isoRange: IntRange?, maxAnalogIso: Int?): FlickerExposureLimits? {
            if (exposureRange == null || isoRange == null || exposureRange.isEmpty() || isoRange.isEmpty()) return null
            val shortest = TARGET_EXPOSURE_NANOS.coerceIn(exposureRange.first, exposureRange.last)
            val longest = LONGEST_EXPOSURE_NANOS.coerceIn(shortest, exposureRange.last)
            val analog = (maxAnalogIso ?: isoRange.last).coerceIn(isoRange.first, isoRange.last)
            return FlickerExposureLimits(shortest, longest, isoRange.first, isoRange.last, analog)
        }
    }
}

/** 卷帘快门的时间换算（纯计算）。 */
internal object RollingShutter {

    /** 相机不报告读出时间时：按帧时长的 90% 估计，帧时长超过 1/30 s 的部分算作帧间空白。 */
    private const val ESTIMATED_FRACTION = 0.9
    private const val NOMINAL_FRAME_NANOS = 33_333_333L

    /**
     * 读出时间（第一行到最后一行开始曝光的时间）和它是不是估计的。
     * 优先用 `SENSOR_ROLLING_SHUTTER_SKEW`；没有时按帧时长估计；都没有返回 null。
     */
    fun readout(skewNanos: Long?, frameDurationNanos: Long?): Pair<Long, Boolean>? {
        if (skewNanos != null && skewNanos > 0) return skewNanos to false
        if (frameDurationNanos == null || frameDurationNanos <= 0) return null
        return (min(frameDurationNanos, NOMINAL_FRAME_NANOS) * ESTIMATED_FRACTION).roundToLong() to true
    }

    /**
     * 分析帧相邻两行的时间差。读出时间对应整个有效像素区域的高度；画面被裁切（数码变焦）时
     * 分析帧只覆盖其中一段，按裁切高度 / 有效高度折算。不知道裁切时按不裁切算。
     */
    fun rowTimeNanos(readoutNanos: Long, rows: Int, cropHeight: Int?, activeHeight: Int): Double {
        if (rows <= 0) return 0.0
        val fraction = if (cropHeight == null || cropHeight <= 0 || activeHeight <= 0) {
            1.0
        } else {
            (cropHeight.toDouble() / activeHeight).coerceIn(0.1, 1.0)
        }
        return readoutNanos * fraction / rows
    }
}
