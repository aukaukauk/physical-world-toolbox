package dev.toolbox.feature.doppler

import dev.toolbox.feature.sound.SoundMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 以载波 [carrierHz] 为中心下变频并抽取：每个输入采样乘上 e^(−jφ)（φ 每采样加 2π·f0/fs），最近
 * [DopplerMath.BASEBAND_TAPS] 个乘积用归一化的 Hann 窗加权求和，每 [DopplerMath.DECIMATION] 个输入出一个复数基带采样。
 *
 * 幅度 A、频率 f0 + Δ 的正弦在基带里是模 A/2、每秒转 Δ 圈的旋转向量。乘法同时产生的 −(2·f0) 镜像经这个窗衰减 60–90 dB，
 * 抽取后落在哪一格取决于采样率和载波（48 kHz、18 kHz 时正好在直流）。
 *
 * 相位用 double 累加，每采样减去 2π 的整数倍，所以不论输入怎么分块，结果逐点一样。不是线程安全的。
 */
class CarrierBaseband(sampleRate: Int, carrierHz: Double) {

    private val step = 2 * PI * carrierHz / sampleRate
    private var phase = 0.0

    private val taps = DopplerMath.BASEBAND_TAPS
    private val window: DoubleArray = SoundMath.hannWindow(taps).let { w ->
        val sum = w.sumOf { it.toDouble() }
        DoubleArray(taps) { w[it] / sum }
    }
    private val ringI = DoubleArray(taps)
    private val ringQ = DoubleArray(taps)

    /** 下一个写入位置，也就是最旧的那个。 */
    private var head = 0

    /** 已经收到的输入采样数。 */
    private var received = 0L

    /**
     * 推入一段采样，把这期间产生的基带采样写进 [outRe]、[outIm]（从下标 0 起），返回写了几个。
     * 两个数组至少要 [maxOutputs] 个。不分配内存。
     */
    fun push(samples: FloatArray, outRe: DoubleArray, outIm: DoubleArray): Int {
        var written = 0
        for (s in samples) {
            val x = s.toDouble()
            ringI[head] = x * cos(phase)
            ringQ[head] = -x * sin(phase)
            head = if (head + 1 == taps) 0 else head + 1
            phase += step
            if (phase >= 2 * PI) phase -= 2 * PI
            received++
            // 窗填满以后才出：开头半截的输出会是一段斜坡
            if (received >= taps && received % DopplerMath.DECIMATION == 0L) {
                var re = 0.0
                var im = 0.0
                var k = head
                for (n in 0 until taps) {
                    val w = window[n]
                    re += w * ringI[k]
                    im += w * ringQ[k]
                    k = if (k + 1 == taps) 0 else k + 1
                }
                outRe[written] = re
                outIm[written] = im
                written++
            }
        }
        return written
    }

    companion object {
        /** 推入 [inputs] 个采样最多产生几个基带采样。 */
        fun maxOutputs(inputs: Int): Int = inputs / DopplerMath.DECIMATION + 1
    }
}
