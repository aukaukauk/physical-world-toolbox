package dev.toolbox.feature.doppler

import dev.toolbox.core.audio.StopReason
import dev.toolbox.feature.actimer.SilenceWatch
import dev.toolbox.feature.sonar.StreamGapDetector
import dev.toolbox.feature.sound.SoundMath

/**
 * 测速曲线的快照（不可变）：时间（毫秒，从这次开始算，按已处理的采样数推）和逐帧的速度；NaN 是曲线断开的地方。
 */
class DopplerTrend(val times: LongArray, val values: FloatArray) {
    val size: Int get() = times.size

    companion object {
        val EMPTY = DopplerTrend(LongArray(0), FloatArray(0))
    }
}

/**
 * 一次「听」的测量里，界面要的数（每收到一帧录音更新一次）。
 *
 * @property phase 找声源 / 校零 / 测速 / 声源丢了。
 * @property velocity 大读数（m/s），见 [DopplerReading.displayVelocity]。
 * @property shiftHz 最近一个有效帧的频移。
 * @property level 最强谱线的幅度（满幅为 1）。
 * @property maxApproach 这次测量里逐帧速度的最大正值（最快靠近）。
 * @property maxRecede 逐帧速度的最小负值（最快离开）。
 * @property zeroingSlow 校零等了 3 秒以上还没稳下来。
 * @property noSignal 麦克风送来的是数字静音。
 * @property clipping 最近一小段时间（双机 [DopplerSession.CLIP_HOLD_SECONDS]、单机 [DopplerSession.REFLECT_CLIP_HOLD_SECONDS]）
 *   内有采样接近满幅。
 * @property direction 单机模式下手的动向，见 [DopplerReading.direction]。
 */
data class DopplerReadout(
    val phase: DopplerPhase = DopplerPhase.SEARCHING,
    val velocity: Double? = null,
    val shiftHz: Double? = null,
    val level: Double? = null,
    val maxApproach: Double? = null,
    val maxRecede: Double? = null,
    val zeroingSlow: Boolean = false,
    val noSignal: Boolean = false,
    val clipping: Boolean = false,
    val direction: GestureDirection? = null,
)

/** 推入一帧录音的结果：新的读数，和到了该发的时候的一份曲线快照。 */
class DopplerUpdate(val readout: DopplerReadout, val trend: DopplerTrend?)

/**
 * 一次「听」的测量在计算线程上的全部状态：分析器、跟踪器、断档检测、数字静音、削波、最快值和曲线。
 *
 * [reflect] 为假是双机（听另一台的载波，[ListenTracker]）；为真是单机（本机放、本机听反射：分析器减掉直流，[ReflectTracker]）。
 *
 * - 采样率按每帧的 [push] 参数算；变了、或录音断档（[StreamGapDetector]）时分析器和跟踪器从头来（重新找声源、校零）。
 * - 曲线的时间按已处理的采样数推，这次测量里一直累加，断档重建时不清零（清零会让时间倒退、曲线乱掉）。
 * - 曲线只收测速中的有效帧，每 [TREND_EVERY] 帧发一份快照，最多留 [TREND_POINTS] 个点。离开测速（声源丢了、重新校零、
 *   断档重来、单机太弱）时补一个 NaN，图表在这里断开，不把没测的那一段连成直线；测速中零星几帧无效仍然连着。
 *
 * 不是线程安全的：一次测量里只在一个协程里按顺序调用。
 */
class DopplerSession(private val carrierHz: Double, private val reflect: Boolean = false) {

    private var analyzer: DopplerAnalyzer? = null
    private var tracker: SpectrumTracker = newTracker()
    private val clipHold = if (reflect) REFLECT_CLIP_HOLD_SECONDS else CLIP_HOLD_SECONDS
    private var rate = 0
    private val gaps = StreamGapDetector()
    private val silence = SilenceWatch()

    /** 这次测量已处理的秒数（按采样数）。 */
    private var elapsedSeconds = 0.0

    /** 当前分析器从这次测量的第几秒开始。 */
    private var analyzerStart = 0.0
    private var clipUntil = Double.NEGATIVE_INFINITY

    private val trendTimes = LongArray(TREND_POINTS)
    private val trendValues = FloatArray(TREND_POINTS)
    private var trendStart = 0
    private var trendSize = 0
    private var framesSinceSnapshot = 0
    private var trendDirty = false

    private var readout = DopplerReadout()

    /**
     * 推入一帧录音。[rezero] 为真时先重新校零（并清掉最快值）。
     * [samples] 只读，不会被改。
     */
    fun push(samples: FloatArray, sampleRate: Int, timestampNanos: Long, rezero: Boolean = false): DopplerUpdate {
        if (rezero) {
            tracker.rezero()
            readout = DopplerReadout(noSignal = readout.noSignal, clipping = readout.clipping)
        }
        if (sampleRate <= 0) return DopplerUpdate(readout, null)
        if (analyzer == null || rate != sampleRate) {
            rate = sampleRate
            gaps.reset()
            silence.reset()
            rebuild()
        }
        if (!gaps.accept(timestampNanos, samples.size, sampleRate)) rebuild()
        if (SoundMath.isClipping(samples)) clipUntil = elapsedSeconds + samples.size.toDouble() / sampleRate + clipHold
        val noSignal = silence.add(samples, sampleRate)

        var last: DopplerReading? = null
        var approach = readout.maxApproach
        var recede = readout.maxRecede
        val frames = analyzer?.push(samples).orEmpty()
        for (frame in frames) {
            val r = tracker.push(frame)
            last = r
            val v = r.frameVelocity
            val millis = ((analyzerStart + frame.timeSeconds) * 1000).toLong()
            if (v != null) {
                val a = approach
                val d = recede
                if (v > 0 && (a == null || v > a)) approach = v
                if (v < 0 && (d == null || v < d)) recede = v
                appendTrend(millis, v.toFloat())
            } else if (r.phase != DopplerPhase.TRACKING && trendSize > 0 && lastTrendValue().isFinite()) {
                appendTrend(millis, Float.NaN)
            }
            framesSinceSnapshot++
        }
        elapsedSeconds += samples.size.toDouble() / sampleRate

        readout = DopplerReadout(
            phase = last?.phase ?: tracker.phase,
            velocity = last?.displayVelocity ?: readout.velocity.takeIf { tracker.phase.hasReading },
            shiftHz = last?.shiftHz ?: readout.shiftHz.takeIf { tracker.phase == DopplerPhase.TRACKING },
            level = last?.peakAmplitude ?: readout.level,
            maxApproach = approach,
            maxRecede = recede,
            zeroingSlow = last?.zeroingSlow ?: readout.zeroingSlow,
            noSignal = noSignal,
            clipping = elapsedSeconds < clipUntil,
            direction = last?.direction ?: readout.direction.takeIf { tracker.phase == DopplerPhase.TRACKING },
        )
        var trend: DopplerTrend? = null
        if (framesSinceSnapshot >= TREND_EVERY) {
            framesSinceSnapshot = 0
            if (trendDirty) {
                trendDirty = false
                trend = snapshot()
            }
        }
        return DopplerUpdate(readout, trend)
    }

    /** 当前曲线的完整快照。 */
    fun snapshot(): DopplerTrend {
        val times = LongArray(trendSize) { trendTimes[(trendStart + it) % TREND_POINTS] }
        val values = FloatArray(trendSize) { trendValues[(trendStart + it) % TREND_POINTS] }
        return DopplerTrend(times, values)
    }

    private fun rebuild() {
        analyzer = DopplerAnalyzer(rate, carrierHz, removeCarrier = reflect)
        tracker = newTracker()
        analyzerStart = elapsedSeconds
    }

    private fun lastTrendValue(): Float = trendValues[(trendStart + trendSize - 1) % TREND_POINTS]

    private fun appendTrend(millis: Long, value: Float) {
        val i = if (trendSize < TREND_POINTS) {
            (trendStart + trendSize++) % TREND_POINTS
        } else {
            trendStart.also { trendStart = (trendStart + 1) % TREND_POINTS }
        }
        trendTimes[i] = millis
        trendValues[i] = value
        trendDirty = true
    }

    private fun newTracker(): SpectrumTracker = if (reflect) ReflectTracker(carrierHz) else ListenTracker(carrierHz)

    private val DopplerPhase.hasReading: Boolean get() = this == DopplerPhase.TRACKING || this == DopplerPhase.LOST

    companion object {
        /** 曲线最多留几个点：每秒约 47 个，10 秒的窗口够用。 */
        const val TREND_POINTS = 512

        /** 每几帧谱发一份曲线快照。 */
        const val TREND_EVERY = 3

        /** 削波提示至少亮多久（秒），免得一闪一闪。 */
        const val CLIP_HOLD_SECONDS = 0.5

        /** 单机模式的削波提示至少亮多久（秒）：它要用户去调音量，留久一点。 */
        const val REFLECT_CLIP_HOLD_SECONDS = 1.0
    }
}

/**
 * 发声那一路停下以后会话要做的事。
 *
 * @property stopMeasuring 先停掉整个测量：单机模式没了载波测不了。
 * @property reason 停完以后页面要说明的原因。
 */
internal data class OutputStopAction(val stopMeasuring: Boolean, val reason: StopReason)

/**
 * 发声停在 [lastStop]（没在停、或从没放过为 null）时怎么办。用户自己停的不用说明，也不用再停一次；
 * 别的原因（拔耳机、被抢焦点、打不开）都要说明，[reflecting]（单机在放载波）时还要先停掉整个测量。
 */
internal fun outputStopped(reflecting: Boolean, lastStop: StopReason?): OutputStopAction? =
    lastStop?.takeIf { it != StopReason.REQUESTED }?.let { OutputStopAction(stopMeasuring = reflecting, reason = it) }

/**
 * 点电平步进器，电平从 [beforeDb] 变成 [afterDb] 时要不要重新校零：只有单机在放载波（[reflecting]）、电平又真的变了才要。
 * 顶在上下限时步进不动，载波没变；别的页签、或单机没在测时不放载波，都不用。
 */
internal fun levelStepRezeroes(reflecting: Boolean, beforeDb: Int, afterDb: Int): Boolean =
    reflecting && afterDb != beforeDb

/**
 * 单机测量期间盯着媒体音量的档位：每帧录音读一次交给 [changed]，和上次读到的不同就要重新校零（按了音量键，载波跟着变）。
 * 起点是开始测量时读到的档位 [start]。读不到（null）的那一次不算变，接着和上次读到的比；起点就读不到时，第一次读到的当起点。
 */
internal class VolumeWatch(start: Int?) {
    private var last = start

    /** 这次读到 [now]：和上次读到的不同时为真，同一次变化只报一回。 */
    fun changed(now: Int?): Boolean {
        if (now == null) return false
        val before = last
        last = now
        return before != null && now != before
    }
}
