package dev.toolbox.feature.tonegen

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.sin

/**
 * 音调生成器（单声道，峰值 ±1，总音量由 [dev.toolbox.core.audio.AudioOutput.gain] 乘上去）。
 *
 * - **相位连续**：频率变化只改每个采样的相位增量，相位本身不重置，所以拖步进器、键入新频率时波形是连着的，不会「啪」。
 * - **换波形**：新旧两种波形按同一个相位算，用 [CROSSFADE_SECONDS] 交叉淡变过去。
 * - 方波和锯齿用 PolyBLEP 压混叠（[ToneMath.polyBlep]），三角波的谐波按 1/n² 衰减，直接算。
 *
 * [frequency] 和 [waveform] 可以从任何线程改，下一个缓冲生效。
 */
class ToneGenerator(private val sampleRate: Int) : AudioGenerator {

    @Volatile
    var frequency: Double = ToneMath.DEFAULT_HZ

    @Volatile
    var waveform: Waveform = Waveform.SINE

    /** 0..1 的周期位置。 */
    private var phase = 0.0
    private var current = waveform
    private var previous = waveform
    private val crossfadeFrames = (sampleRate * CROSSFADE_SECONDS).toInt().coerceAtLeast(1)
    private var crossfadeLeft = 0

    /** 下一个采样的相位（测试用：检查相位连续）。 */
    val nextPhase: Double get() = phase

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        val dt = ToneMath.clamp(frequency) / sampleRate
        val wanted = waveform
        if (wanted != current) {
            previous = current
            current = wanted
            // 一次播放的开头（第 0 帧）直接用选好的波形，不从上次的波形淡过来
            crossfadeLeft = if (startFrame == 0L) 0 else crossfadeFrames
        }
        for (i in 0 until frames) {
            var v = sample(current, phase, dt)
            if (crossfadeLeft > 0) {
                val w = crossfadeLeft.toDouble() / crossfadeFrames
                v = v * (1 - w) + sample(previous, phase, dt) * w
                crossfadeLeft--
            }
            out[i] = v.toFloat()
            phase += dt
            if (phase >= 1.0) phase -= 1.0
        }
    }

    private fun sample(shape: Waveform, p: Double, dt: Double): Double = when (shape) {
        Waveform.SINE -> sin(2 * PI * p)
        Waveform.TRIANGLE -> ToneMath.shape(Waveform.TRIANGLE, p)
        Waveform.SQUARE -> {
            val naive = if (p < 0.5) 1.0 else -1.0
            val half = p + 0.5
            naive + ToneMath.polyBlep(p, dt) - ToneMath.polyBlep(if (half >= 1.0) half - 1.0 else half, dt)
        }
        Waveform.SAWTOOTH -> {
            // 跳变在 p = 0.5 处（和正弦同相：p = 0 时从 0 往上走）
            val q = if (p + 0.5 >= 1.0) p - 0.5 else p + 0.5
            2 * q - 1 - ToneMath.polyBlep(q, dt)
        }
    }

    companion object {
        const val CROSSFADE_SECONDS = 0.01
    }
}
