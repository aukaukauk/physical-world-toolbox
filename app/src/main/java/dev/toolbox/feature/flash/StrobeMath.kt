package dev.toolbox.feature.flash

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 频闪的纯计算：频率的取整和显示、转速换算、闪光灯上限估计、屏幕闪烁的逐帧排程。 */
internal object StrobeMath {

    const val MIN_HZ = 0.5
    const val MAX_HZ = 60.0
    const val DEFAULT_HZ = 12.0

    /** 一个周期里亮多久：一半。 */
    const val DUTY = 0.5

    /** 刻度拖到的频率落在 0.1 Hz 的格点上；直接输入的值（多半从转速换算来）可以不在格点上。 */
    private const val GRID = 10.0

    /** 闪光灯的硬上限：手电筒模式的开关要经过相机服务，一般只能到 15 Hz 左右。 */
    const val FLASH_HARD_CAP_HZ = 15.0

    /** 取到 0.1 Hz 的格点上。 */
    fun snap(hz: Double): Double = (hz * GRID).roundToLong() / GRID

    /** 「−」「+」走一步：0.1 Hz。不在格点上时先走到旁边的格点。 */
    fun step(hz: Double, up: Boolean): Double {
        val k = hz * GRID
        return (if (up) floor(k + 1e-6) + 1 else ceil(k - 1e-6) - 1) / GRID
    }

    /** 「12.0」「24.17」：在 0.1 格点上写一位小数，否则两位。 */
    fun format(hz: Double): String {
        val onGrid = kotlin.math.abs(hz * GRID - (hz * GRID).roundToLong()) < 1e-6
        return String.format(Locale.ROOT, if (onGrid) "%.1f" else "%.2f", hz)
    }

    fun rpm(hz: Double): Int = (hz * 60).roundToInt()

    /** 周期的文字：1 s 以下写毫秒（整数），以上写秒（两位小数）。 */
    fun formatPeriod(hz: Double): String {
        val ms = 1000 / hz
        return if (ms < 1000) "${ms.roundToInt()}\u00A0ms" else String.format(Locale.ROOT, "%.2f\u00A0s", ms / 1000)
    }

    /**
     * 按实测的开关耗时估计闪光灯能跟上的最高频率：一个周期要开、关各一次，每次调用都要在
     * 下一个边沿之前做完并留出余量，亮、灭各半个周期，至少是耗时的 2 倍，即周期 ≥ 4 × 耗时；再夹到 1–15 Hz。
     * 耗时用最近若干次的第 90 百分位，偶尔一次慢的不影响，持续慢就会降。
     *
     * @return 样本不够（少于 [MIN_SAMPLES]）时为 null。
     */
    fun flashCap(latenciesNanos: List<Long>): Double? {
        if (latenciesNanos.size < MIN_SAMPLES) return null
        val sorted = latenciesNanos.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9).roundToInt()].coerceAtLeast(1L)
        return floor((1e9 / (4.0 * p90)).coerceIn(1.0, FLASH_HARD_CAP_HZ) * GRID) / GRID
    }

    const val MIN_SAMPLES = 8

    /** 屏幕模式下可靠的上限：刷新率的一半（每个周期至少一帧亮、一帧暗）。 */
    fun screenCap(refreshHz: Double): Double = min(MAX_HZ, floor(refreshHz / 2 * GRID) / GRID)

    /** 一个周期里亮几帧：每周期帧数的一半，至少 1 帧；周期够两帧时至少留 1 帧暗。 */
    fun screenOnFrames(hz: Double, refreshHz: Double): Int {
        val framesPerPeriod = refreshHz / hz
        val on = max(1, (DUTY * framesPerPeriod).roundToInt())
        val whole = floor(framesPerPeriod).toInt()
        return if (whole >= 2) min(on, whole - 1) else on
    }
}

/**
 * 屏幕频闪的逐帧排程：每来一帧（垂直同步的时间戳）问一次这一帧亮还是暗。
 *
 * - 第 n 个周期从 `起点 + n × 周期` 开始；那之后的第一帧开始亮，连续亮 [onFrames] 帧（每次开始亮时现问：屏幕的刷新率会自己换档）。
 * - 周期序号由时间直接算出，不是一帧一帧累加，所以掉帧、长时间运行都不会漂移：
 *   每次闪光最多比理想时刻晚一帧。
 * - 两次闪光之间至少留一帧暗。频率不超过刷新率一半时这条从不起作用（[StrobeMath.screenOnFrames]
 *   已经留了暗帧）；超过一半时屏幕本来就做不到，宁可少闪几次，也不能连成一片常亮。
 */
internal class ScreenStrobeClock(hz: Double, private val onFrames: () -> Int) {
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
                remaining = onFrames() - 1
                flashes++
                true
            }
            else -> false
        }
        lastOn = on
        return on
    }
}
