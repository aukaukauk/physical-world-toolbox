package dev.toolbox.feature.audiocheck

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.feature.soundgen.SweepMode
import dev.toolbox.feature.soundgen.SweepPlan
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * 测频响用的扫频（单声道）：先静 [LEAD_SECONDS]，再用 [SWEEP_SECONDS] 从 [LOW_HZ] 对数扫到 [HIGH_HZ]，只扫一遍，之后一直出 0。
 * 首尾各 [TAPER_SECONDS] 升余弦，免得开头结尾的突变带出宽带的「咔」声混进别的频段。峰值 [PEAK]，总音量由
 * [dev.toolbox.core.audio.AudioOutput.gain] 乘上去。
 *
 * 一次播放新建一个：帧号从 0 数起，相位一直累加，不跨播放复用。测频响时离线再渲染一遍同样的东西当参考
 * （[ResponseAnalyzer.finish]），所以输出只由帧号决定，和每次要多少帧无关。
 */
class CheckSweepGenerator(private val sampleRate: Int) : AudioGenerator {

    /** 前导静音的帧数。 */
    val leadFrames: Long = (LEAD_SECONDS * sampleRate).roundToLong()

    /** 扫频本身的帧数。 */
    val sweepFrames: Long = (SWEEP_SECONDS * sampleRate).roundToLong()

    // 起止频率是参数，扫完绕回的行为由下面自己判断结束来避开
    private val plan = SweepPlan(leadFrames, sweepFrames, SweepMode.LOG, LOW_HZ, HIGH_HZ)
    private val taperFrames: Long = (TAPER_SECONDS * sampleRate).roundToLong().coerceAtLeast(1)
    private val invRate = 1.0 / sampleRate
    private val invSweep = 1.0 / sweepFrames
    private var phase = 0.0
    private var lastN = -1L
    private var lastFreq = LOW_HZ

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        val twoPi = 2.0 * PI
        val step = plan.logStep
        val ratio = plan.ratio
        var ph = phase
        var freq = lastFreq
        var prevN = lastN
        for (i in 0 until frames) {
            val frame = startFrame + i
            val n = frame - leadFrames
            if (n < 0 || n >= sweepFrames) {
                out[i] = 0f
                continue
            }
            val edge = min(n, sweepFrames - 1 - n)
            val taper = if (edge < taperFrames) AudioLevel.raisedCosine(edge.toDouble() / taperFrames).toDouble() else 1.0
            out[i] = (sin(twoPi * ph) * taper * PEAK).toFloat()
            // 按绝对帧号 n 每 256 帧重锚一次：与块大小完全无关，结果逐位一致
            if (n == 0L) {
                freq = LOW_HZ
            } else if (n == prevN + 1L && (n and 255L) != 0L) {
                freq *= step
            } else {
                freq = LOW_HZ * ratio.pow(n * invSweep)
            }
            prevN = n
            ph += freq * invRate
            if (ph >= 1.0) ph -= 1.0
        }
        phase = ph
        lastFreq = freq
        lastN = prevN
    }

    companion object {
        const val LEAD_SECONDS = 0.75
        const val SWEEP_SECONDS = 4.0
        const val TAPER_SECONDS = 0.01
        const val LOW_HZ = 180.0
        const val HIGH_HZ = 22_000.0
        const val PEAK = 1.0

        /** 页面上放扫频时的总音量（dB）：太响会触发扬声器保护，响应被压扁。 */
        const val OUTPUT_DB = -12.0
    }
}
