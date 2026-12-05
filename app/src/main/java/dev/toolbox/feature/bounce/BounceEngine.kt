package dev.toolbox.feature.bounce

import dev.toolbox.feature.actimer.ClapDetector
import dev.toolbox.feature.actimer.SampleClock
import dev.toolbox.feature.actimer.SilenceWatch
import dev.toolbox.feature.actimer.powerDb

/** 弹跳球现在在哪一步。 */
enum class BouncePhase {
    /** 刚开始监听：先听 0.3 s 环境声，不触发。 */
    CALIBRATING,

    /** 等第一次落地。 */
    WAITING,

    /** 第一次落地已经听到，正在数后面的。 */
    TRACKING,

    /** 数完了，结果出来了。 */
    DONE,
}

/** 这一轮为什么没出结果。 */
enum class BounceNotice {
    /** 数到一半麦克风断过（退到后台、丢了采样），前后接不上，这次作废。 */
    INTERRUPTED,

    /** 只听到一声，后面没有跟着弹。 */
    SINGLE,
}

/**
 * 处理完一帧之后的样子（不可变，可以跨线程交给界面）。
 *
 * @property impacts 这一轮已经记下的落地次数（数完后是用上的次数）。
 * @property liveRestitution 数的过程中够三次落地后的临时恢复系数；不够时为 null。
 * @property result 数完的结果，只在 [BouncePhase.DONE] 时有。
 * @property notice 这一帧里这一轮作废了，原因；没有为 null。
 * @property levelDbfs 这一帧里 1 ms 均方的最大值（dBFS，高通之后），电平条用；还没听够环境声、或者数字静音时为 null。
 * @property ambientDbfs 环境声（dBFS）；还没听够时为 null。
 * @property triggerDbfs 触发线（dBFS）；还没听够时为 null。
 */
data class BounceSnapshot(
    val phase: BouncePhase,
    val impacts: Int = 0,
    val liveRestitution: Double? = null,
    val result: BounceResult? = null,
    val notice: BounceNotice? = null,
    val noSignal: Boolean = false,
    val levelDbfs: Float? = null,
    val ambientDbfs: Float? = null,
    val triggerDbfs: Float? = null,
)

/**
 * 弹跳球：采样序号轴（[SampleClock]）+ 响声检测（[ClapDetector]）+ 落地序列（[BounceSequence]）。纯 Kotlin，
 * 单元测试直接喂合成的帧。
 *
 * 落地时刻按「起点的采样序号 ÷ 采样率」算，不用帧的时间戳。数到一半采样不连续时这一轮作废，重新听环境声。
 * 数完之后不再处理新的帧，原样返回最后的快照。
 *
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]。
 *
 * @param thresholdDb 每帧开始时读一次触发阈值（页面上可以随时改）。
 */
class BounceEngine(private val thresholdDb: () -> Double = { ClapDetector.DEFAULT_THRESHOLD_DB }) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private val sequence = BounceSequence()
    private var detector: ClapDetector? = null

    private var phase = BouncePhase.CALIBRATING
    private var result: BounceResult? = null
    private var live: Double? = null
    private var notice: BounceNotice? = null
    private var last: BounceSnapshot? = null

    /** 处理一帧麦克风采样。返回 null 表示这一帧是重放的旧帧，丢掉了（界面保持原样）。 */
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): BounceSnapshot? {
        if (phase == BouncePhase.DONE) return last
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        notice = null
        if (clock.restartReason != null) {
            val d = detector
            if (d == null || d.sampleRateHz != sampleRateHz) detector = ClapDetector(sampleRateHz) else d.reset()
            silence.reset()
            if (phase == BouncePhase.TRACKING) notice = BounceNotice.INTERRUPTED
            sequence.reset()
            live = null
            phase = BouncePhase.CALIBRATING
        }
        val d = detector ?: return null
        d.thresholdDb = thresholdDb().coerceIn(ClapDetector.MIN_THRESHOLD_DB, ClapDetector.MAX_THRESHOLD_DB)
        val noSignal = silence.add(samples, sampleRateHz)
        d.process(samples, clock.frameStart)

        if (phase == BouncePhase.CALIBRATING && d.ready) phase = BouncePhase.WAITING
        for (i in 0 until d.eventCount) {
            val t = d.events[i].toDouble() / sampleRateHz
            // 先按这一声的时刻看上一轮是不是该结束了：两声之间隔着帧末的检查，这一声可能已经越过了结束的时刻
            if (phase == BouncePhase.TRACKING) apply(sequence.onTime(t))
            when (phase) {
                BouncePhase.WAITING -> {
                    sequence.reset()
                    sequence.onImpact(t)
                    live = null
                    phase = BouncePhase.TRACKING
                }
                BouncePhase.TRACKING -> {
                    val before = sequence.size
                    apply(sequence.onImpact(t))
                    if (phase == BouncePhase.TRACKING && sequence.size != before) updateLive()
                }
                BouncePhase.CALIBRATING, BouncePhase.DONE -> Unit
            }
            if (phase == BouncePhase.DONE) break
        }
        if (phase == BouncePhase.TRACKING) apply(sequence.onTime(clock.position.toDouble() / sampleRateHz))

        val ready = d.ready
        val snapshot = BounceSnapshot(
            phase = phase,
            impacts = when (phase) {
                BouncePhase.TRACKING -> sequence.size
                BouncePhase.DONE -> result?.impactCount ?: 0
                else -> 0
            },
            liveRestitution = if (phase == BouncePhase.TRACKING) live else null,
            result = if (phase == BouncePhase.DONE) result else null,
            notice = notice,
            noSignal = noSignal,
            levelDbfs = if (ready && d.framePeakMeanSquare > MIN_DISPLAY_POWER) {
                powerDb(d.framePeakMeanSquare, MIN_DISPLAY_DB).toFloat()
            } else {
                null
            },
            ambientDbfs = if (ready) powerDb(d.ambientMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
            triggerDbfs = if (ready) powerDb(d.triggerMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
        )
        last = snapshot
        return snapshot
    }

    private fun apply(step: BounceStep) {
        when (step) {
            BounceStep.Continue -> Unit
            BounceStep.Single -> {
                notice = BounceNotice.SINGLE
                live = null
                phase = BouncePhase.WAITING
            }
            is BounceStep.Finished -> {
                val r = BounceMath.analyze(step.times)
                live = null
                if (r == null) {
                    phase = BouncePhase.WAITING
                } else {
                    result = if (step.truncated) r.copy(truncated = true) else r
                    phase = BouncePhase.DONE
                }
            }
        }
    }

    private fun updateLive() {
        live = if (sequence.size >= 3) BounceMath.analyze(sequence.times())?.restitution else null
    }

    companion object {
        private const val MIN_DISPLAY_DB = -120.0

        /** [MIN_DISPLAY_DB] 对应的均方。到不了这里的只有数字静音和滤波器的余响。 */
        private const val MIN_DISPLAY_POWER = 1e-12
    }
}
