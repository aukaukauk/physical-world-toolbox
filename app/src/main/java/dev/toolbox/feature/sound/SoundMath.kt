package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 声级计的纯计算：电平、时间计权、统计、FFT、频段合并、削波。不碰 Android，全部有单元测试。
 * A 计权滤波器在 [AWeightingFilter]。
 *
 * 约定：采样是归一化到 −1..1 的浮点数；dBFS 以满幅方波（均方根 = 1）为 0 dBFS，
 * 所以满幅正弦波是 −3 dBFS。下面的「均方」都是这个尺度上的（满幅方波 = 1）。
 */
object SoundMath {
    /**
     * 未校准时 dBFS → 近似声压级的偏移，「语音识别」音源（`VOICE_RECOGNITION`）。
     *
     * Android 兼容性定义（CDD）5.4.2（SHOULD）：1 kHz、90 dB SPL 的正弦声，在 16 位采样上
     * 的均方根约为 2500（±3 dB），即 20·log10(2500 / 32768) ≈ −22.35 dBFS。所以 SPL ≈ dBFS + 112.35。
     */
    const val VOICE_RECOGNITION_SPL_OFFSET_DB: Float = 112.35f

    /**
     * 未校准时 dBFS → 近似声压级的偏移，「未处理」音源（`UNPROCESSED`）。
     *
     * CDD 5.11（MUST）：1 kHz、94 dB SPL 的正弦声，在 16 位采样上的均方根约为 520，
     * 即 20·log10(520 / 32768) ≈ −35.99 dBFS。所以 SPL ≈ dBFS + 129.99。
     * 和「语音识别」差约 17.6 dB：同一台手机换了音源，原始电平会差这么多，偏移必须跟着音源走。
     */
    const val UNPROCESSED_SPL_OFFSET_DB: Float = 129.99f

    /** 默认偏移（「语音识别」，所有机型都有的那个音源）。 */
    const val UNCALIBRATED_SPL_OFFSET_DB: Float = VOICE_RECOGNITION_SPL_OFFSET_DB

    /**
     * 按实际用上的音源取标称偏移（CDD 的灵敏度）。1 kHz 处 A 计权为 0 dB，所以同一个偏移也适用于 dB(A)。
     */
    fun splOffset(source: MicAudioSource): Float = when (source) {
        MicAudioSource.UNPROCESSED -> UNPROCESSED_SPL_OFFSET_DB
        MicAudioSource.VOICE_RECOGNITION -> VOICE_RECOGNITION_SPL_OFFSET_DB
    }

    /**
     * dBFS → 读数（dB(A)）的总偏移：音源的标称偏移，加上用户校准偏移 [userCalibrationDb]
     * （和参照设备对比得出，按音源分别保存，见 [SoundCalibration]）。
     */
    fun levelOffset(source: MicAudioSource, userCalibrationDb: Float = 0f): Float = splOffset(source) + userCalibrationDb

    /** 电平的下限，避免数字静音时得到 −∞。 */
    const val MIN_DBFS: Float = -120f

    /**
     * 一帧原始信号的交流功率（去掉直流后的均方，即方差）低于它，就算「没有收到声音信号」（dBFS）。
     *
     * 真实的麦克风总有本底噪声，16 位采样上最安静也在 −100 dBFS 上下（换算成声压级约 10 dB，
     * 远低于任何手机麦克风的自噪声）。比这还低，只能是数字静音：系统关闭了麦克风（隐私开关）、
     * 被别的 app 占用，或模拟器没有接主机麦克风。这时给出的分贝数没有意义，不显示、也不计入统计。
     * 用方差而不是均方：一串不变的数（只有直流偏移）也是没有声音。
     */
    const val NO_SIGNAL_DBFS: Float = -110f

    /** 这一帧有没有有效信号，参数是原始信号的均方或方差。见 [NO_SIGNAL_DBFS]。 */
    fun hasSignal(meanSquare: Double): Boolean = meanSquareToDbfs(meanSquare) > NO_SIGNAL_DBFS

    /** IEC 61672-1 的 Fast 时间计权的时间常数：125 ms。 */
    const val FAST_TIME_CONSTANT_S: Double = 0.125

    /**
     * 指数时间计权每个采样的平滑系数 α：`e[n] = e[n−1] + α·(x[n]² − e[n−1])`，α = 1 − e^(−1/(τ·fs))。
     * 这是模拟一阶 RC 积分（时间常数 τ）的精确离散化：阶跃之后 τ 秒到达 1 − 1/e ≈ 63.2 %，
     * 声音停下后以 10·log10(e)/τ dB/s 衰减（Fast 为 34.7 dB/s）。
     */
    fun timeWeightingCoefficient(sampleRateHz: Int, tauSeconds: Double = FAST_TIME_CONSTANT_S): Double =
        1.0 - exp(-1.0 / (tauSeconds * sampleRateHz))

    /** 均方 → 读数（dB），下限 [MIN_DBFS] + 偏移；NaN（还没有数据）原样返回 NaN。 */
    fun levelDb(meanSquare: Double, offset: Float): Float =
        if (meanSquare.isNaN()) Float.NaN else meanSquareToDbfs(meanSquare) + offset

    /** 采样绝对值达到它就算接近满幅（约 −0.09 dBFS，16 位上是 32440）。 */
    const val CLIP_THRESHOLD: Float = 0.99f

    /** 均方根。空数组为 0。 */
    fun rms(samples: FloatArray, from: Int = 0, to: Int = samples.size): Float {
        if (to <= from) return 0f
        var sum = 0.0
        for (i in from until to) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / (to - from)).toFloat()
    }

    /** 均方（能量），Leq 和频段合并都在能量域里算。 */
    fun meanSquare(samples: FloatArray, from: Int = 0, to: Int = samples.size): Double {
        if (to <= from) return 0.0
        var sum = 0.0
        for (i in from until to) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sum / (to - from)
    }

    /** 均方根 → dBFS，下限 [MIN_DBFS]。 */
    fun rmsToDbfs(rms: Float): Float {
        if (rms <= 0f) return MIN_DBFS
        return (20.0 * log10(rms.toDouble())).toFloat().coerceAtLeast(MIN_DBFS)
    }

    /** 均方 → dBFS，下限 [MIN_DBFS]。 */
    fun meanSquareToDbfs(meanSquare: Double): Float {
        if (meanSquare <= 0.0) return MIN_DBFS
        return (10.0 * log10(meanSquare)).toFloat().coerceAtLeast(MIN_DBFS)
    }

    /** dBFS → 未校准的近似声压级。 */
    fun dbfsToApproxSpl(dbfs: Float, offset: Float = UNCALIBRATED_SPL_OFFSET_DB): Float = dbfs + offset

    /** 有没有采样接近满幅。 */
    fun isClipping(samples: FloatArray, from: Int = 0, to: Int = samples.size, threshold: Float = CLIP_THRESHOLD): Boolean {
        for (i in from until to) if (abs(samples[i]) >= threshold) return true
        return false
    }

    /** 电平条亮几段：30 dB 全灭、85 dB 全亮（和原型一致），四舍五入。 */
    fun litSegments(spl: Float, segments: Int = LEVEL_SEGMENTS, low: Float = LEVEL_BAR_LOW_DB, high: Float = LEVEL_BAR_HIGH_DB): Int =
        ((spl - low) / (high - low) * segments).roundToInt().coerceIn(0, segments)

    const val LEVEL_SEGMENTS = 24
    const val LEVEL_BAR_LOW_DB = 30f
    const val LEVEL_BAR_HIGH_DB = 85f

    /** Hann 窗：w[n] = 0.5·(1 − cos(2πn / (N − 1)))，两端为 0、中间为 1。 */
    fun hannWindow(size: Int): FloatArray {
        if (size == 1) return floatArrayOf(1f)
        return FloatArray(size) { n -> (0.5 * (1.0 - cos(2.0 * PI * n / (size - 1)))).toFloat() }
    }

    /** 频段的边界（Hz），[count] + 1 个，从 [lowHz] 到 [highHz] 按对数均分。 */
    fun logBandEdges(count: Int = SPECTRUM_BANDS, lowHz: Float = SPECTRUM_LOW_HZ, highHz: Float = SPECTRUM_HIGH_HZ): FloatArray {
        val ratio = highHz / lowHz
        return FloatArray(count + 1) { j -> (lowHz * ratio.toDouble().pow(j.toDouble() / count)).toFloat() }
    }

    const val SPECTRUM_BANDS = 28
    const val SPECTRUM_LOW_HZ = 20f
    const val SPECTRUM_HIGH_HZ = 20_000f
    const val FFT_SIZE = 4096

    /**
     * 把单边功率谱（[binPower]，下标 k 对应 k·[binHz] Hz）合并成按对数分布的频段，每段是段内各 bin 的
     * 功率之和。低频段可能一个 bin 都不包含（4096 点 / 48 kHz 时 bin 宽约 11.7 Hz），
     * 这时在频段几何中心两侧的两个 bin 之间按距离线性插值。不取「最近的 bin」：那样相邻的空频段
     * 和它旁边的频段会取到同一个 bin，最左两根柱子永远一样高。
     *
     * 结果写进 [out]（长度 edges.size − 1）并返回它；每帧都算时传同一个数组，免得反复分配。
     */
    fun aggregateBands(
        binPower: DoubleArray,
        binHz: Float,
        edges: FloatArray,
        out: DoubleArray = DoubleArray(edges.size - 1),
    ): DoubleArray {
        for (b in 0 until edges.size - 1) {
            val lo = edges[b]
            val hi = edges[b + 1]
            val first = ceilBin(lo, binHz).coerceAtLeast(1)
            var sum = 0.0
            var any = false
            var k = first
            while (k < binPower.size && k * binHz < hi) {
                sum += binPower[k]
                any = true
                k++
            }
            if (!any) sum = interpolatedPower(binPower, sqrt(lo * hi) / binHz)
            out[b] = sum
        }
        return out
    }

    /** 在小数 bin 位置 [position] 处，相邻两个 bin 的功率线性插值。不用第 0 个 bin（直流）。 */
    fun interpolatedPower(binPower: DoubleArray, position: Float): Double {
        val last = binPower.size - 1
        if (last < 1) return 0.0
        val p = position.toDouble().coerceIn(1.0, last.toDouble())
        val k = p.toInt().coerceAtMost(last - 1).coerceAtLeast(1)
        if (k >= last) return binPower[last]
        val t = p - k
        return binPower[k] * (1 - t) + binPower[k + 1] * t
    }

    private fun ceilBin(hz: Float, binHz: Float): Int {
        val k = (hz / binHz).toInt()
        return if (k * binHz < hz) k + 1 else k
    }

    /** 最大值的下标；全空返回 −1。 */
    fun argMax(values: DoubleArray): Int {
        var best = -1
        var bestValue = Double.NEGATIVE_INFINITY
        for (i in values.indices) if (values[i] > bestValue) {
            bestValue = values[i]
            best = i
        }
        return best
    }

    /**
     * 频段 [lo, hi) 里最强的 bin 的频率，用相邻三个 bin 的对数幅度做抛物线插值，精度远高于 bin 宽。
     * 频段里没有 bin 时返回频段的几何中心。
     */
    fun peakFrequencyInBand(binPower: DoubleArray, binHz: Float, lo: Float, hi: Float): Float {
        val first = ceilBin(lo, binHz).coerceAtLeast(1)
        var best = -1
        var k = first
        while (k < binPower.size && k * binHz < hi) {
            if (best < 0 || binPower[k] > binPower[best]) best = k
            k++
        }
        if (best < 0) return sqrt(lo * hi)
        return interpolatedPeakHz(binPower, best, binHz)
    }

    /** 抛物线插值：在对数功率上用 k−1、k、k+1 三点拟合，返回顶点频率。 */
    fun interpolatedPeakHz(binPower: DoubleArray, k: Int, binHz: Float): Float {
        if (k <= 0 || k >= binPower.size - 1) return k * binHz
        val a = ln(binPower[k - 1])
        val b = ln(binPower[k])
        val c = ln(binPower[k + 1])
        val denom = a - 2 * b + c
        val delta = if (denom == 0.0) 0.0 else (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
        return ((k + delta) * binHz).toFloat()
    }

    private fun ln(x: Double): Double = kotlin.math.ln(x.coerceAtLeast(1e-30))

    /** 频段功率（均方）→ 柱高比例 0..1：[floorDb] 以下为 0，[ceilDb] 以上为 1。 */
    fun bandHeight(power: Double, floorDb: Float = SPECTRUM_FLOOR_DB, ceilDb: Float = SPECTRUM_CEIL_DB): Float {
        val db = meanSquareToDbfs(power)
        return ((db - floorDb) / (ceilDb - floorDb)).coerceIn(0f, 1f)
    }

    /** 频谱柱的显示范围（dBFS，按频段能量）。安静的房间大约在下限附近，大声说话接近上限的一半。 */
    const val SPECTRUM_FLOOR_DB = -100f
    const val SPECTRUM_CEIL_DB = -20f

    /**
     * 物理参照的分档，按 A 计权声级 dB(A) 划分：夜间卧室约 25–35、安静的办公室 40–50、
     * 一米外正常交谈 55–65、繁忙的街边 70–80、地铁车厢 80 以上（常见的 dB(A) 参考值）。
     */
    fun referenceBucket(spl: Float): Int = when {
        spl < 30f -> 0
        spl < 40f -> 1
        spl < 52f -> 2
        spl < 66f -> 3
        spl < 80f -> 4
        else -> 5
    }
}

/**
 * 声级计的统计：能量平均（LAeq）和 LAF 的最小 / 最大。
 *
 * 全部在能量域（均方，满幅方波 = 1）里累计，输出时再按偏移换成分贝：
 * 偏移（音源灵敏度、以后的用户校准）变了，已有的统计跟着整体平移，不用清空。
 *
 * 平均是 A 计权采样平方的时间平均再取对数，不是把分贝数直接平均：
 * 40 dB 和 60 dB 各一秒，LAeq 是 57 dB，不是 50 dB。
 */
class LevelStatistics {
    /** A 计权采样的平方和。按帧加进来，每帧先在帧内求和，几小时累计下来也不丢精度。 */
    private var energySum = 0.0
    private var sampleCount = 0L

    /** LAF 的最小值（均方）；没有数据为 NaN。 */
    var minMeanSquare: Double = Double.NaN
        private set

    /** LAF 的最大值（均方）；没有数据为 NaN。 */
    var maxMeanSquare: Double = Double.NaN
        private set

    val isEmpty: Boolean get() = sampleCount == 0L

    /**
     * 加入一帧。
     *
     * @param sumOfSquares 这一帧 A 计权采样的平方和。
     * @param samples 这一帧的采样数。
     * @param fastMin 这一帧里 LAF 的最小值（均方）；NaN 表示这一帧不计最小 / 最大（例如刚起步）。
     * @param fastMax 这一帧里 LAF 的最大值（均方）；NaN 同上。
     */
    fun add(sumOfSquares: Double, samples: Int, fastMin: Double, fastMax: Double) {
        if (samples <= 0) return
        energySum += sumOfSquares
        sampleCount += samples
        if (!fastMin.isNaN() && (minMeanSquare.isNaN() || fastMin < minMeanSquare)) minMeanSquare = fastMin
        if (!fastMax.isNaN() && (maxMeanSquare.isNaN() || fastMax > maxMeanSquare)) maxMeanSquare = fastMax
    }

    /** LAeq 的均方：能量平均；没有数据为 NaN。 */
    val leqMeanSquare: Double
        get() = if (sampleCount == 0L) Double.NaN else energySum / sampleCount
}

/**
 * 基 2 的复数 FFT（就地、迭代），大小固定为 2 的幂。旋转因子和位反转表在构造时算好，
 * 同一个对象可以反复用，但不是线程安全的。
 */
class Fft(val size: Int) {
    init {
        require(size >= 2 && size and (size - 1) == 0) { "FFT 大小必须是 2 的幂：$size" }
    }

    private val cosTable = DoubleArray(size / 2) { cos(2.0 * PI * it / size) }
    private val sinTable = DoubleArray(size / 2) { -sin(2.0 * PI * it / size) }
    private val reversed = IntArray(size).also { table ->
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** 就地变换。[re]、[im] 长度都是 [size]。 */
    fun transform(re: DoubleArray, im: DoubleArray) {
        require(re.size == size && im.size == size)
        for (i in 0 until size) {
            val j = reversed[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var start = 0
            while (start < size) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosTable[k]
                    val wi = sinTable[k]
                    val l = j + half
                    val tr = re[l] * wr - im[l] * wi
                    val ti = re[l] * wi + im[l] * wr
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += len
            }
            len *= 2
        }
    }
}

/**
 * 加 Hann 窗做 FFT，得到单边功率谱（每个 bin 的均方贡献）。归一化使各 bin 之和约等于信号的均方：
 * 幅度为 A 的正弦，主瓣各 bin 加起来约为 A²/2。
 */
class PowerSpectrum(val size: Int = SoundMath.FFT_SIZE) {
    private val fft = Fft(size)
    private val window = SoundMath.hannWindow(size)
    private val windowPower: Double = window.sumOf { it.toDouble() * it } / size
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)

    /** 结果的长度是 size / 2，下标 k 对应 k·采样率/size Hz。[out] 可以复用。 */
    fun compute(samples: FloatArray, out: DoubleArray = DoubleArray(size / 2)): DoubleArray {
        require(samples.size == size)
        for (i in 0 until size) {
            re[i] = samples[i].toDouble() * window[i]
            im[i] = 0.0
        }
        fft.transform(re, im)
        val scale = 2.0 / (size.toDouble() * size * windowPower)
        out[0] = (re[0] * re[0] + im[0] * im[0]) * scale / 2
        for (k in 1 until size / 2) out[k] = (re[k] * re[k] + im[k] * im[k]) * scale
        return out
    }
}
