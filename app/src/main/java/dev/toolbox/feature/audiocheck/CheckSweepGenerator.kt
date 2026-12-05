package dev.toolbox.feature.audiocheck

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.feature.noisegen.SweepMode
import dev.toolbox.feature.noisegen.SweepPlan
import kotlin.math.PI
import kotlin.math.min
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
    private var phase = 0.0

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        for (i in 0 until frames) {
            val frame = startFrame + i
            val n = frame - leadFrames
            if (n < 0 || n >= sweepFrames) {
                out[i] = 0f
                continue
            }
            val edge = min(n, sweepFrames - 1 - n)
            val taper = if (edge < taperFrames) AudioLevel.raisedCosine(edge.toDouble() / taperFrames).toDouble() else 1.0
            out[i] = (sin(2 * PI * phase) * taper * PEAK).toFloat()
            phase += plan.frequencyAt(frame) / sampleRate
            if (phase >= 1.0) phase -= 1.0
        }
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
