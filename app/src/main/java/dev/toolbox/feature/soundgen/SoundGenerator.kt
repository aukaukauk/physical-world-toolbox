package dev.toolbox.feature.soundgen

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.core.audio.AudioLevel

/** 发哪一类声音。顺序即页面上分段的顺序。 */
enum class SoundMode { TONE, SWEEP, NOISE }

/** 页面上设定的全部参数；三档各记各的，换回来还是原来的样子，音量共用。 */
data class SoundSettings(
    val mode: SoundMode = SoundMode.TONE,
    val hz: Double = ToneMath.DEFAULT_HZ,
    val waveform: Waveform = Waveform.SINE,
    val sweep: SweepSettings = SweepSettings(),
    val noise: NoiseKind = NoiseKind.WHITE,
    val levelDb: Int = AudioLevel.DEFAULT_DB,
)

/**
 * 声音发生器的总生成器：单音、扫频、噪声三个生成器选一个放，正在放时换档用 [CROSSFADE_SECONDS] 交叉淡变。
 * 没选上的不跑；换到扫频总是从 20 Hz 扫起。
 *
 * [apply] 可以从任何线程调，下一个缓冲生效。[render] 在音频线程上，两块中转缓冲事先分好，不再分配。
 */
class SoundGenerator(sampleRate: Int) : AudioGenerator {
    private val tone = ToneGenerator(sampleRate)
    private val sweep = SweepGenerator(sampleRate)
    private val noise = NoiseGenerator(sampleRate)

    @Volatile
    private var mode = SoundMode.TONE

    /** 当前这一轮扫频的安排；没在扫频时为 null。 */
    val sweepPlan: SweepPlan? get() = sweep.plan

    private var current = mode
    private var previous = mode
    private val crossfadeFrames = (sampleRate * CROSSFADE_SECONDS).toInt().coerceAtLeast(1)
    private var crossfadeLeft = 0
    private val now = FloatArray(CHUNK_FRAMES)
    private val before = FloatArray(CHUNK_FRAMES)

    fun apply(settings: SoundSettings) {
        tone.frequency = settings.hz
        tone.waveform = settings.waveform
        sweep.sweep = settings.sweep
        noise.kind = settings.noise
        mode = settings.mode
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        val wanted = mode
        if (startFrame == 0L) {
            // 一次播放的开头直接用选好的那一档，不从上次的淡过来
            current = wanted
            crossfadeLeft = 0
            sweep.restart()
        } else if (wanted != current) {
            previous = current
            current = wanted
            crossfadeLeft = crossfadeFrames
            if (wanted == SoundMode.SWEEP) sweep.restart()
        }
        // 稳定播放时，普通长度的单个缓冲直接写输出。长缓冲仍每 1,024 帧再读一次可变参数。
        if (crossfadeLeft == 0 && frames in 1..CHUNK_FRAMES) {
            source(current).render(out, frames, startFrame)
            if (current != SoundMode.SWEEP && sweep.active) sweep.restart()
            return
        }
        var done = 0
        while (done < frames) {
            val n = minOf(CHUNK_FRAMES, frames - done)
            source(current).render(now, n, startFrame + done)
            if (crossfadeLeft > 0) source(previous).render(before, n, startFrame + done)
            for (i in 0 until n) {
                var v = now[i]
                if (crossfadeLeft > 0) {
                    val k = crossfadeLeft.toFloat() / crossfadeFrames
                    v = v * (1 - k) + before[i] * k
                    crossfadeLeft--
                }
                out[done + i] = v
            }
            done += n
        }
        // 扫频已经淡出：安排作废，页面上不再有「扫到哪」
        if (current != SoundMode.SWEEP && crossfadeLeft == 0 && sweep.active) sweep.restart()
    }

    private fun source(mode: SoundMode): AudioGenerator = when (mode) {
        SoundMode.TONE -> tone
        SoundMode.SWEEP -> sweep
        SoundMode.NOISE -> noise
    }

    companion object {
        const val CROSSFADE_SECONDS = 0.02
        private const val CHUNK_FRAMES = 1_024
    }
}
