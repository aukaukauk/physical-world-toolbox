package dev.toolbox.feature.dtmf

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.sin

/**
 * 要按顺序播放的一串键。[position]、[sounding]、[finished] 由音频线程写，页面隔一会儿读一次，用来标出放到第几个。
 */
class DtmfSequence(val keys: IntArray) {
    /** 正在放（或者刚放完）第几个。 */
    @Volatile
    var position: Int = 0

    /** 这一刻有音在响（音和音之间的停顿里是 false）。 */
    @Volatile
    var sounding: Boolean = false

    /** 整串放完了（被打断的不算）。 */
    @Volatile
    var finished: Boolean = false
}

/**
 * 按键音生成器（单声道）：一个键是一低一高两个正弦叠在一起，各 [TONE_AMPLITUDE]。
 *
 * 两种用法，都可以从任何线程调：
 * - **按住发声**：[press] 开始，[release] 结束；点一下也至少响 [DtmfMath.MIN_TONE_SECONDS]。
 *   音频还没打开时就松手了，打开以后照样把这一下补上。
 * - **按顺序播放**：[play] 一串键，每个 [DtmfMath.SEQUENCE_TONE_SECONDS]，中间停 [DtmfMath.SEQUENCE_GAP_SECONDS]；
 *   时间按采样位置数。[cancel] 或再按键时打断。
 *
 * 每个音的开头和结尾各有 [RAMP_SECONDS] 的斜坡，不会「啪」；还在响的时候换键，先落到零再起下一个。
 * [render] 里不分配、不加锁：页面线程只写几个 `@Volatile` 字段，音频线程每段开头读一次。
 */
class DtmfGenerator(private val sampleRate: Int) : AudioGenerator {

    /** 页面线程写：高位是第几次按，低 8 位是键的序号。每按一次都变，音频线程据此知道「又按了一下」。 */
    @Volatile
    private var pressCommand = 0L
    private var pressCount = 0L

    @Volatile
    private var held = false

    @Volatile
    private var sequence: DtmfSequence? = null

    // 以下只在音频线程上用
    private var seenCommand = 0L
    private var activeSequence: DtmfSequence? = null
    private var sequenceIndex = 0
    private var slotFrame = 0

    /** 等上一个音落到零以后要起的键；没有为 −1。 */
    private var pending = -1
    private var gate = false
    private var envelope = 0f
    private var sounded = 0
    private var lowPhase = 0.0
    private var highPhase = 0.0
    private var lowStep = 0.0
    private var highStep = 0.0

    private val rampStep = 1f / (sampleRate * RAMP_SECONDS).toInt().coerceAtLeast(1)
    private val minFrames = (sampleRate * DtmfMath.MIN_TONE_SECONDS).toInt()
    private val toneFrames = (sampleRate * DtmfMath.SEQUENCE_TONE_SECONDS).toInt()
    private val slotFrames = toneFrames + (sampleRate * DtmfMath.SEQUENCE_GAP_SECONDS).toInt()

    /** 按下 [key]：打断正在按顺序放的那一串，开始响这个键。 */
    fun press(key: DtmfKey) {
        sequence = null
        held = true
        pressCount++
        pressCommand = (pressCount shl 8) or key.ordinal.toLong()
    }

    /** 松手：响够最短时长以后落下去。 */
    fun release() {
        held = false
    }

    /** 按顺序播放 [keys]。返回的对象上能读到放到第几个、放完没有。 */
    fun play(keys: List<DtmfKey>): DtmfSequence {
        val job = DtmfSequence(IntArray(keys.size) { keys[it].ordinal })
        held = false
        sequence = job
        return job
    }

    /** 打断按顺序的播放；正在响的那个音落下去。 */
    fun cancel() {
        sequence = null
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        if (startFrame == 0L) {
            // 新的一次播放：上一次停下时留着的音不接着放
            pending = -1
            gate = false
            envelope = 0f
        }
        // 先读按键、再读那一串：press() 是先清掉那一串、再写按键，这样读不会把刚按的一下当成被打断的丢掉
        val command = pressCommand
        val wanted = sequence
        if (wanted !== activeSequence) {
            activeSequence = wanted
            sequenceIndex = 0
            slotFrame = 0
            pending = -1
            gate = false
        }
        if (command != seenCommand) {
            seenCommand = command
            if (wanted == null) {
                pending = (command and 0xFF).toInt()
                gate = false
            }
        }
        val holding = held
        val job = activeSequence?.takeIf { it.keys.isNotEmpty() && !it.finished }
        for (i in 0 until frames) {
            if (job != null && sequenceIndex < job.keys.size) {
                // 按顺序：每一格开头起音（先等上一个音落到零），响够时长落下去，格子走完换下一个
                if (slotFrame == 0) {
                    if (envelope == 0f) {
                        job.position = sequenceIndex
                        job.sounding = true
                        begin(job.keys[sequenceIndex])
                        slotFrame = 1
                    }
                } else {
                    if (slotFrame == toneFrames) {
                        gate = false
                        job.sounding = false
                    }
                    if (++slotFrame == slotFrames) {
                        slotFrame = 0
                        if (++sequenceIndex == job.keys.size) job.finished = true
                    }
                }
            } else {
                if (pending >= 0 && envelope == 0f) {
                    begin(pending)
                    pending = -1
                }
                if (gate && !holding && sounded >= minFrames) gate = false
            }
            if (gate) {
                if (envelope < 1f) envelope = (envelope + rampStep).coerceAtMost(1f)
                sounded++
            } else if (envelope > 0f) {
                envelope = (envelope - rampStep).coerceAtLeast(0f)
            }
            if (envelope > 0f) {
                out[i] = (envelope * TONE_AMPLITUDE * (sin(2 * PI * lowPhase) + sin(2 * PI * highPhase))).toFloat()
                lowPhase += lowStep
                if (lowPhase >= 1.0) lowPhase -= 1.0
                highPhase += highStep
                if (highPhase >= 1.0) highPhase -= 1.0
            } else {
                out[i] = 0f
            }
        }
    }

    /** 起一个新的音：两个相位都从零开始（这时包络是零，不会跳）。 */
    private fun begin(ordinal: Int) {
        lowStep = DtmfMath.LOW_HZ[ordinal / DtmfMath.COLUMNS].toDouble() / sampleRate
        highStep = DtmfMath.HIGH_HZ[ordinal % DtmfMath.COLUMNS].toDouble() / sampleRate
        lowPhase = 0.0
        highPhase = 0.0
        sounded = 0
        gate = true
    }

    companion object {
        /** 每个音的幅度；两个叠起来峰值 0.7，留一点余量。 */
        const val TONE_AMPLITUDE = 0.35

        /** 起音、收音的斜坡。 */
        const val RAMP_SECONDS = 0.005
    }
}
