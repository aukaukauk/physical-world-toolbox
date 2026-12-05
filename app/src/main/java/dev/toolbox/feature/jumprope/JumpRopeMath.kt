package dev.toolbox.feature.jumprope

import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 灵敏度：滤波后的合加速度先降到腾空线 [lowG] 以下、再升到起跳线 [highG] 以上，算一次落地。
 * 估计走路时口袋里大约在 0.6–1.6 g 之间，中档两条线都够不着。三档的值都未实测。
 */
enum class Sensitivity(val highG: Double, val lowG: Double) {
    LOW(2.2, 0.4),
    MEDIUM(1.8, 0.5),
    HIGH(1.5, 0.7),
}

/**
 * 一整段计数到现在的结果。不可变，可以直接交给界面。
 *
 * @property count 总次数（成串以前的几下在成串时补上）。
 * @property cadence 当前这一串的频率（次/分）；不在串里、间隔不够两个时为 null。
 * @property activeNanos 只算连跳中的时间：每一串从第一下到最后一下。
 * @property streak 当前这一串跳了几下；不在串里时为 0。
 * @property best 最长的一串。
 * @property inRun 正在一串里。
 */
data class JumpSnapshot(
    val count: Int = 0,
    val cadence: Double? = null,
    val activeNanos: Long = 0L,
    val streak: Int = 0,
    val best: Int = 0,
    val inRun: Boolean = false,
) {
    companion object {
        val EMPTY = JumpSnapshot()
    }
}

/**
 * 跳绳计数器：逐条吃加速度计读数（m/s²），数落地的次数。
 *
 * 每跳一次，腾空时合加速度接近 0，落地蹬地时冲到 2–4 g。合加速度先过一阶低通（压掉落地的毛刺和双峰），
 * 先降到腾空线以下、再升到起跳线以上算一个候选（两条线之间是回差，一次落地只过一次）；两个候选至少隔 [REFRACTORY_NANOS]。
 * 候选要连着 [RUN_MIN_JUMPS] 个、间隔均匀才算成串，成串时把前面几下补进次数；之后每个候选都算一下，
 * [RUN_GAP_NANOS] 没有下一下，这一串结束。
 *
 * 一个实例数一整段：停止再继续不换实例（时间戳断档只重置滤波器），清零才换新的。不是线程安全的，只在一个协程里用。
 *
 * @param sensitivity 每条读数取一次，计数中改灵敏度立即生效。
 */
class JumpCounter(private val sensitivity: () -> Sensitivity = { Sensitivity.MEDIUM }) {
    private var lastT = 0L
    private var hasLast = false
    private var filtered = Double.NaN
    private var dipped = false
    private var lastCandidate = 0L
    private var hasCandidate = false

    private var inRun = false
    private var lastJump = 0L
    private val pending = LongArray(RUN_MIN_JUMPS)
    private var pendingSize = 0
    private val intervals = ArrayDeque<Long>(CADENCE_INTERVALS + 1)

    private var count = 0
    private var streak = 0
    private var best = 0
    private var activeNanos = 0L

    /** 过了两条线的次数（包括没成串、被丢掉的），只给测试看。 */
    internal var candidates = 0
        private set

    /**
     * 吃一条读数 [t]（纳秒）、[x] [y] [z]（m/s²），返回滤波后的合加速度（g），画曲线用。
     * 读数不是有限值时不动状态，返回上一次的滤波值（还没有时是 NaN）。
     */
    fun add(t: Long, x: Float, y: Float, z: Float): Float {
        val m = JumpRopeMath.magnitudeG(x, y, z)
        if (!m.isFinite()) return filtered.toFloat()
        val dt = t - lastT
        if (!hasLast || dt < 0 || dt > GAP_NANOS) {
            // 第一条、断档（包括停止后再继续）：滤波器从这一条重新开始，之前的「腾空过」不算
            if (hasLast && dt < 0) restartRun()
            filtered = m
            dipped = false
        } else {
            filtered += (m - filtered) * (1 - exp(-dt / 1e9 / FILTER_TAU_S))
        }
        lastT = t
        hasLast = true

        val s = sensitivity()
        if (filtered <= s.lowG) dipped = true
        if (filtered >= s.highG && dipped) {
            dipped = false
            if (!hasCandidate || t - lastCandidate >= REFRACTORY_NANOS) {
                lastCandidate = t
                hasCandidate = true
                onCandidate(t)
            }
        }
        return filtered.toFloat()
    }

    /** 到 [now] 为止的结果；[now] 离上一下超过 [RUN_GAP_NANOS] 时这一串在这里结束。 */
    fun snapshot(now: Long): JumpSnapshot {
        if (inRun && now - lastJump > RUN_GAP_NANOS) endRun()
        val cadence = if (intervals.size >= 2) 60e9 / medianOf(intervals) else null
        return JumpSnapshot(count, cadence, activeNanos, streak, best, inRun)
    }

    private fun onCandidate(t: Long) {
        candidates++
        if (inRun && t - lastJump > RUN_GAP_NANOS) endRun()
        if (inRun) {
            val gap = t - lastJump
            count++
            streak++
            activeNanos += gap
            pushInterval(gap)
            lastJump = t
        } else {
            if (pendingSize > 0 && t - pending[pendingSize - 1] > RUN_GAP_NANOS) pendingSize = 0
            pending[pendingSize++] = t
            if (pendingSize == RUN_MIN_JUMPS) {
                val first = pending[1] - pending[0]
                val second = pending[2] - pending[1]
                if (even(first, second)) {
                    count += RUN_MIN_JUMPS
                    streak = RUN_MIN_JUMPS
                    activeNanos += pending[2] - pending[0]
                    pushInterval(first)
                    pushInterval(second)
                    lastJump = t
                    pendingSize = 0
                    inRun = true
                } else {
                    // 不匀：丢掉最早的一个，拿后两个接着等
                    pending[0] = pending[1]
                    pending[1] = pending[2]
                    pendingSize = RUN_MIN_JUMPS - 1
                }
            }
        }
        best = max(best, streak)
    }

    private fun pushInterval(gap: Long) {
        intervals.addLast(gap)
        while (intervals.size > CADENCE_INTERVALS) intervals.removeFirst()
    }

    private fun endRun() {
        inRun = false
        streak = 0
        intervals.clear()
    }

    /** 时间倒退：这一串和还没成串的候选都作废，已经数过的不动。 */
    private fun restartRun() {
        endRun()
        pendingSize = 0
        hasCandidate = false
    }

    private fun even(a: Long, b: Long): Boolean {
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        return lo > 0 && hi.toDouble() / lo <= RUN_MAX_RATIO
    }

    companion object {
        /** 合加速度一阶低通的时间常数（秒），约 8 Hz。 */
        const val FILTER_TAU_S = 0.02

        /** 两次落地至少隔这么久（约每秒 6 下）。 */
        const val REFRACTORY_NANOS = 160_000_000L

        /** 连着几下才算成串。 */
        const val RUN_MIN_JUMPS = 3

        /** 相邻两下超过这么久就不算一串。 */
        const val RUN_GAP_NANOS = 1_500_000_000L

        /** 成串前两个间隔之比的上限：塞手机进口袋的磕碰不会这么匀。 */
        const val RUN_MAX_RATIO = 1.6

        /** 频率取当前这一串最近几个间隔的中位数，漏数一下不会把频率拉低一半。 */
        const val CADENCE_INTERVALS = 8

        /** 相邻两条读数超过这么久算断档，滤波器重新开始。 */
        const val GAP_NANOS = 200_000_000L
    }
}

/** 跳绳计数的换算和格式化。 */
object JumpRopeMath {
    /** 标准重力加速度（m/s²）。 */
    const val G = 9.80665

    /** 合加速度，单位 g。 */
    fun magnitudeG(x: Float, y: Float, z: Float): Double {
        val xd = x.toDouble()
        val yd = y.toDouble()
        val zd = z.toDouble()
        return sqrt(xd * xd + yd * yd + zd * zd) / G
    }

    /** 次数：「128」。 */
    fun formatCount(count: Int): String = String.format(Locale.ROOT, "%d", count)

    /** 频率取整：「150」。 */
    fun formatCadence(perMinute: Double): String = String.format(Locale.ROOT, "%.0f", perMinute)

    /** 门限一位小数：「1.8」。 */
    fun formatG(g: Double): String = String.format(Locale.ROOT, "%.1f", g)
}

/** 中位数；偶数个时取中间两个的平均。调用方保证非空。 */
internal fun medianOf(values: Collection<Long>): Double {
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
}
