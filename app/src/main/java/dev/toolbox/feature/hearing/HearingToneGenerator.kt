package dev.toolbox.feature.hearing

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** 声音进哪只耳朵。 */
enum class Ear { LEFT, RIGHT, BOTH }

/**
 * 断续音的包络：每 [PERIOD_SECONDS] 一个周期，前 [ON_SECONDS] 目标为 1、其余目标为 0。
 *
 * 内部是一个 0..[rampFrames] 的整数格（线性量），每帧朝目标走一格，[RAMP_SECONDS] 走完全程；输出时过一遍升余弦
 * `sin²(π/2 · e)`（等于 `0.5 − 0.5·cos(π·e)`），两端斜率为 0。高频音突然开关会带出「咔」的宽带声，那一下谁都听得见，
 * 所以斜坡要慢。用整数格而不是浮点累加，到顶、到底都正好落在 1 和 0 上。
 *
 * 一个周期里包络不为 0 的时间是 [ON_SECONDS] 加一段下降，到顶的时间是 [ON_SECONDS] 减一段上升。
 * 只在音频线程上用，不是线程安全的；构造之后不再分配内存。
 */
class PulseEnvelope(sampleRate: Int) {

    private val periodFrames = (sampleRate * PERIOD_SECONDS).roundToInt()
    private val onFrames = (sampleRate * ON_SECONDS).roundToInt()
    private val rampFrames = (sampleRate * RAMP_SECONDS).roundToInt().coerceAtLeast(1)

    /** 每一格对应的输出值，构造时算好。 */
    private val curve = FloatArray(rampFrames + 1) { i ->
        val s = sin(PI / 2 * i / rampFrames)
        (s * s).toFloat()
    }

    private var level = 0
    private var position = 0
    private var holdLeft = 0

    /** 为真时目标一直是 0：换频率、换耳朵之前先把声音收掉。[restart] 会清掉它。 */
    var muted: Boolean = false

    /** 线性量已经回到 0：这时换频率不会有任何突变。 */
    val silent: Boolean get() = level == 0

    /** 推进一帧，返回这一帧的包络值（0..1）。 */
    fun next(): Float {
        val on = !muted && holdLeft == 0 && position < onFrames
        level = if (on) minOf(level + 1, rampFrames) else maxOf(level - 1, 0)
        if (holdLeft > 0) {
            holdLeft--
        } else {
            position++
            if (position >= periodFrames) position = 0
        }
        return curve[level]
    }

    /** 先保持 0 共 [holdFrames] 帧，再从周期的开头起。应在 [silent] 时调用。 */
    fun restart(holdFrames: Int) {
        muted = false
        holdLeft = holdFrames.coerceAtLeast(0)
        position = 0
    }

    companion object {
        const val PERIOD_SECONDS = 1.0
        const val ON_SECONDS = 0.6
        const val RAMP_SECONDS = 0.05
    }
}

/**
 * 听力测试用的断续纯音（立体声交错：`out[2i]` 左、`out[2i + 1]` 右；正弦峰值 1，音量走 `AudioOutput.gain`）。
 *
 * [frequency] 和 [ear] 可以从任何线程改。[render] 开头读一次，和正在放的不一样时先把包络压到 0，
 * 等包络真的回到 0 那一刻**再读一次**两个字段、换成新值，静 [GAP_SECONDS] 后从新的一个周期开始。
 * 到换的那一刻才取值，页面先后写两个字段不会被拆开用；换的时候声音已经是 0，不会「咔」一下。
 * 相位一直累加，不清零。
 *
 * 一次播放用一个新的生成器（构造参数就是开头放的频率和耳朵），不跨播放复用。
 */
class HearingToneGenerator(
    private val sampleRate: Int,
    frequency: Double = PREVIEW_HZ,
    ear: Ear = Ear.BOTH,
) : AudioGenerator {

    @Volatile
    var frequency: Double = frequency

    @Volatile
    var ear: Ear = ear

    private val envelope = PulseEnvelope(sampleRate)
    private val gapFrames = (sampleRate * GAP_SECONDS).roundToInt()
    private var playingHz = frequency
    private var playingEar = ear
    private var switching = false
    private var phase = 0.0

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        if (!switching && (frequency != playingHz || ear != playingEar)) {
            switching = true
            envelope.muted = true
        }
        var step = playingHz / sampleRate
        var k = 0
        for (i in 0 until frames) {
            if (switching && envelope.silent) {
                playingHz = frequency
                playingEar = ear
                step = playingHz / sampleRate
                switching = false
                envelope.restart(gapFrames)
            }
            val v = (envelope.next() * sin(2 * PI * phase)).toFloat()
            phase += step
            if (phase >= 1.0) phase -= 1.0
            out[k] = if (playingEar == Ear.RIGHT) 0f else v
            out[k + 1] = if (playingEar == Ear.LEFT) 0f else v
            k += 2
        }
    }

    companion object {
        /** 试听用的频率。 */
        const val PREVIEW_HZ = 1_000.0

        /** 换频率、换耳朵时中间静多久。 */
        const val GAP_SECONDS = 0.15
    }
}
