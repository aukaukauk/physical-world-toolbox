package dev.toolbox.feature.freefall

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * 自由落体测高的常量、换算和格式化。
 *
 * 原理：手机自由下落时加速度计读数（比力）接近 0，失重的时长 t 就是下落时间，落差 h = ½ g t²。
 * 阈值都用「g 的倍数」（合加速度 / [G]）。标「未实测」的是按物理估的，没有在真机上调过。
 */
object FreeFallMath {
    /** 标准重力加速度（m/s²）。 */
    const val G = 9.80665

    /**
     * 失重判定线（g）。松手时读数从 1 g 降到 0，中点过线的时刻相当于「瞬间松手」的时刻。
     * 翻转时传感器处有离心加速度（转动半径 7 cm、每秒一圈约 0.3 g），所以线不能再低。
     */
    const val LOW_G = 0.5

    /**
     * 落地时刻：读数离开「下落中的平均值 + 这么多」的那一刻（g）。软垫上力是慢慢升起来的，
     * 等升到 [LOW_G] 才算会晚几毫秒，1 米处每晚 10 ms 多算约 4.4 cm。未实测。
     */
    const val DEPART_G = 0.15

    /** 回到 [LOW_G] 以上后 [IMPACT_WINDOW_NANOS] 内要见到这么大的冲击才算落地（g）。未实测。 */
    const val IMPACT_G = 1.8
    const val IMPACT_WINDOW_NANOS = 80_000_000L

    /** 松手前要拿稳：|读数 − 1 g| 不超过这么多（g），连续 [STILL_MIN_NANOS]。 */
    const val STILL_BAND_G = 0.15
    const val STILL_MIN_NANOS = 300_000_000L

    /** 最后一次「拿稳」到跌破 [LOW_G] 最多隔这么久。 */
    const val RELEASE_MAX_NANOS = 300_000_000L

    /** 拿稳之后、失重之前出现过比它大的读数，算往上抛了（g）。未实测。 */
    const val THROW_G = 1.5

    /** 失重时长的有效范围：约 5 cm 到 4.9 m。 */
    const val MIN_FALL_NANOS = 100_000_000L
    const val MAX_FALL_NANOS = 1_000_000_000L

    /** 一直不松手就取消，免得屏幕一直亮着。 */
    const val ARM_TIMEOUT_NANOS = 60_000_000_000L

    /** 相邻两条读数隔这么久（或时间倒退）就整体重置。 */
    const val GAP_NANOS = 50_000_000L

    private const val NANOS_PER_SECOND = 1e9

    /** 合加速度，单位 g。 */
    fun magnitudeG(x: Float, y: Float, z: Float): Double {
        val xd = x.toDouble()
        val yd = y.toDouble()
        val zd = z.toDouble()
        return sqrt(xd * xd + yd * yd + zd * zd) / G
    }

    /**
     * 读数在 [t0]（值 [m0]）和 [t1]（值 [m1]）之间线性变化，穿过 [level] 的时刻（纳秒，四舍五入）。
     * 两个值相等时返回 [t1]。
     */
    fun cross(t0: Long, m0: Double, t1: Long, m1: Double, level: Double): Long {
        if (m0 == m1) return t1
        val fraction = (m0 - level) / (m0 - m1)
        return t0 + ((t1 - t0) * fraction).roundToLong()
    }

    /** 下落 [seconds] 秒的落差（米）。 */
    fun heightMeters(seconds: Double): Double = 0.5 * G * seconds * seconds

    /** 下落 [seconds] 秒后的速度（m/s）。 */
    fun impactSpeed(seconds: Double): Double = G * seconds

    /**
     * 落差里只由采样间隔带来的误差（米）：起止时刻各差不到一个采样间隔，合起来按一个间隔算，dh = g t dt。
     * 空气阻力、松手不干脆、垫子软带来的偏差都不在里面。
     */
    fun heightError(seconds: Double, intervalSeconds: Double): Double = G * seconds * intervalSeconds

    fun nanosToSeconds(nanos: Long): Double = nanos / NANOS_PER_SECOND

    /** 两位小数，用于米和 m/s。 */
    fun formatTwo(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

    /** 三位小数，用于失重时长（秒）。 */
    fun formatThree(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    /** 误差按厘米四舍五入、最少 1：「±2」。 */
    fun formatErrorCm(errorMeters: Double): String {
        val cm = max(1L, (errorMeters * 100).roundToLong())
        return "±$cm"
    }

    internal fun clampLow(mean: Double): Double = min(LOW_G, mean + DEPART_G)

    internal fun isStill(m: Double): Boolean = abs(m - 1.0) <= STILL_BAND_G
}

/** 检测器眼里手机现在在干什么。 */
enum class FallPhase {
    /** 还没拿稳（或者刚晃过）。 */
    SETTLING,

    /** 拿稳了，可以松手。 */
    READY,

    /** 失重中。 */
    FALLING,
}

/** 一次测量为什么作废。 */
enum class FallReject {
    /** 松手前被往上推了一下：失重段里有上升，算出来的不是落差。 */
    THROWN,

    /** 失重结束后没见到落地的冲击（多半是被手接住了）。 */
    NO_IMPACT,

    /** 失重超过 [FreeFallMath.MAX_FALL_NANOS]。 */
    TOO_LONG,

    /** 一直没有松手，超过 [FreeFallMath.ARM_TIMEOUT_NANOS]。 */
    TIMEOUT,
}

/** 检测器报出的事件。 */
sealed interface FallEvent {
    /**
     * 测到一次落地。
     *
     * @property fallNanos 失重时长。
     * @property intervalNanos 失重期间相邻读数的平均间隔，用来估误差。
     */
    data class Landed(val fallNanos: Long, val intervalNanos: Long) : FallEvent

    data class Rejected(val reason: FallReject) : FallEvent
}

/**
 * 从加速度计读数里找「拿稳 → 松手 → 失重 → 落地」。逐条喂 [add]，有结果时返回事件。
 *
 * 不是线程安全的：只在收读数的那个协程里用。时间一律用读数自带的时间戳。
 */
class FreeFallDetector {
    /** 现在的阶段；还没收到读数时也是 [FallPhase.SETTLING]。 */
    var phase: FallPhase = FallPhase.SETTLING
        private set

    private var armT: Long? = null
    private var prevT = 0L
    private var prevM = 0.0

    private var stillSince: Long? = null
    private var lastStill: Long? = null
    private var pushMax = 0.0

    private var start = 0L
    private var lows = 0
    private var sumLow = 0.0
    private var firstLowT = 0L
    private var lastLowT = 0L
    private var quietT = 0L
    private var quietM = 0.0
    private var depart: Long? = null
    private var up: Long? = null

    fun add(t: Long, x: Float, y: Float, z: Float): FallEvent? = addMagnitude(t, FreeFallMath.magnitudeG(x, y, z))

    /** 同 [add]，直接给合加速度（g）。 */
    fun addMagnitude(t: Long, m: Double): FallEvent? {
        if (armT == null) {
            armT = t
            remember(t, m)
            return null
        }
        val dt = t - prevT
        // 精度变化时数据流会把上一条原样再发一次（时间戳不变），不是新读数，跳过就行，别把正在进行的下落丢掉
        if (dt == 0L) return null
        if (dt < 0 || dt > FreeFallMath.GAP_NANOS) {
            reset()
            remember(t, m)
            return null
        }
        val event = if (phase == FallPhase.FALLING) falling(t, m) else waiting(t, m)
        remember(t, m)
        return event
    }

    private fun waiting(t: Long, m: Double): FallEvent? {
        val armed = armT ?: t
        if (t - armed > FreeFallMath.ARM_TIMEOUT_NANOS) {
            // 报一次就重新计时，不会每条读数都报
            armT = t
            reset()
            return FallEvent.Rejected(FallReject.TIMEOUT)
        }
        if (FreeFallMath.isStill(m)) {
            val since = stillSince ?: t.also { stillSince = it }
            if (t - since >= FreeFallMath.STILL_MIN_NANOS) {
                lastStill = t
                pushMax = m
            }
        } else {
            stillSince = null
            pushMax = max(pushMax, m)
        }
        val still = lastStill
        phase = if (still != null && t - still <= FreeFallMath.RELEASE_MAX_NANOS) FallPhase.READY else FallPhase.SETTLING
        if (m < FreeFallMath.LOW_G && prevM >= FreeFallMath.LOW_G && phase == FallPhase.READY) {
            if (pushMax > FreeFallMath.THROW_G) {
                reset()
                return FallEvent.Rejected(FallReject.THROWN)
            }
            start = FreeFallMath.cross(prevT, prevM, t, m, FreeFallMath.LOW_G)
            phase = FallPhase.FALLING
            lows = 1
            sumLow = m
            firstLowT = t
            lastLowT = t
            quietT = t
            quietM = m
            depart = null
            up = null
        }
        return null
    }

    private fun falling(t: Long, m: Double): FallEvent? {
        if (t - start > FreeFallMath.MAX_FALL_NANOS) {
            reset()
            return FallEvent.Rejected(FallReject.TOO_LONG)
        }
        if (m < FreeFallMath.LOW_G) {
            // 中途短暂冒过头不算落地
            lows++
            sumLow += m
            lastLowT = t
            up = null
        }
        val land = FreeFallMath.clampLow(sumLow / lows)
        if (m <= land) {
            quietT = t
            quietM = m
            depart = null
        } else if (depart == null) {
            depart = FreeFallMath.cross(quietT, quietM, t, m, land)
        }
        if (m >= FreeFallMath.LOW_G) {
            val upT = up ?: t.also { up = it }
            if (m >= FreeFallMath.IMPACT_G) {
                val fall = (depart ?: t) - start
                val interval = (lastLowT - firstLowT) / max(1, lows - 1)
                reset()
                // 太短的（手抖、碰了一下）不报，接着等
                return if (fall >= FreeFallMath.MIN_FALL_NANOS) FallEvent.Landed(fall, interval) else null
            }
            if (t - upT > FreeFallMath.IMPACT_WINDOW_NANOS) {
                val fall = (depart ?: upT) - start
                reset()
                return if (fall >= FreeFallMath.MIN_FALL_NANOS) FallEvent.Rejected(FallReject.NO_IMPACT) else null
            }
        }
        return null
    }

    private fun remember(t: Long, m: Double) {
        prevT = t
        prevM = m
    }

    /** 回到「还没拿稳」；超时的起点不动。 */
    private fun reset() {
        phase = FallPhase.SETTLING
        stillSince = null
        lastStill = null
        pushMax = 0.0
        depart = null
        up = null
    }
}
