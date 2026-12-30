package dev.toolbox.feature.hearing

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** 声音进哪只耳朵。 */
enum class Ear { LEFT, RIGHT, BOTH }

/**
 * 开关声音的包络。内部是一个 0..[rampFrames] 的整数格（线性量），每帧朝目标走一格，[RAMP_SECONDS] 走完全程；
 * 输出时过一遍升余弦 `sin²(π/2 · e)`，两端斜率为 0。高频音突然开关会带出「咔」的宽带声，那一下谁都听得见，
 * 二选一就白做了，所以斜坡要慢。用整数格而不是浮点累加，到顶、到底都正好落在 1 和 0 上。
 *
 * 只在音频线程上用，不是线程安全的；构造之后不再分配内存。
 */
class ToneEnvelope(sampleRate: Int) {

    private val rampFrames = (sampleRate * RAMP_SECONDS).roundToInt().coerceAtLeast(1)

    /** 每一格对应的输出值，构造时算好。 */
    private val curve = FloatArray(rampFrames + 1) { i ->
        val s = sin(PI / 2 * i / rampFrames)
        (s * s).toFloat()
    }

    private var level = 0

    /** 已经回到 0：这时换频率不会有任何突变。 */
    val silent: Boolean get() = level == 0

    /** 朝「响」（[on]）或「不响」推进一帧，返回这一帧的包络值（0..1）。 */
    fun next(on: Boolean): Float {
        level = if (on) minOf(level + 1, rampFrames) else maxOf(level - 1, 0)
        return curve[level]
    }

    companion object {
        const val RAMP_SECONDS = 0.05
    }
}

/**
 * 要放的一样东西。
 *
 * @property toneSegment 一题里声音在第几段（0 或 1）；为 null 是试听：断续地一直放。
 * @property leadSeconds 开始之前静多久。
 */
class HearingCue(val hz: Double, val ear: Ear, val toneSegment: Int?, val leadSeconds: Double = LEAD_SECONDS) {

    /** 第 [segment] 段从开始算起第几秒起。两段一样长，声音在哪一段都不影响时间。 */
    fun segmentStart(segment: Int): Double = leadSeconds + segment * (SEGMENT_SECONDS + GAP_SECONDS)

    fun segmentEnd(segment: Int): Double = segmentStart(segment) + SEGMENT_SECONDS

    companion object {
        /** 一段多长、两段之间静多久。 */
        const val SEGMENT_SECONDS = 0.5
        const val GAP_SECONDS = 0.35

        /** 答完上一题到下一题的第一段。 */
        const val LEAD_SECONDS = 0.35

        /** 换了一只耳朵：多留一会儿，看清楚换到哪边了。 */
        const val EAR_LEAD_SECONDS = 1.2

        /** 试听：每 [PREVIEW_PERIOD_SECONDS] 响 [PREVIEW_ON_SECONDS]。 */
        const val PREVIEW_HZ = 1_000.0
        const val PREVIEW_PERIOD_SECONDS = 1.0
        const val PREVIEW_ON_SECONDS = 0.6

        fun preview() = HearingCue(PREVIEW_HZ, Ear.BOTH, toneSegment = null, leadSeconds = 0.0)
    }
}

/**
 * 听力测试的声音（立体声交错：`out[2i]` 左、`out[2i + 1]` 右；正弦峰值 1，音量走 `AudioOutput.gain`）。
 *
 * [cue] 可以从任何线程换。[render] 开头看一次，换了就先把包络压到 0，等真的回到 0 那一刻再取一次、从头放新的，
 * 换的时候声音已经是 0，不会「咔」一下。相位一直累加，不清零。一题放完后一直静着，等下一个。
 *
 * 一次播放用一个新的生成器，不跨播放复用。
 */
class HearingToneGenerator(private val sampleRate: Int, cue: HearingCue) : AudioGenerator {

    @Volatile
    var cue: HearingCue = cue

    /** 已经开始放的那一个；还没轮到第一个时为 null。先写 [startedFrame] 再写它，读的时候先读它。 */
    @Volatile
    var startedCue: HearingCue? = null
        private set

    /** [startedCue] 从第几帧开始放。 */
    @Volatile
    var startedFrame: Long = 0L
        private set

    private val envelope = ToneEnvelope(sampleRate)
    private var playing = cue
    private var switching = true
    private var phase = 0.0

    /** 从 [playing] 开始放到现在的帧数，和它响的范围；[repeatFrames] 大于 0 时到那里回到 0。 */
    private var position = 0L
    private var onFrom = 0L
    private var onUntil = 0L
    private var repeatFrames = 0L

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        if (cue !== playing) switching = true
        var step = playing.hz / sampleRate
        var k = 0
        for (i in 0 until frames) {
            if (switching && envelope.silent) {
                begin(startFrame + i)
                step = playing.hz / sampleRate
            }
            val on = !switching && position >= onFrom && position < onUntil
            val gain = envelope.next(on)
            // 等答题时只推进相位，保留正弦在后半周乘出来的负零。非正常采样率仍走完整计算。
            val v = if (gain == 0f && phase >= 0.0 && phase <= 1.0) {
                if (phase > 0.5) -0f else 0f
            } else {
                (gain * sin(2 * PI * phase)).toFloat()
            }
            position++
            if (repeatFrames > 0 && position >= repeatFrames) position = 0
            phase += step
            if (phase >= 1.0) phase -= 1.0
            out[k] = if (playing.ear == Ear.RIGHT) 0f else v
            out[k + 1] = if (playing.ear == Ear.LEFT) 0f else v
            k += 2
        }
    }

    private fun begin(frame: Long) {
        val next = cue
        val segment = next.toneSegment
        playing = next
        switching = false
        position = 0
        if (segment == null) {
            onFrom = 0
            onUntil = framesOf(HearingCue.PREVIEW_ON_SECONDS)
            repeatFrames = framesOf(HearingCue.PREVIEW_PERIOD_SECONDS)
        } else {
            onFrom = framesOf(next.segmentStart(segment))
            onUntil = framesOf(next.segmentEnd(segment))
            repeatFrames = 0
        }
        startedFrame = frame
        startedCue = next
    }

    private fun framesOf(seconds: Double): Long = (seconds * sampleRate).roundToLong()
}
