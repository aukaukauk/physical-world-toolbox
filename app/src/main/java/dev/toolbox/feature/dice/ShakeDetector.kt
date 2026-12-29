package dev.toolbox.feature.dice

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** [ShakeDetector] 报出的事件。 */
sealed interface ShakeEvent {
    /** 开始摇了。 */
    data object Started : ShakeEvent

    /**
     * 摇动中骰子撞了一下盒壁：手甩到头、猛地往回收的那一刻。来回摇一趟两下。
     *
     * @property hard 甩得重。
     */
    data class Knock(val hard: Boolean) : ShakeEvent

    /**
     * 摇完了（停下来了，或摇得太久被强制结束）。
     *
     * @property intensity 这次摇动里包络的最大值（m/s²），决定滚多久。
     */
    data class Ended(val intensity: Float) : ShakeEvent

    /** 摇到一半读数断了（退到后台、时间戳倒退）：这次不算，也不出结果。 */
    data object Cancelled : ShakeEvent
}

/**
 * 从加速度计读数里认出「摇了一阵」。
 *
 * 每条读数算 d = | |a| − g |（离开静止的程度，和手机朝向无关），再按相邻两条的真实时间间隔做一阶低通
 * （时间常数 [TAU_SECONDS]）得到包络 e。e 在 [SHAKE_ON] 以上连续 [START_HOLD_NANOS] 算开始，
 * 在 [SHAKE_OFF] 以下连续 [END_HOLD_NANOS] 算摇完；中间的回差让摇动中的起伏不会被拆成几次。
 * 阈值是按物理估的，未实测。
 *
 * 不是线程安全的：只在读数那个协程里调用 [add]。
 *
 * @param quietUntilNanos 这个时刻（和读数时间戳同一个时钟）之前不认新的摇动；每条读数取一次。
 */
class ShakeDetector(private val quietUntilNanos: () -> Long = { Long.MIN_VALUE }) {
    private var lastT = NONE
    private var envelope = 0.0

    /** 包络在开始线以上的起点；不在线上时为 [NONE]。 */
    private var aboveSince = NONE
    private var candidatePeak = 0.0

    private var shaking = false
    private var shakeStart = 0L
    private var belowSince = NONE
    private var peak = 0.0

    /** 重力在三轴上的分量，由读数慢慢平均出来；扣掉它剩下的就是手甩的加速度。 */
    private var gx = 0.0
    private var gy = 0.0
    private var gz = 0.0

    /** 找手甩的加速度的一个个峰：正往上走时 [turn] 是到现在的最高点，正往下走时是最低点。 */
    private var rising = false
    private var turn = 0.0
    private var knockedAt = NONE

    /** 摇得太久被强制结束以后，要等手真的停下来才认下一次，免得坐车时一轮接一轮。 */
    private var latched = false

    /** 正在一次摇动中（已报过 [ShakeEvent.Started]、还没报结束）。 */
    val isShaking: Boolean get() = shaking

    /** 喂一条读数（时间戳纳秒，三轴 m/s²），有事件就返回。 */
    fun add(timestampNanos: Long, x: Float, y: Float, z: Float): ShakeEvent? {
        val t = timestampNanos
        if (lastT != NONE) {
            // 换精度时数据流会把上一条原样再发一次：跳过
            if (t == lastT) return null
            if (t < lastT || t - lastT > GAP_NANOS) {
                val wasShaking = shaking
                reset()
                lastT = t
                gx = x.toDouble()
                gy = y.toDouble()
                gz = z.toDouble()
                return if (wasShaking) ShakeEvent.Cancelled else null
            }
        }
        val d = abs(magnitude(x.toDouble(), y.toDouble(), z.toDouble()) - G)
        if (lastT == NONE) {
            lastT = t
            gx = x.toDouble()
            gy = y.toDouble()
            gz = z.toDouble()
            return null
        }
        val dtSeconds = (t - lastT) / NANOS_PER_SECOND
        lastT = t
        envelope += (d - envelope) * (1 - exp(-dtSeconds / TAU_SECONDS))
        val e = envelope
        val follow = 1 - exp(-dtSeconds / GRAVITY_TAU_SECONDS)
        gx += (x - gx) * follow
        gy += (y - gy) * follow
        gz += (z - gz) * follow
        val swing = magnitude(x - gx, y - gy, z - gz)

        if (shaking) {
            peak = max(peak, e)
            if (e < SHAKE_OFF) {
                if (belowSince == NONE) belowSince = t
                if (t - belowSince >= END_HOLD_NANOS) return finish(forced = false)
            } else {
                belowSince = NONE
            }
            if (t - shakeStart >= MAX_SHAKE_NANOS) return finish(forced = true)
            return knock(t, swing)
        }

        if (latched) {
            if (e < SHAKE_OFF) {
                if (belowSince == NONE) belowSince = t
                if (t - belowSince >= END_HOLD_NANOS) {
                    latched = false
                    belowSince = NONE
                }
            } else {
                belowSince = NONE
            }
            return null
        }

        if (t < quietUntilNanos()) {
            aboveSince = NONE
            return null
        }
        if (e >= SHAKE_ON) {
            if (aboveSince == NONE) {
                aboveSince = t
                candidatePeak = e
            } else {
                candidatePeak = max(candidatePeak, e)
            }
            if (t - aboveSince >= START_HOLD_NANOS) {
                shaking = true
                shakeStart = t
                peak = candidatePeak
                belowSince = NONE
                aboveSince = NONE
                rising = false
                turn = swing
                knockedAt = NONE
                return ShakeEvent.Started
            }
        } else {
            aboveSince = NONE
        }
        return null
    }

    /** 手甩的加速度 [a] 过了一个够高的峰就是撞了一下；起伏不到 [KNOCK_PROMINENCE] 的不算，马达自己的余震也就不会再引出一下。 */
    private fun knock(t: Long, a: Double): ShakeEvent? {
        if (!rising) {
            turn = minOf(turn, a)
            if (a > turn + KNOCK_PROMINENCE) {
                rising = true
                turn = a
            }
            return null
        }
        turn = max(turn, a)
        if (a > turn - KNOCK_PROMINENCE) return null
        val crest = turn
        rising = false
        turn = a
        if (crest < KNOCK_ON || (knockedAt != NONE && t - knockedAt < KNOCK_GAP_NANOS)) return null
        knockedAt = t
        return ShakeEvent.Knock(hard = crest >= KNOCK_HARD)
    }

    private fun finish(forced: Boolean): ShakeEvent {
        shaking = false
        latched = forced
        belowSince = NONE
        aboveSince = NONE
        return ShakeEvent.Ended(peak.toFloat())
    }

    private fun reset() {
        lastT = NONE
        envelope = 0.0
        aboveSince = NONE
        candidatePeak = 0.0
        shaking = false
        belowSince = NONE
        peak = 0.0
        latched = false
    }

    companion object {
        /** 标准重力加速度（m/s²）。 */
        const val G = 9.80665

        /** 包络的时间常数（秒）。 */
        const val TAU_SECONDS = 0.15

        /** 平均重力方向的时间常数（秒）：比摇一趟长得多。 */
        const val GRAVITY_TAU_SECONDS = 0.6

        /** 包络到这么大（m/s²）才可能算开始摇。估计用力摇时 5–15、走路 1–2。未实测；走路误触发就提到 6。 */
        const val SHAKE_ON = 4.0f

        /** 包络低于这么多（m/s²）才可能算摇完。和 [SHAKE_ON] 之间是回差。未实测。 */
        const val SHAKE_OFF = 2.0f

        /** 峰要有这么高（m/s²）才算撞了一下，再高到下面这个数就算重的。未实测。 */
        const val KNOCK_ON = 5.0
        const val KNOCK_HARD = 12.0

        /** 从峰上落下、从谷里升起这么多（m/s²）才认。 */
        const val KNOCK_PROMINENCE = 2.5

        /** 两下之间至少隔这么久，再密就连成一片嗡嗡声。 */
        const val KNOCK_GAP_NANOS = 80_000_000L

        /** 包络在开始线上连续这么久才算开始：一下 100 ms 的猛磕，包络在线上只停约 200 ms。 */
        const val START_HOLD_NANOS = 300_000_000L

        /** 包络在结束线下连续这么久才算摇完。 */
        const val END_HOLD_NANOS = 250_000_000L

        /** 一直在颠（坐车）时，摇了这么久强制结束，不卡在「摇动中」。 */
        const val MAX_SHAKE_NANOS = 10_000_000_000L

        /** 出结果以后这么久不认新的摇动：手还没停稳、触感马达的余波。 */
        const val HOLDOFF_NANOS = 500_000_000L

        /** 相邻两条读数隔这么久就当断了，整体重置。 */
        const val GAP_NANOS = 500_000_000L

        private const val NONE = Long.MIN_VALUE
        private const val NANOS_PER_SECOND = 1e9

        private fun magnitude(x: Double, y: Double, z: Double): Double = sqrt(x * x + y * y + z * z)
    }
}
