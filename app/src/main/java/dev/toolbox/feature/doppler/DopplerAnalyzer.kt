package dev.toolbox.feature.doppler

import dev.toolbox.feature.sound.Fft
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.hypot

/**
 * 一帧基带谱。
 *
 * @property power 每格的功率，满幅正弦正好落在格上时是 A²（`10·log10` 就是 dBFS）。下标按 FFT 的顺序：带符号的格 b
 *   在 `(b + size) % size`，见 [at]。正的 b 表示听到的频率比载波高。
 * @property binHz 一格多少赫兹。
 * @property carrierAmplitude 窗内基带采样的加权平均（直流分量）对应的正弦幅度：载波本身有多强。
 * @property timeSeconds 这一帧结束在分析器收到的第几秒（按采样数算）。
 */
class BasebandFrame(
    val power: DoubleArray,
    val binHz: Double,
    val carrierAmplitude: Double,
    val timeSeconds: Double,
) {
    val size: Int get() = power.size

    /** 带符号的第 [bin] 格。 */
    fun at(bin: Int): Double = power[Math.floorMod(bin, power.size)]
}

/**
 * 基带谱：[CarrierBaseband] 的输出留最近 [DopplerMath.SPECTRUM_SIZE] 个，每新来 [DopplerMath.HOP] 个出一帧。
 * 每帧：Hann 窗加权，先算加权平均 μ（[BasebandFrame.carrierAmplitude] = 2|μ|）；[removeCarrier] 为真时减掉 μ
 * （本机放、本机录时直达声和静止的反射都在直流，减掉就只剩动的东西）；再做复数 FFT，归一化成 A²。
 *
 * 采样率按构造时给的算，换了采样率要新建一个。不是线程安全的（[Fft] 也不是）。
 */
class DopplerAnalyzer(sampleRate: Int, carrierHz: Double, private val removeCarrier: Boolean) {

    private val rate = sampleRate.toDouble()
    private val baseband = CarrierBaseband(sampleRate, carrierHz)
    private val size = DopplerMath.SPECTRUM_SIZE
    private val binHz = DopplerMath.binHz(sampleRate)

    private val window: DoubleArray = SoundMath.hannWindow(size).let { w -> DoubleArray(size) { w[it].toDouble() } }
    private val windowSum = window.sum()
    private val fft = Fft(size)

    private val ringRe = DoubleArray(size)
    private val ringIm = DoubleArray(size)
    private var head = 0
    private var filled = 0
    private var sinceFrame = 0

    private var outRe = DoubleArray(0)
    private var outIm = DoubleArray(0)
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)

    private var received = 0L

    /** 推入一段采样，返回这期间出的谱帧（一般 0 或 1 个）。 */
    fun push(samples: FloatArray): List<BasebandFrame> {
        val capacity = CarrierBaseband.maxOutputs(samples.size)
        if (outRe.size < capacity) {
            outRe = DoubleArray(capacity)
            outIm = DoubleArray(capacity)
        }
        val n = baseband.push(samples, outRe, outIm)
        val start = received
        received += samples.size
        if (n == 0) return emptyList()
        // 第 j 个基带采样在收到第 first + j·DECIMATION 个输入时产生（窗填满以前不出，所以至少是 BASEBAND_TAPS）
        val decimation = DopplerMath.DECIMATION.toLong()
        val first = maxOf((start / decimation + 1) * decimation, DopplerMath.BASEBAND_TAPS.toLong())
        var frames: MutableList<BasebandFrame>? = null
        for (j in 0 until n) {
            ringRe[head] = outRe[j]
            ringIm[head] = outIm[j]
            head = if (head + 1 == size) 0 else head + 1
            if (filled < size) filled++
            sinceFrame++
            if (filled == size && sinceFrame >= DopplerMath.HOP) {
                sinceFrame = 0
                val frame = frame((first + j * decimation) / rate)
                (frames ?: mutableListOf<BasebandFrame>().also { frames = it }).add(frame)
            }
        }
        return frames ?: emptyList()
    }

    private fun frame(timeSeconds: Double): BasebandFrame {
        var muRe = 0.0
        var muIm = 0.0
        var k = head
        for (n in 0 until size) {
            re[n] = ringRe[k]
            im[n] = ringIm[k]
            muRe += window[n] * re[n]
            muIm += window[n] * im[n]
            k = if (k + 1 == size) 0 else k + 1
        }
        muRe /= windowSum
        muIm /= windowSum
        for (n in 0 until size) {
            var r = re[n]
            var i = im[n]
            if (removeCarrier) {
                r -= muRe
                i -= muIm
            }
            re[n] = window[n] * r
            im[n] = window[n] * i
        }
        fft.transform(re, im)
        val scale = 4.0 / (windowSum * windowSum)
        val power = DoubleArray(size) { (re[it] * re[it] + im[it] * im[it]) * scale }
        return BasebandFrame(power, binHz, 2 * hypot(muRe, muIm), timeSeconds)
    }
}
