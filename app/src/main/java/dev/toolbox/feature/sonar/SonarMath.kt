package dev.toolbox.feature.sonar

import dev.toolbox.feature.sound.Fft
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 声呐测距的纯计算：发什么声、声速、距离换算、格式化。单元测试覆盖。
 *
 * 原理：扬声器发一声很短的高频扫频（chirp），麦克风同时在录。录音和 chirp 做互相关（匹配滤波），
 * 先出现的最强峰是扬声器直接传到麦克风的声音（直达声），之后的峰是前方物体反射回来的回波。
 * 回波比直达声晚 Δt，距离 D = c·Δt / 2。直达声当作时间零点，所以不需要知道扬声器和麦克风各自的延迟；
 * 代价是把扬声器和麦克风当成在同一点（实际差几厘米，距离会差这个的一半左右）。
 */
object SonarMath {
    /** chirp 从 6 kHz 扫到 16 kHz：手机扬声器和麦克风在这一段都还行，又避开了大部分环境噪声。 */
    const val CHIRP_LOW_HZ = 6_000.0
    const val CHIRP_HIGH_HZ = 16_000.0

    /** chirp 长 5 ms。压缩后的脉冲宽约 1 / 10 kHz = 0.1 ms，对应距离约 2 cm。 */
    const val CHIRP_SECONDS = 0.005

    /** 每 0.25 s 发一声：上一声的回响基本散了，最远 6 m 的回波 35 ms 内就回来。 */
    const val PING_PERIOD_SECONDS = 0.25

    /** 发出的 chirp 峰值（相对满幅）。 */
    const val CHIRP_AMPLITUDE = 0.5

    /** 找回波的距离范围。太近的回波和直达声的尾巴叠在一起分不开。 */
    const val MIN_RANGE_M = 0.25
    const val MAX_RANGE_M = 6.0

    const val MIN_TEMP_C = -10
    const val MAX_TEMP_C = 40
    const val DEFAULT_TEMP_C = 20

    /**
     * 回波至少比回波窗口里的中位数高这么多才算。纯噪声的包络（瑞利分布）在一个窗口里的最大值
     * 大约比中位数高 9–11 dB，门槛定在它上面，免得把噪声当成回波。
     */
    const val ECHO_MIN_SNR_DB = 12.0

    /** 直达声至少比这一段的中位数高这么多（倍数），才算听到了自己发出的声音。 */
    const val DIRECT_MIN_RATIO = 10.0

    /** 回波峰要比它和直达声之间的最低点高这么多倍，才算单独的一个峰（不是直达声尾巴上的起伏）。 */
    const val ECHO_PROMINENCE = 2.0

    /** 页面上的回波图：直达声起 30 ms（约 5 m 来回），120 个点，纵轴按相对直达声的 dB，显示 60 dB。 */
    const val TRACE_SECONDS = 0.03
    const val TRACE_POINTS = 120
    const val TRACE_RANGE_DB = 60.0

    /** 「最近 5 次」。 */
    const val RECENT = 5

    /** 「发一次」连发几声，取中位数。 */
    const val SINGLE_PINGS = 3

    /** 声速（m/s），干燥空气的线性近似：c = 331.3 + 0.606·T（T 为摄氏度）。湿度的影响不到 0.5%，不计。 */
    fun speedOfSound(tempC: Double): Double = 331.3 + 0.606 * tempC

    /** 回波延迟 [delaySeconds] 对应的距离：声音走了一个来回。 */
    fun distance(delaySeconds: Double, speed: Double): Double = speed * delaySeconds / 2

    /** 距离 [meters] 对应的回波延迟。 */
    fun delayFor(meters: Double, speed: Double): Double = 2 * meters / speed

    /** 找回波用的延迟范围按 40 °C 的最快声速和 −10 °C 的最慢声速放宽，温度怎么调都覆盖得到。 */
    fun minLagSamples(sampleRate: Int): Int =
        (delayFor(MIN_RANGE_M, speedOfSound(MAX_TEMP_C.toDouble())) * sampleRate).toInt()

    fun maxLagSamples(sampleRate: Int): Int =
        (delayFor(MAX_RANGE_M, speedOfSound(MIN_TEMP_C.toDouble())) * sampleRate).toInt() + 1

    fun periodSamples(sampleRate: Int): Int = (PING_PERIOD_SECONDS * sampleRate).roundToInt()

    /**
     * 加 Hann 窗的线性 chirp：瞬时频率从 [lowHz] 线性升到 [highHz]，峰值 [amplitude]。
     * 加窗让匹配滤波后的旁瓣低很多，近处的弱回波不会被直达声的旁瓣盖住。
     */
    fun chirp(
        sampleRate: Int,
        amplitude: Double = 1.0,
        lowHz: Double = CHIRP_LOW_HZ,
        highHz: Double = CHIRP_HIGH_HZ,
        seconds: Double = CHIRP_SECONDS,
    ): FloatArray {
        val n = (seconds * sampleRate).roundToInt()
        val rate = (highHz - lowHz) / seconds
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val window = 0.5 - 0.5 * cos(2 * PI * i / (n - 1))
            (amplitude * window * sin(2 * PI * (lowHz * t + rate * t * t / 2))).toFloat()
        }
    }

    fun nextPowerOfTwo(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /** 三点抛物线插值：峰在中间那一点左右的偏移，−0.5..0.5。 */
    fun parabolicOffset(left: Double, center: Double, right: Double): Double {
        val d = left - 2 * center + right
        if (d >= 0.0) return 0.0
        return (0.5 * (left - right) / d).coerceIn(-0.5, 0.5)
    }

    /** [values] 下标 [from] 到 [to]（不含）的中位数。 */
    fun median(values: DoubleArray, from: Int, to: Int): Double {
        val part = values.copyOfRange(from, to)
        part.sort()
        val mid = part.size / 2
        return if (part.size % 2 == 1) part[mid] else (part[mid - 1] + part[mid]) / 2
    }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        return median(values.toDoubleArray(), 0, values.size)
    }

    fun ratioDb(value: Double, reference: Double): Double = 20 * log10(value / reference)

    /** 距离：「2.37」（单位在旁边另写）；null 为没有读数。 */
    fun formatDistance(meters: Double?): String? = meters?.let { String.format(Locale.ROOT, "%.2f", it) }

    /** 「2.37 m」。 */
    fun formatDistanceWithUnit(meters: Double?): String? = formatDistance(meters)?.let { "$it m" }

    /** 回波延迟：「13.8」毫秒。 */
    fun formatDelayMillis(seconds: Double?): String? = seconds?.let { String.format(Locale.ROOT, "%.1f", it * 1e3) }

    fun formatSpeed(speed: Double): String = "${speed.roundToInt()} m/s"

    fun formatSnr(db: Double?): String? = db?.let { "${it.roundToInt()} dB" }

    fun formatTemp(tempC: Int): String = if (tempC < 0) "−${-tempC} °C" else "$tempC °C"
}

/**
 * 匹配滤波器：输入和模板做互相关，输出解析信号的幅度（包络）。
 *
 * 用 [size] 点 FFT 一次算完一整段：`out[k]` 是「模板从第 k 个采样开始对齐时」的相关包络，
 * k 在 0..size − 模板长度 之间有效（再往后是循环相关绕回来的部分）。
 * 负频率置零、正频率乘二再反变换，得到的就是解析信号，取模即包络，峰的位置不受载波相位影响。
 * 不是线程安全的；同一个对象反复用不再分配。
 */
class MatchedFilter(template: FloatArray, val size: Int) {
    val templateLength: Int = template.size

    init {
        require(template.size < size) { "模板比 FFT 还长" }
    }

    private val fft = Fft(size)
    private val templateRe = DoubleArray(size)
    private val templateIm = DoubleArray(size)
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)

    init {
        for (i in template.indices) templateRe[i] = template[i].toDouble()
        fft.transform(templateRe, templateIm)
    }

    /** [samples] 从 [offset] 起 [size] 个采样的相关包络写进 [out]（长度至少 [size]）。 */
    fun envelope(samples: FloatArray, offset: Int, out: DoubleArray) {
        for (i in 0 until size) {
            re[i] = samples[offset + i].toDouble()
            im[i] = 0.0
        }
        fft.transform(re, im)
        val half = size / 2
        for (f in 0 until size) {
            // X · conj(T)
            val xr = re[f]
            val xi = im[f]
            val tr = templateRe[f]
            val ti = templateIm[f]
            var yr = xr * tr + xi * ti
            var yi = xi * tr - xr * ti
            // 解析信号：直流、奈奎斯特不变，正频率乘二，负频率置零
            when {
                f == 0 || f == half -> Unit
                f < half -> { yr *= 2; yi *= 2 }
                else -> { yr = 0.0; yi = 0.0 }
            }
            // 反变换 = 共轭 → 正变换 → 共轭；只要模，最后一次共轭省掉
            re[f] = yr
            im[f] = -yi
        }
        fft.transform(re, im)
        val scale = 1.0 / size
        for (i in 0 until size) out[i] = sqrt(re[i] * re[i] + im[i] * im[i]) * scale
    }
}

/**
 * 页面上的回波图：直达声起 [SonarMath.TRACE_SECONDS] 内的相关包络（按相对直达声的 dB 映射到 0..1）。
 *
 * @property echoAt 认定的回波在图上的位置（0..1）；没找到或在图外为 null。
 */
data class EchoTrace(val points: List<Float>, val echoAt: Float?)

/**
 * 一声的分析结果。
 *
 * @property heard 是否在录音里找到了自己发出的这一声（直达声）。没找到时其余都为 null。
 * @property delaySeconds 回波比直达声晚多少秒；没找到可信的回波为 null。
 * @property snrDb 回波峰相对回波窗口中位数（噪声和杂乱回响）的 dB。
 */
data class PingResult(
    val heard: Boolean,
    val delaySeconds: Double? = null,
    val snrDb: Double? = null,
    val trace: EchoTrace? = null,
)

/**
 * 连续录音里逐声找直达声和回波（纯计算，不碰 Android，单元测试覆盖）。
 *
 * 录音按发声周期 P 切成一个个窗口，每个窗口里恰好有一声的直达声：
 * 在窗口 [s, s + P) 里找相关包络最强的峰当直达声，再在它之后
 * [最近距离, 最远距离] 对应的延迟里找回波。找到直达声后，下一个窗口以「这一声 + P」为中心，
 * 跟住发声的节奏；没找到就顺延 P，所以不需要知道录音和放音之间差多少延迟。
 *
 * @param sampleRate 录音的采样率（chirp 模板按它生成）。
 */
class EchoDetector(private val sampleRate: Int) {
    private val period = SonarMath.periodSamples(sampleRate)
    private val minLag = SonarMath.minLagSamples(sampleRate)
    private val maxLag = SonarMath.maxLagSamples(sampleRate)
    private val traceSamples = (SonarMath.TRACE_SECONDS * sampleRate).roundToInt()
    private val template = SonarMath.chirp(sampleRate)
    private val templateEnergy = template.sumOf { it.toDouble() * it }
    private val filter = MatchedFilter(template, SonarMath.nextPowerOfTwo(period + maxLag + 2 * template.size))
    private val size = filter.size
    private val envelope = DoubleArray(size)

    /** 录音缓冲：`buffer[0]` 是第 [bufferStart] 个采样（从开始录起算）。 */
    private var buffer = FloatArray(size * 2)
    private var count = 0
    private var bufferStart = 0L

    /** 下一个窗口的起点（绝对采样号）。 */
    private var windowStart = 0L

    /** 收进一段录音，返回这段录音让哪些窗口凑齐了、各自的结果。 */
    fun push(samples: FloatArray): List<PingResult> {
        append(samples)
        val results = mutableListOf<PingResult>()
        while (bufferStart + count >= windowStart + size) {
            results += analyze()
        }
        return results
    }

    /** 录音断了（丢了数据）：从头再来。 */
    fun reset() {
        count = 0
        bufferStart = 0L
        windowStart = 0L
    }

    private fun append(samples: FloatArray) {
        if (count + samples.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, count + samples.size))
        samples.copyInto(buffer, count)
        count += samples.size
    }

    private fun analyze(): PingResult {
        val offset = (windowStart - bufferStart).toInt()
        filter.envelope(buffer, offset, envelope)
        val (result, direct) = detect()
        // 跟住节奏：下一个窗口以「这一声 + P」为中心；没听到就顺延一个周期
        windowStart = if (direct != null) direct + period - period / 2 else windowStart + period
        discardBefore(windowStart)
        return result
    }

    /** 返回结果和直达声的绝对采样号（没听到为 null）。 */
    private fun detect(): Pair<PingResult, Long?> {
        var direct = 0
        for (k in 1 until period) if (envelope[k] > envelope[direct]) direct = k
        val peak = envelope[direct]
        val floor = SonarMath.median(envelope, 0, period)
        val heard = peak > templateEnergy * MIN_DIRECT_AMPLITUDE && peak >= floor * SonarMath.DIRECT_MIN_RATIO
        if (!heard) return PingResult(heard = false) to null

        val directPos = direct + refine(direct)
        val from = direct + minLag
        val to = minOf(direct + maxLag, size - filter.templateLength - 1)
        val echoFloor = SonarMath.median(envelope, from, to + 1)
        // 回波：窗口里最强的、单独成峰的局部极大
        var echo = -1
        var lowest = envelope[direct]
        for (k in direct + 1..to) {
            lowest = minOf(lowest, envelope[k])
            if (k < from) continue
            val v = envelope[k]
            val isPeak = v >= envelope[k - 1] && v > envelope[k + 1] && v >= lowest * SonarMath.ECHO_PROMINENCE
            if (isPeak && (echo < 0 || v > envelope[echo])) echo = k
        }
        val snr = if (echo >= 0 && echoFloor > 0.0) SonarMath.ratioDb(envelope[echo], echoFloor) else null
        val valid = echo >= 0 && snr != null && snr >= SonarMath.ECHO_MIN_SNR_DB
        val delay = if (valid) (echo + refine(echo) - directPos) / sampleRate else null
        val trace = trace(direct, peak, if (valid) (echo - direct).toFloat() / traceSamples else null)
        return PingResult(heard = true, delaySeconds = delay, snrDb = if (valid) snr else null, trace = trace) to
            (windowStart + direct)
    }

    private fun refine(k: Int): Double =
        if (k <= 0 || k >= size - 1) 0.0 else SonarMath.parabolicOffset(envelope[k - 1], envelope[k], envelope[k + 1])

    private fun trace(direct: Int, peak: Double, echoAt: Float?): EchoTrace {
        val n = SonarMath.TRACE_POINTS
        val points = List(n) { i ->
            val a = direct + i * traceSamples / n
            val b = maxOf(a + 1, direct + (i + 1) * traceSamples / n)
            var v = 0.0
            for (k in a until minOf(b, size)) v = maxOf(v, envelope[k])
            val db = if (v > 0.0) SonarMath.ratioDb(v, peak) else -SonarMath.TRACE_RANGE_DB
            ((db + SonarMath.TRACE_RANGE_DB) / SonarMath.TRACE_RANGE_DB).coerceIn(0.0, 1.0).toFloat()
        }
        return EchoTrace(points, echoAt?.takeIf { it <= 1f })
    }

    private fun discardBefore(absolute: Long) {
        val drop = (absolute - bufferStart).coerceIn(0L, count.toLong()).toInt()
        if (drop == 0) return
        buffer.copyInto(buffer, 0, drop, count)
        count -= drop
        bufferStart += drop
    }

    private companion object {
        /** 直达声相关峰的绝对下限：相当于录到的 chirp 不到满幅的万分之一（−80 dBFS），算没听到。 */
        const val MIN_DIRECT_AMPLITUDE = 1e-4
    }
}

/**
 * 录音有没有断档：麦克风每帧的时间戳是读出来的时刻，会有抖动，但不会比「第一帧 + 已收到的采样数」早。
 * 取这个差的最小值当基准，某一帧比基准晚了超过 [toleranceNanos]，就是中间丢了数据（例如这边处理太慢、被系统挤掉）。
 */
class StreamGapDetector(private val toleranceNanos: Long = 60_000_000L) {
    private var base: Long? = null
    private var received = 0L

    /** 收到一帧。返回 false 表示这一帧之前丢了数据（调用方应从头再来）；之后从这一帧重新计。 */
    fun accept(timestampNanos: Long, samples: Int, sampleRate: Int): Boolean {
        val expectedOffset = received * 1_000_000_000L / sampleRate
        val skew = timestampNanos - expectedOffset
        val b = base
        received += samples
        if (b == null || skew < b) {
            base = skew
            return true
        }
        if (skew - b > toleranceNanos) {
            base = timestampNanos
            received = samples.toLong()
            return false
        }
        return true
    }

    fun reset() {
        base = null
        received = 0L
    }
}
