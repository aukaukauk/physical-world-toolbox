package dev.toolbox.feature.elevator

import dev.toolbox.core.measure.LowPass
import kotlin.math.abs

/** 在线分段走到哪了。 */
enum class RidePhase {
    /** 等电梯启动。 */
    ARMED,

    /** 第一段：启动加速。 */
    FIRST,

    /** 匀速（只是标签，结束条件不看它）。 */
    CRUISE,

    /** 第二段：反向减速，等停稳。 */
    SECOND,

    /** 结束了，等外面取结果再 [RideDetector.reset]。 */
    ENDED,
}

/** [RideDetector.update] 报的事。 */
enum class RideEvent {
    /** 第一段确认了：电梯启动。 */
    STARTED,

    /** 反向一段确认了。 */
    REVERSED,

    /** 停稳了，正常结束。 */
    ENDED,

    /** 跑满 [RideDetector.MAX_RIDE_NANOS]，强制结束。 */
    TIMEOUT,

    /** 时间倒退：回到 [RidePhase.ARMED] 重新等。 */
    RESET,
}

/**
 * 电梯一段行程的在线分段：喂竖直加速度 `a`（已减掉静止基线，向上为正），报「启动 / 反向 / 停稳」。纯 Kotlin，不线程安全。
 *
 * `s` 是 `a` 的指数平滑（τ = [SMOOTH_SECONDS]）。
 * - 等启动 → 第一段：`|s| ≥ START` 连续 [HOLD_NANOS]，记方向；从「开始保持」那一刻累计第一段冲量 `J1 = ∫a dt`。
 * - 第一段 → 匀速：`|s| < QUIET` 连续 [HOLD_NANOS]（只是标签，`J1` 到这里为止）。
 * - → 第二段：`s` 沿反方向 `≥ START` 连续 [HOLD_NANOS]，从开始保持那一刻累计 `J2`。
 * - 第二段 → 结束：`|s| < QUIET` 连续 [END_HOLD_NANOS]，并且 `|J2| ≥ 0.6·|J1|`；结束时刻取「安静开始 + 0.5 秒」。
 *   冲量不够（匀速段里的一个小颠簸）就回到匀速继续等：必须见到分量够的反向一段才结束，匀速不会被当成停了。
 *   不用「积分速度回到零」当条件：偏置 0.03 m/s² 跑 60 秒，积分速度就漂了 1.8 m/s。
 * - 从开始保持起超过 [MAX_RIDE_NANOS] 强制结束。
 *
 * 阈值用合成信号试过（0.25–1.0 m/s² 的梯形曲线叠 9 Hz 手抖和白噪），没在真电梯上试过，待真机定。
 */
class RideDetector {
    var phase: RidePhase = RidePhase.ARMED
        private set

    /** 第一段的方向：+1 向上、−1 向下；还没启动时为 0。 */
    var sign: Int = 0
        private set

    /** 平滑后的加速度 s（m/s²）。 */
    var smoothed: Double = 0.0
        private set

    /** 第一段「开始保持」的时刻；还没启动时为 null。 */
    var holdStartNanos: Long? = null
        private set

    /** 第二段里安静开始的时刻（正常结束时就是它）；没在安静时为 null。 */
    var quietStartNanos: Long? = null
        private set

    /** 本段的结束时刻（[RidePhase.ENDED] 时有值）。 */
    var endNanos: Long? = null
        private set

    /** 第一段、第二段的冲量（m/s）。 */
    var firstImpulse: Double = 0.0
        private set
    var secondImpulse: Double = 0.0
        private set

    private var lastNanos: Long? = null
    private var lastA = 0.0

    // 正在等「保持」的候选：开始时刻、方向、从开始以来的冲量
    private var candidateNanos: Long? = null
    private var candidateSign = 0
    private var candidateImpulse = 0.0

    /** 行程的起点：第一段开始保持的时刻往前补 [PRE_ROLL_NANOS]。 */
    val startNanos: Long? get() = holdStartNanos?.let { it - PRE_ROLL_NANOS }

    /** 用时（秒）：第一段开始保持到结束时的安静开始；手动结束、超时时到结束时刻。 */
    val durationSeconds: Double?
        get() {
            val hold = holdStartNanos ?: return null
            val until = quietStartNanos.takeIf { phase == RidePhase.ENDED && endedNormally } ?: endNanos ?: return null
            return (until - hold) / 1e9
        }

    private var endedNormally = false

    /** 回到等启动，丢掉一切。 */
    fun reset() {
        phase = RidePhase.ARMED
        sign = 0
        smoothed = 0.0
        holdStartNanos = null
        quietStartNanos = null
        endNanos = null
        firstImpulse = 0.0
        secondImpulse = 0.0
        lastNanos = null
        lastA = 0.0
        endedNormally = false
        clearCandidate()
    }

    /**
     * 喂一条读数（[nanos] 是读数自带的时间戳，[a] 是竖直加速度）。返回这一条引起的事，没有为 null。
     * [RidePhase.ENDED] 以后不再处理，等外面 [reset]。
     */
    fun update(nanos: Long, a: Double): RideEvent? {
        if (phase == RidePhase.ENDED) return null
        val prev = lastNanos
        if (prev != null && nanos < prev) {
            reset()
            lastNanos = nanos
            lastA = a
            return RideEvent.RESET
        }
        lastNanos = nanos
        if (prev == null) {
            lastA = a
            return null
        }
        val dt = (nanos - prev) / 1e9
        val area = (a + lastA) * 0.5 * dt
        lastA = a
        smoothed += (a - smoothed) * LowPass.alpha(dt.toFloat(), SMOOTH_SECONDS)
        if (candidateNanos != null) candidateImpulse += area

        val hold = holdStartNanos
        if (hold != null && nanos - hold > MAX_RIDE_NANOS) {
            endNanos = nanos
            endedNormally = false
            phase = RidePhase.ENDED
            return RideEvent.TIMEOUT
        }
        return when (phase) {
            RidePhase.ARMED -> armed(nanos)
            RidePhase.FIRST -> {
                firstImpulse += area
                first(nanos)
            }
            RidePhase.CRUISE -> cruise(nanos)
            RidePhase.SECOND -> {
                secondImpulse += area
                second(nanos)
            }
            RidePhase.ENDED -> null
        }
    }

    /** 用户点了「手动结束」（或外面要以 [nanos] 收尾）：按此刻已停稳算。只在启动以后有用，返回是否结束了。 */
    fun finishNow(nanos: Long): Boolean {
        if (holdStartNanos == null || phase == RidePhase.ENDED) return false
        endNanos = nanos
        endedNormally = false
        phase = RidePhase.ENDED
        return true
    }

    private fun armed(nanos: Long): RideEvent? {
        val dir = if (smoothed >= START_ACCEL) 1 else if (smoothed <= -START_ACCEL) -1 else 0
        if (dir == 0) {
            clearCandidate()
            return null
        }
        if (candidateNanos == null || candidateSign != dir) startCandidate(nanos, dir)
        val since = candidateNanos!!
        if (nanos - since < HOLD_NANOS) return null
        sign = dir
        holdStartNanos = since
        firstImpulse = candidateImpulse
        clearCandidate()
        phase = RidePhase.FIRST
        return RideEvent.STARTED
    }

    private fun first(nanos: Long): RideEvent? {
        if (reversed()) return holdReverse(nanos, fromFirst = true)
        if (abs(smoothed) < QUIET_ACCEL) {
            if (candidateNanos == null || candidateSign != 0) startCandidate(nanos, 0)
            if (nanos - candidateNanos!! >= HOLD_NANOS) {
                clearCandidate()
                phase = RidePhase.CRUISE
            }
            return null
        }
        clearCandidate()
        return null
    }

    private fun cruise(nanos: Long): RideEvent? {
        if (reversed()) return holdReverse(nanos, fromFirst = false)
        clearCandidate()
        return null
    }

    /** 反方向超过阈值：保持够了就进第二段。从第一段进来时，候选期间的冲量从 J1 里拿出来算进 J2。 */
    private fun holdReverse(nanos: Long, fromFirst: Boolean): RideEvent? {
        if (candidateNanos == null || candidateSign != -sign) startCandidate(nanos, -sign)
        if (nanos - candidateNanos!! < HOLD_NANOS) return null
        if (fromFirst) firstImpulse -= candidateImpulse
        secondImpulse = candidateImpulse
        quietStartNanos = null
        clearCandidate()
        phase = RidePhase.SECOND
        return RideEvent.REVERSED
    }

    private fun second(nanos: Long): RideEvent? {
        if (abs(smoothed) >= QUIET_ACCEL) {
            quietStartNanos = null
            return null
        }
        val quiet = quietStartNanos ?: nanos.also { quietStartNanos = it }
        if (nanos - quiet < END_HOLD_NANOS) return null
        if (abs(secondImpulse) >= IMPULSE_RATIO * abs(firstImpulse)) {
            endNanos = quiet + END_OFFSET_NANOS
            endedNormally = true
            phase = RidePhase.ENDED
            return RideEvent.ENDED
        }
        // 反向那一段的冲量不够：只是匀速段里的一个颠簸，回到匀速接着等
        quietStartNanos = null
        secondImpulse = 0.0
        phase = RidePhase.CRUISE
        return null
    }

    private fun reversed(): Boolean = sign != 0 && smoothed * sign <= -START_ACCEL

    private fun startCandidate(nanos: Long, dir: Int) {
        candidateNanos = nanos
        candidateSign = dir
        candidateImpulse = 0.0
    }

    private fun clearCandidate() {
        candidateNanos = null
        candidateSign = 0
        candidateImpulse = 0.0
    }

    companion object {
        /** 平滑的时间常数（秒）：9 Hz 的手抖压到约 1/14。 */
        const val SMOOTH_SECONDS = 0.25f

        /** 启动、反向的阈值（m/s²）。比这慢的电梯测不到。待真机定。 */
        const val START_ACCEL = 0.18

        /** 安静的阈值（m/s²）。待真机定。 */
        const val QUIET_ACCEL = 0.10

        /** 启动、反向、转匀速都要保持这么久。 */
        const val HOLD_NANOS = 300_000_000L

        /** 第二段里安静保持这么久才算停稳。 */
        const val END_HOLD_NANOS = 1_000_000_000L

        /** 结束时刻取安静开始后这么久（平滑带来的滞后）。 */
        const val END_OFFSET_NANOS = 500_000_000L

        /** 起点往前补这么久：保持开始时电梯其实已经在加速了。 */
        const val PRE_ROLL_NANOS = 1_000_000_000L

        /** 第二段的冲量至少是第一段的这么多倍才算停。 */
        const val IMPULSE_RATIO = 0.6

        /** 从启动起最多跑这么久。 */
        const val MAX_RIDE_NANOS = 180_000_000_000L
    }
}
