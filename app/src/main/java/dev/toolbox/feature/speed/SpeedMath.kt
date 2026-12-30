package dev.toolbox.feature.speed

import dev.toolbox.core.fixed
import dev.toolbox.core.fixedUnits
import kotlin.math.abs

/** 速度单位（设计稿的三个选项）。[perMeterPerSecond]：1 m/s 等于多少个这个单位。 */
enum class SpeedUnit(val perMeterPerSecond: Double) {
    KMH(3.6),
    MS(1.0),
    MPH(3600.0 / 1609.344),
    ;

    fun fromMetersPerSecond(mps: Double): Double = mps * perMeterPerSecond
}

/**
 * 最高速度和平均速度（从打开页面或上次「清零」起）。
 *
 * - 最高：每次定位的速度取最大值。信号差时偶尔的跳变也会被记进去，页面的说明里写了。
 * - 平均：按时间加权（梯形，两次定位之间按两端速度的平均算），停下来的时间也算在内，等于「这段时间的平均速度」。
 *   两次定位间隔超过 [maxIntervalNanos]（信号丢了、退到后台）的那一段不计入，免得把空白当成匀速走过。
 *
 * 不是线程安全的：调用方加锁。纯计算，单元测试覆盖。
 */
class SpeedStats(private val maxIntervalNanos: Long = DEFAULT_MAX_INTERVAL_NANOS) {
    var maxMetersPerSecond: Double? = null
        private set

    private var weightedSum = 0.0
    private var totalSeconds = 0.0
    private var lastNanos: Long? = null
    private var lastSpeed: Double? = null

    /** 平均速度；还没有覆盖任何时间段（只收到一次定位）时为 null。 */
    val averageMetersPerSecond: Double? get() = if (totalSeconds > 0.0) weightedSum / totalSeconds else null

    /** 已经计入平均的时长（秒）。 */
    val coveredSeconds: Double get() = totalSeconds

    /** 收一次定位的速度。非有限值、负数忽略（不打断计时）。 */
    fun add(timestampNanos: Long, speedMetersPerSecond: Double) {
        if (!speedMetersPerSecond.isFinite() || speedMetersPerSecond < 0.0) return
        val prevNanos = lastNanos
        val prevSpeed = lastSpeed
        if (prevNanos != null && prevSpeed != null) {
            val dt = timestampNanos - prevNanos
            if (dt in 1..maxIntervalNanos) {
                val seconds = dt / 1e9
                weightedSum += (prevSpeed + speedMetersPerSecond) / 2 * seconds
                totalSeconds += seconds
            }
            // 时间倒退：丢掉这一段，从这条重新开始计
        }
        lastNanos = timestampNanos
        lastSpeed = speedMetersPerSecond
        maxMetersPerSecond = maxOf(maxMetersPerSecond ?: 0.0, speedMetersPerSecond)
    }

    fun reset() {
        maxMetersPerSecond = null
        weightedSum = 0.0
        totalSeconds = 0.0
        lastNanos = null
        lastSpeed = null
    }

    companion object {
        /** GNSS 每秒一次；超过 3 秒没有定位就当作断了。 */
        const val DEFAULT_MAX_INTERVAL_NANOS = 3_000_000_000L
    }
}

/** 速度表的刻度和格式。纯函数，单元测试覆盖。 */
object SpeedMath {
    /** 满刻度的档位（按正在显示的单位）：都能六等分，表盘上七个刻度数全是整数。 */
    val FULL_SCALE_STEPS = intArrayOf(6, 12, 30, 60, 120, 240, 600)

    /** 表盘分成几大格。 */
    const val DIAL_SECTIONS = 6

    /** 能放下 [value]（当前速度和最高速度里大的那个）的最小档位；超过最大档按最大档（光点停在末端）。 */
    fun fullScale(value: Double): Int {
        if (!value.isFinite()) return FULL_SCALE_STEPS.first()
        return FULL_SCALE_STEPS.firstOrNull { value <= it } ?: FULL_SCALE_STEPS.last()
    }

    /** 表盘走过的比例 0–1。 */
    fun fraction(value: Double, fullScale: Int): Float =
        if (!value.isFinite() || fullScale <= 0) 0f else (value / fullScale).coerceIn(0.0, 1.0).toFloat()

    /** 速度：一位小数。非有限值、负数返回 null。 */
    fun format(value: Double): String? =
        if (!value.isFinite() || value < 0.0) null else fixed(value, 1)

    /** 比较一位小数的显示结果。普通气压样本不生成字符串，舍入边界仍交给原格式化器。 */
    internal fun sameVerticalText(a: Double?, b: Double?): Boolean {
        if (a == null || b == null) return a == b
        val left = fixedUnits(a, 1)
        val right = fixedUnits(b, 1)
        if (left < 0 || right < 0) return formatVertical(a) == formatVertical(b)
        return left == right && (left == 0 || (a < 0) == (b < 0))
    }

    /** 垂直速度：带正负号一位小数，「+0.2」「−1.5」「0.0」。 */
    fun formatVertical(mps: Double): String? {
        if (!mps.isFinite()) return null
        val text = fixed(abs(mps), 1)
        return when {
            text == "0.0" -> text
            mps > 0 -> "+$text"
            else -> "−$text"
        }
    }

    /**
     * 速度低于系统给的速度精度：很可能是静止时 GNSS 的漂移（静止时速度常在 0–0.5 m/s 之间跳），不一定真的在动。
     */
    fun likelyDrift(speedMps: Double?, accuracyMps: Double?): Boolean =
        speedMps != null && accuracyMps != null && speedMps.isFinite() && accuracyMps.isFinite() && speedMps <= accuracyMps
}
