package dev.toolbox.feature.timegrapher

import dev.toolbox.feature.actimer.SampleClock
import dev.toolbox.feature.actimer.SilenceWatch

/**
 * 处理完一帧之后的样子。
 *
 * @property analysis 最近一次分析的结果；还没听够、或者听不出节拍时为 null。
 * @property beatsHeard 最近 [TimegrapherEngine.WINDOW_SECONDS] 里听到了几声。
 * @property listeningSeconds 这一次（上次断开之后）听了多久。
 * @property interrupted 这一帧麦克风断过（退到后台、丢了采样），之前听到的嘀嗒声都清掉了。
 */
data class TimegrapherSnapshot(
    val analysis: TickAnalysis?,
    val beatsHeard: Int,
    val listeningSeconds: Double,
    val noSignal: Boolean = false,
    val interrupted: Boolean = false,
)

/**
 * 校表仪：采样序号轴 + 嘀嗒检测（[TickDetector]）+ 每 [ANALYSIS_INTERVAL_SECONDS] 用最近 [WINDOW_SECONDS] 的嘀嗒分析一次
 * （[TimegrapherMath.analyze]）。每一声的时刻都是采样序号，不用帧的时间戳。纯 Kotlin，单元测试直接喂合成的帧。
 *
 * 麦克风断过（采样序号不连续）就从头听：之前的嘀嗒和之后的接不上。
 *
 * @param nominalBph 每次分析时读一次：手动选的摆频，null 是自动。
 * @param liftAngle 每次分析时读一次：提升角（度）。
 */
class TimegrapherEngine(
    private val nominalBph: () -> Int? = { null },
    private val liftAngle: () -> Double = { TimegrapherMath.DEFAULT_LIFT_ANGLE },
) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private var detector: TickDetector? = null
    private val beats = ArrayDeque<Beat>()
    private var listenStart = 0L
    private var nextAnalysis = 0L
    private var analysis: TickAnalysis? = null

    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): TimegrapherSnapshot? {
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        val restart = clock.restartReason
        var interrupted = false
        if (restart != null) {
            val d = detector
            if (d == null || d.sampleRateHz != sampleRateHz) detector = TickDetector(sampleRateHz) else d.reset()
            interrupted = beats.isNotEmpty() || analysis != null
            beats.clear()
            analysis = null
            silence.reset()
            listenStart = clock.frameStart
            nextAnalysis = clock.frameStart + (ANALYSIS_INTERVAL_SECONDS * sampleRateHz).toLong()
        }
        val d = detector ?: return null
        val noSignal = silence.add(samples, sampleRateHz)
        d.process(samples, clock.frameStart)
        beats.addAll(d.beats)
        val now = clock.position
        val windowStart = now - (WINDOW_SECONDS * sampleRateHz).toLong()
        while (beats.isNotEmpty() && beats.first().sample < windowStart) beats.removeFirst()

        if (now >= nextAnalysis) {
            nextAnalysis = now + (ANALYSIS_INTERVAL_SECONDS * sampleRateHz).toLong()
            analysis = TimegrapherMath.analyze(
                samples = DoubleArray(beats.size) { beats[it].sample },
                peaks = FloatArray(beats.size) { beats[it].peak },
                snippets = beats.map { it.snippet },
                sampleRate = sampleRateHz,
                envelopeRate = d.envelopeRate,
                nominalBph = nominalBph(),
                liftAngle = liftAngle().coerceIn(TimegrapherMath.MIN_LIFT_ANGLE, TimegrapherMath.MAX_LIFT_ANGLE),
            )
        }
        return TimegrapherSnapshot(
            analysis = analysis,
            beatsHeard = beats.size,
            listeningSeconds = (now - listenStart).toDouble() / sampleRateHz,
            noSignal = noSignal,
            interrupted = interrupted,
        )
    }

    companion object {
        const val WINDOW_SECONDS = 15.0
        const val ANALYSIS_INTERVAL_SECONDS = 0.5
    }
}
