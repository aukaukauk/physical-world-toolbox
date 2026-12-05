package dev.toolbox.feature.elevator

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 电梯往哪走。 */
enum class RideDirection { UP, DOWN }

/** 「走了几米」是怎么算出来的。 */
enum class RideQuality {
    /** 加速度积分再用气压高度差消掉漂移：最准。 */
    FUSED,

    /** 没有气压计（或气压窗口里点不够）：只靠加速度积分，误差到米级。 */
    ACCEL_ONLY,

    /** 两种算法差太多（超过一半），没有融合：结果不可信。 */
    MISMATCH,
}

/** 这一段是怎么结束的。 */
enum class RideEnding {
    /** 见到反向的一段、停稳后自动结束。 */
    NORMAL,

    /** 用户点了「手动结束」，按此刻已停稳算。 */
    MANUAL,

    /** 跑满 [RideDetector.MAX_RIDE_NANOS] 强制结束。 */
    TIMEOUT,
}

/**
 * 一段电梯的结果。速度、加速度都是正数，方向看 [direction]；高度带符号（向上为正）。
 *
 * @property maxSpeed 最高速度（m/s）。
 * @property startAccel 启动加速度：0.5 秒滑动平均后沿运动方向的最大值（m/s²）。
 * @property brakeAccel 制动加速度：同上，反方向最大值的绝对值（m/s²）。
 * @property height 走了多少米：融合时是气压高度差，否则是加速度积分的高度。
 * @property heightAccel 只靠加速度积分（零速修正后）的高度。
 * @property durationSeconds 用时：第一段开始加速到停稳；手动结束、超时时到结束那一刻。
 */
data class RideResult(
    val direction: RideDirection,
    val maxSpeed: Double,
    val startAccel: Double,
    val brakeAccel: Double,
    val height: Double,
    val heightAccel: Double,
    val durationSeconds: Double,
    val quality: RideQuality,
    val ending: RideEnding = RideEnding.NORMAL,
)

/**
 * 事后重算的整段结果，外加修正后的曲线（时间同输入，秒）。
 *
 * @property speed 修正后的竖直速度（m/s，带符号，向上为正）。
 * @property accel 修正后的竖直加速度（m/s²，带符号）。
 */
class RideAnalysis(
    val maxSpeed: Double,
    val startAccel: Double,
    val brakeAccel: Double,
    val height: Double,
    val heightAccel: Double,
    val quality: RideQuality,
    val speed: DoubleArray,
    val accel: DoubleArray,
)

/**
 * 电梯测速的纯计算：竖直分量、积分、零速修正、用气压高度差消漂移、事后重算整段、层高步进、读数格式。
 * 不碰 Android，单元测试覆盖。
 */
object ElevatorMath {
    /** 标准重力（m/s²），只用于说明和测试；基线用实测的静止读数。 */
    const val STANDARD_GRAVITY = 9.80665

    /** 气压高度和加速度高度之差占比超过这个就不融合（`|h − Hb| / max(|Hb|, 3 m)`）。待真机定。 */
    const val MISMATCH_RATIO = 0.5

    /** 判断差多少时，分母至少取这么多米：走一两层时气压的几十厘米噪声不至于直接判成对不上。 */
    const val MISMATCH_FLOOR_METERS = 3.0

    /** 启动、制动加速度先做这么长的滑动平均（秒），压掉手抖。 */
    const val ACCEL_WINDOW_SECONDS = 0.5

    /** 比这短的一段（秒）当成手抬了一下，不出结果。 */
    const val MIN_RIDE_SECONDS = 2.5

    /** 走得比这少（米）也当成手抬了一下。 */
    const val MIN_RIDE_METERS = 1.5

    /** 层高步进器：以十分之一米为单位，2.5–5.0 m，默认 3.0 m。 */
    const val FLOOR_MIN_TENTHS = 25
    const val FLOOR_MAX_TENTHS = 50
    const val FLOOR_DEFAULT_TENTHS = 30

    /** 竖直方向的单位向量太短（还没有读数、全是 0）时不算。 */
    private const val MIN_UP_NORM = 1e-3

    private const val MINUS = "−"

    /**
     * 加速度在「上」方向的投影：`a · up / |up|`。静止时约 +9.81（Android 的约定是静止时读数指向上）。
     * [up] 只用方向、不用大小（重力传感器的大小在电梯加速时各厂商处理不一样）。非有限值或 [up] 太短时返回 null。
     */
    fun vertical(ax: Double, ay: Double, az: Double, ux: Double, uy: Double, uz: Double): Double? {
        val n = sqrt(ux * ux + uy * uy + uz * uz)
        if (!n.isFinite() || n < MIN_UP_NORM) return null
        val p = (ax * ux + ay * uy + az * uz) / n
        return if (p.isFinite()) p else null
    }

    /** 梯形积分的累积值：`out[0] = 0`，`out[i] = ∫ y dt` 从 `t[0]` 到 `t[i]`。[t] 单位秒、递增。 */
    fun integrate(t: DoubleArray, y: DoubleArray): DoubleArray {
        require(t.size == y.size) { "时间和数值的长度不一样" }
        val out = DoubleArray(t.size)
        for (i in 1 until t.size) out[i] = out[i - 1] + (y[i] + y[i - 1]) * 0.5 * (t[i] - t[i - 1])
        return out
    }

    /**
     * 零速修正的常数偏置：起止速度都是 0，所以积分速度在末尾的余量全算成常数偏置，`b = V(T) / T`。
     * 梯形积分对常数是精确的，减掉 b 以后末尾速度正好回到 0。不到两个点或时长为 0 时返回 0。
     */
    fun zeroVelocityBias(t: DoubleArray, a: DoubleArray): Double {
        if (t.size < 2) return 0.0
        val span = t.last() - t.first()
        if (span <= 0.0) return 0.0
        return integrate(t, a).last() / span
    }

    /**
     * 用已知高度差 [targetHeight] 消掉一个线性漂移 `c · (τ − T/2)`：这一项对 [0, T] 的积分是 0，所以不改变末尾速度 0；
     * 选 c 让末尾高度正好等于 [targetHeight]。连续情形下 `c = 12 · (Hb − h(T)) / T³`；这里按同一套梯形积分数值地求，
     * 不均匀的采样间隔下也精确。返回 c（m/s³）。不到三个点时返回 0。
     */
    fun driftForHeight(t: DoubleArray, a: DoubleArray, targetHeight: Double): Double {
        if (t.size < 3) return 0.0
        val t0 = t.first()
        val half = (t.last() - t0) / 2
        val shape = DoubleArray(t.size) { (t[it] - t0) - half }
        val unitHeight = integrate(t, integrate(t, shape)).last()
        if (unitHeight == 0.0 || !unitHeight.isFinite()) return 0.0
        val height = integrate(t, integrate(t, a)).last()
        // a2 = a − c · shape ⇒ h2(T) = h(T) − c · unitHeight
        return (height - targetHeight) / unitHeight
    }

    /** 把 [driftForHeight] 求出的 c 用到加速度上：`a − c · (τ − T/2)`。 */
    fun removeDrift(t: DoubleArray, a: DoubleArray, c: Double): DoubleArray {
        if (t.isEmpty()) return a.copyOf()
        val t0 = t.first()
        val half = (t.last() - t0) / 2
        return DoubleArray(a.size) { a[it] - c * ((t[it] - t0) - half) }
    }

    /** 加速度高度和气压高度差 [baroHeight] 对得上（差不超过一半）时才融合。 */
    fun agrees(accelHeight: Double, baroHeight: Double): Boolean =
        abs(accelHeight - baroHeight) / max(abs(baroHeight), MISMATCH_FLOOR_METERS) <= MISMATCH_RATIO

    /**
     * 事后重算一整段。[t]（秒，递增）和 [a]（竖直加速度，m/s²，向上为正，已减掉静止基线）是 `[tStart, tEnd]` 里的样本，
     * 起止都按静止算。[sign] 是第一段的方向（+1 向上，−1 向下）。[baroHeight] 是同一段的气压高度差，没有时为 null。
     *
     * 1. 零速修正：减掉常数偏置，积分得速度、高度。
     * 2. 有气压且对得上（[agrees]）时再消一个线性漂移，让高度等于气压高度差；对不上时不做，标 [RideQuality.MISMATCH]。
     */
    fun analyze(t: DoubleArray, a: DoubleArray, sign: Int, baroHeight: Double?): RideAnalysis {
        require(t.size == a.size) { "时间和数值的长度不一样" }
        val bias = zeroVelocityBias(t, a)
        val a1 = DoubleArray(a.size) { a[it] - bias }
        val heightAccel = integrate(t, integrate(t, a1)).lastOrNull() ?: 0.0
        val quality: RideQuality
        val corrected: DoubleArray
        when {
            baroHeight == null || !baroHeight.isFinite() -> {
                quality = RideQuality.ACCEL_ONLY
                corrected = a1
            }
            agrees(heightAccel, baroHeight) -> {
                quality = RideQuality.FUSED
                corrected = removeDrift(t, a1, driftForHeight(t, a1, baroHeight))
            }
            else -> {
                quality = RideQuality.MISMATCH
                corrected = a1
            }
        }
        val speed = integrate(t, corrected)
        val maxSpeed = speed.maxOfOrNull { abs(it) } ?: 0.0
        val s = if (sign < 0) -1.0 else 1.0
        val smooth = movingAverage(t, corrected, ACCEL_WINDOW_SECONDS)
        var hi = 0.0
        var lo = 0.0
        for (v in smooth) {
            val along = s * v
            if (along > hi) hi = along
            if (along < lo) lo = along
        }
        val height = if (quality == RideQuality.FUSED) baroHeight!! else heightAccel
        return RideAnalysis(
            maxSpeed = maxSpeed,
            startAccel = hi,
            brakeAccel = -lo,
            height = height,
            heightAccel = heightAccel,
            quality = quality,
            speed = speed,
            accel = corrected,
        )
    }

    /** 以每个样本为中心、宽 [window] 秒的滑动平均（按样本数平均；窗口两端在数据边上截断）。 */
    fun movingAverage(t: DoubleArray, y: DoubleArray, window: Double): DoubleArray {
        val n = t.size
        val out = DoubleArray(n)
        if (n == 0) return out
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + y[i]
        val half = window / 2
        var lo = 0
        var hi = 0
        for (i in 0 until n) {
            while (t[lo] < t[i] - half) lo++
            while (hi + 1 < n && t[hi + 1] <= t[i] + half) hi++
            if (hi < i) hi = i
            out[i] = (prefix[hi + 1] - prefix[lo]) / (hi + 1 - lo)
        }
        return out
    }

    /** 一段太短或走得太少：当成手抬了一下，不出结果。 */
    fun isVetoed(durationSeconds: Double, height: Double): Boolean =
        durationSeconds < MIN_RIDE_SECONDS || abs(height) < MIN_RIDE_METERS

    /** 按层高（十分之一米）换算楼层数，四舍五入，不带方向。 */
    fun floors(height: Double, floorTenths: Int): Int {
        if (!height.isFinite() || floorTenths <= 0) return 0
        return (abs(height) / (floorTenths / 10.0)).roundToInt()
    }

    /** 层高步进：走一格（十分之一米），夹在允许范围内。 */
    fun stepFloor(tenths: Int, delta: Int): Int = (tenths + delta).coerceIn(FLOOR_MIN_TENTHS, FLOOR_MAX_TENTHS)

    // ── 格式 ──

    /** 速度（m/s），两位小数。负数用「−」，四舍五入成 0 的不带负号。 */
    fun formatSpeed(mps: Double): String = signedFixed(mps, 2, plus = false)

    /** 加速度大小（m/s²），两位小数。 */
    fun formatAccel(mps2: Double): String = signedFixed(mps2, 2, plus = false)

    /** 带符号的高度（米），一位小数：「+30.3」「−12.0」，四舍五入成 0 的写「0.0」。 */
    fun formatHeight(meters: Double): String = signedFixed(meters, 1, plus = true)

    /** 不带符号的距离（米），一位小数。 */
    fun formatDistance(meters: Double): String = signedFixed(abs(meters), 1, plus = false)

    /** 用时（秒），一位小数。 */
    fun formatSeconds(seconds: Double): String = signedFixed(seconds, 1, plus = false)

    /** 层高（米），一位小数：「3.0」。 */
    fun formatFloorHeight(tenths: Int): String = String.format(Locale.ROOT, "%.1f", tenths / 10.0)

    private fun signedFixed(value: Double, decimals: Int, plus: Boolean): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", abs(value))
        val zero = text.all { it == '0' || it == '.' }
        return when {
            zero -> text
            value < 0 -> MINUS + text
            plus -> "+$text"
            else -> text
        }
    }
}
