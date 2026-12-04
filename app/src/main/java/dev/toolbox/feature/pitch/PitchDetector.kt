package dev.toolbox.feature.pitch

import dev.toolbox.feature.sound.Fft
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 一次基频估计。
 *
 * @property frequencyHz 基频（Hz）。
 * @property clarity 清晰度 0..1：归一化平方差函数（NSDF）在选中的那个峰上的值。纯音接近 1，
 *   带泛音的乐音一般 0.9 以上，说话声、噪声、和弦明显更低。
 */
data class PitchEstimate(val frequencyHz: Double, val clarity: Float)

/**
 * 基频估计：McLeod Pitch Method（McLeod、Wyvill，2005，「A smarter way to find pitch」）。
 *
 * 1. 对一个窗口（默认 4096 个采样，48 kHz 下约 85 ms）算归一化平方差函数
 *    NSDF(τ) = 2·r(τ) / m(τ)，r 是自相关，m 是两段的能量和。它在 −1..1 之间，周期 τ 处接近 1，
 *    和音量无关。自相关用补零到两倍长度的 FFT 算（O(N log N)），m 逐个滞后递推。
 * 2. 取「关键极大值」：NSDF 每段正值区间里的最大值（跳过 τ = 0 起的第一段）。
 * 3. 第一个不低于最高关键极大值 [PEAK_THRESHOLD] 倍的关键极大值就是周期。取第一个而不是最高的：
 *    周期的整数倍（2T、3T）处 NSDF 也接近 1，取最高的容易低一个八度。
 * 4. 在这个峰两侧三点上做抛物线插值，周期精确到小数个采样（音分级的精度），峰值就是清晰度。
 *
 * 有状态（复用缓冲），不是线程安全的，同一时间只能在一个线程里调用。
 */
class PitchDetector(val windowSize: Int = DEFAULT_WINDOW) {
    init {
        require(windowSize >= 64 && windowSize and (windowSize - 1) == 0) { "窗口长度必须是 2 的幂：$windowSize" }
    }

    private val fftSize = windowSize * 2
    private val fft = Fft(fftSize)
    private val re = DoubleArray(fftSize)
    private val im = DoubleArray(fftSize)
    private val x = DoubleArray(windowSize)
    private val nsdf = DoubleArray(windowSize / 2 + 2)

    /**
     * 估计 [samples]（长度 [windowSize]，按时间顺序）的基频。范围 [minHz]..[maxHz]；
     * 找不到周期（全零、没有关键极大值、结果在范围外）时返回 null。
     */
    fun detect(
        samples: FloatArray,
        sampleRateHz: Int,
        minHz: Double = MIN_HZ,
        maxHz: Double = MAX_HZ,
    ): PitchEstimate? {
        require(samples.size == windowSize) { "需要 $windowSize 个采样，实际 ${samples.size}" }
        if (sampleRateHz <= 0) return null
        val w = windowSize
        // 最长的滞后：最低频率的周期，再多一个采样给插值；不超过窗口的一半（再长重叠部分太短，NSDF 不可靠）
        val maxLag = min(ceil(sampleRateHz / minHz).toInt() + 1, w / 2)
        val minLag = max(2, floor(sampleRateHz / maxHz).toInt() - 1)
        if (maxLag <= minLag + 2) return null

        // 去直流
        var mean = 0.0
        for (s in samples) mean += s
        mean /= w
        var energy = 0.0
        for (i in 0 until w) {
            val v = samples[i] - mean
            x[i] = v
            energy += v * v
        }
        if (energy <= 0.0) return null

        // 自相关：补零到 2W 做 FFT，功率谱再做一次正变换。功率谱是实的偶函数，正变换等于 N 倍的逆变换
        for (i in 0 until w) {
            re[i] = x[i]
            im[i] = 0.0
        }
        for (i in w until fftSize) {
            re[i] = 0.0
            im[i] = 0.0
        }
        fft.transform(re, im)
        for (k in 0 until fftSize) {
            re[k] = re[k] * re[k] + im[k] * im[k]
            im[k] = 0.0
        }
        fft.transform(re, im)
        val scale = 1.0 / fftSize

        // NSDF：m(τ) = Σ (x[j]² + x[j+τ]²)，j 从 0 到 W−1−τ；m(τ) = m(τ−1) − x[τ−1]² − x[W−τ]²
        var m = 2.0 * energy
        nsdf[0] = 1.0
        val floorM = 2.0 * energy * 1e-9
        for (tau in 1..maxLag) {
            m -= x[tau - 1] * x[tau - 1] + x[w - tau] * x[w - tau]
            nsdf[tau] = if (m > floorM) (2.0 * re[tau] * scale / m).coerceIn(-1.0, 1.0) else 0.0
        }

        val chosen = pickPeak(nsdf, minLag, maxLag) ?: return null
        val a = nsdf[chosen - 1]
        val b = nsdf[chosen]
        val c = nsdf[chosen + 1]
        val denom = a - 2.0 * b + c
        val delta = if (denom < 0.0) (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5) else 0.0
        val period = chosen + delta
        val peak = b - 0.25 * (a - c) * delta
        val frequency = sampleRateHz / period
        if (!frequency.isFinite() || frequency < minHz || frequency > maxHz) return null
        return PitchEstimate(frequency, peak.toFloat().coerceIn(0f, 1f))
    }

    companion object {
        /** 默认窗口：4096 个采样。48 kHz 下 85 ms，最低 30 Hz 的音也有两个半周期。 */
        const val DEFAULT_WINDOW = 4096

        /** 能测的最低 / 最高基频（Hz）。比页面上写的范围（约 30 Hz–4 kHz）各放宽一点，边上的音不会忽有忽无。 */
        const val MIN_HZ = 27.0
        const val MAX_HZ = 4200.0

        /** 第一个达到「最高关键极大值 × 它」的峰就是周期。McLeod 建议 0.8–1.0。 */
        const val PEAK_THRESHOLD = 0.9

        /**
         * 在 NSDF 里选周期所在的峰（整数滞后），找不到为 null。纯函数，单元测试直接用。
         *
         * 跳过 τ = 0 起的第一段正值；之后每段正值区间（从 NSDF 由负变正，到再变回非正）取最大值作为关键极大值，
         * 不贴着 [maxLag]（区间被截断时边上的值不是真正的峰）。选中的峰短于 [minLag] 说明音高超出了上限，返回 null，
         * 而不是退到它的两倍周期（那样 8 kHz 的音会被说成 4 kHz）。
         */
        internal fun pickPeak(nsdf: DoubleArray, minLag: Int, maxLag: Int): Int? {
            var tau = 1
            while (tau <= maxLag && nsdf[tau] > 0.0) tau++
            var bestValue = Double.NEGATIVE_INFINITY
            // 先找出全部关键极大值里的最高值，再从前往后找第一个够高的。两遍扫描，不用分配列表
            var scan = tau
            while (scan <= maxLag) {
                while (scan <= maxLag && nsdf[scan] <= 0.0) scan++
                if (scan > maxLag) break
                var peak = scan
                while (scan <= maxLag && nsdf[scan] > 0.0) {
                    if (nsdf[scan] > nsdf[peak]) peak = scan
                    scan++
                }
                if (peak < maxLag && nsdf[peak] > bestValue) bestValue = nsdf[peak]
            }
            if (bestValue <= 0.0) return null
            val threshold = PEAK_THRESHOLD * bestValue
            scan = tau
            while (scan <= maxLag) {
                while (scan <= maxLag && nsdf[scan] <= 0.0) scan++
                if (scan > maxLag) break
                var peak = scan
                while (scan <= maxLag && nsdf[scan] > 0.0) {
                    if (nsdf[scan] > nsdf[peak]) peak = scan
                    scan++
                }
                if (peak < maxLag && nsdf[peak] >= threshold) return if (peak >= minLag) peak else null
            }
            return null
        }
    }
}
