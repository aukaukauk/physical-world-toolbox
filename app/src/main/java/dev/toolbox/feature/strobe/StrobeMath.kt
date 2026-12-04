package dev.toolbox.feature.strobe

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 频闪仪用什么发光。 */
enum class StrobeSource { FLASH, SCREEN }

/** 频闪仪的纯计算：频率步进和显示、转速换算、闪光灯上限估计、屏幕闪烁的逐帧排程。 */
internal object StrobeMath {

    const val MIN_HZ = 0.5
    const val MAX_HZ = 60.0
    const val DEFAULT_HZ = 12.0

    /** 步进 0.1 Hz（长按连发）；从「对准转速」输入的值可能不在 0.1 的格点上，下一步先对齐到格点。 */
    private const val GRID = 10.0

    /** 闪光灯的硬上限：手电筒模式的开关要经过相机服务，一般只能到 15 Hz 左右。 */
    const val FLASH_HARD_CAP_HZ = 15.0

    /** 占空比选项（点读数卡切换）：频闪观察时亮的时间越短，动的物体越清楚，但越暗。 */
    val DUTY_OPTIONS = listOf(0.5, 0.25, 0.1)

    fun clamp(hz: Double): Double = hz.coerceIn(MIN_HZ, MAX_HZ)

    fun step(hz: Double, up: Boolean): Double {
        val k = hz * GRID
        val next = if (up) floor(k + 1e-6) + 1 else ceil(k - 1e-6) - 1
        return clamp(next / GRID)
    }

    /** 「12.0」「24.17」：在 0.1 格点上写一位小数，否则两位。 */
    fun format(hz: Double): String {
        val onGrid = kotlin.math.abs(hz * GRID - (hz * GRID).roundToLong()) < 1e-6
        return String.format(Locale.ROOT, if (onGrid) "%.1f" else "%.2f", hz)
    }

    fun rpm(hz: Double): Int = (hz * 60).roundToInt()

    /** 转速（次/分）→ 频率，夹到范围里。不是正数时为 null。 */
    fun fromRpm(rpm: Double): Double? = if (rpm.isFinite() && rpm > 0) clamp(rpm / 60.0) else null

    fun periodMillis(hz: Double): Double = 1000.0 / hz

    /** 周期的文字：1 s 以下写毫秒（整数），以上写秒（两位小数）。 */
    fun formatPeriod(hz: Double): String {
        val ms = periodMillis(hz)
        return if (ms < 1000) "${ms.roundToInt()} ms" else String.format(Locale.ROOT, "%.2f s", ms / 1000)
    }

    /**
     * 按实测的开关耗时估计闪光灯能跟上的最高频率：一个周期要开、关各一次，每次调用都要在
     * 下一个边沿之前做完并留出余量。亮、灭两段里较短的那段至少是耗时的 2 倍：
     * `min(占空比, 1 − 占空比) × 周期 ≥ 2 × 耗时`，即 f ≤ min(占空比, 1 − 占空比) / (2 × 耗时)；再夹到 1–15 Hz。
     * 占空比 50% 时就是「周期 ≥ 4 × 耗时」；占空比小时亮灯时间短，上限跟着降，否则关灯的调用赶不上，
     * 实际亮的时间会被开关灯的耗时撑长，和显示的占空比不符。
     * 耗时用最近若干次的第 90 百分位，偶尔一次慢的不影响，持续慢就会降。
     *
     * @return 样本不够（少于 [MIN_SAMPLES]）时为 null。
     */
    fun flashCap(latenciesNanos: List<Long>, duty: Double = 0.5): Double? {
        if (latenciesNanos.size < MIN_SAMPLES) return null
        val sorted = latenciesNanos.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9).roundToInt()].coerceAtLeast(1L)
        val shorter = min(duty, 1 - duty).coerceIn(0.01, 0.5)
        val cap = shorter * 1e9 / (2.0 * p90)
        return floor(cap.coerceIn(1.0, FLASH_HARD_CAP_HZ) * GRID) / GRID
    }

    const val MIN_SAMPLES = 8

    /** 屏幕模式下可靠的上限：刷新率的一半（每个周期至少一帧亮、一帧暗）。 */
    fun screenCap(refreshHz: Double): Double = min(MAX_HZ, floor(refreshHz / 2 * GRID) / GRID)

    /** 一个周期里亮几帧：占空比 × 每周期帧数，至少 1 帧；周期够两帧时至少留 1 帧暗。 */
    fun screenOnFrames(hz: Double, duty: Double, refreshHz: Double): Int {
        val framesPerPeriod = refreshHz / hz
        var on = max(1, (duty * framesPerPeriod).roundToInt())
        val whole = floor(framesPerPeriod).toInt()
        if (whole >= 2) on = min(on, whole - 1)
        return on
    }

    /** 屏幕模式实际的占空比（亮的帧数 × 帧时长 / 周期），最多 1。 */
    fun screenDuty(hz: Double, duty: Double, refreshHz: Double): Double =
        min(1.0, screenOnFrames(hz, duty, refreshHz) * hz / refreshHz)
}

/**
 * 屏幕频闪的逐帧排程：每来一帧（垂直同步的时间戳）问一次这一帧亮还是暗。
 *
 * - 第 n 个周期从 `起点 + n × 周期` 开始；那之后的第一帧开始亮，连续亮 [onFrames] 帧。
 * - 周期序号由时间直接算出，不是一帧一帧累加，所以掉帧、长时间运行都不会漂移：
 *   每次闪光最多比理想时刻晚一帧。
 * - 两次闪光之间至少留一帧暗。频率不超过刷新率一半时这条从不起作用（[StrobeMath.screenOnFrames]
 *   已经留了暗帧）；超过一半时屏幕本来就做不到，宁可少闪几次，也不能连成一片常亮。
 */
internal class ScreenStrobeClock(hz: Double, private val onFrames: Int) {
    private val periodNanos = 1e9 / hz
    private var start = Long.MIN_VALUE
    private var lastPeriod = -1L
    private var remaining = 0
    private var pending = false
    private var lastOn = false

    /** 一共开始了几次闪光。 */
    var flashes = 0L
        private set

    fun isOn(frameTimeNanos: Long): Boolean {
        if (start == Long.MIN_VALUE) start = frameTimeNanos
        val n = floor((frameTimeNanos - start) / periodNanos).toLong()
        if (n != lastPeriod) {
            lastPeriod = n
            pending = true
        }
        val on = when {
            remaining > 0 -> {
                remaining--
                true
            }
            pending && !lastOn -> {
                pending = false
                remaining = onFrames - 1
                flashes++
                true
            }
            else -> false
        }
        lastOn = on
        return on
    }
}
