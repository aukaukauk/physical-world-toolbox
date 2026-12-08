package dev.toolbox.feature.voice

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 嗓音音高的纯计算：接受范围、纵轴（线性）、两段参考范围、统计和格式化。单元测试覆盖。
 *
 * 两条参考带是成年人说话基频常被引用的两段范围（低的一段约 85–180 Hz，高的一段约 165–255 Hz），
 * 中间 165–180 Hz 重叠。界面上只画成纵轴旁边的两根竖条，不写它们代表谁。
 */
object VoiceMath {
    /** 认作说话基频的范围；之外的估计（口哨、尖叫、低频嗡声）不进曲线和统计。 */
    const val MIN_HZ = 60.0
    const val MAX_HZ = 400.0

    /** 纵轴的上下限（线性刻度）。取 50 和 300，网格线每 50 Hz 一条，把纵轴等分成五格。 */
    const val AXIS_LOW_HZ = 50.0
    const val AXIS_HIGH_HZ = 300.0

    /** 纵轴上画网格线并标数字的频率。 */
    val GRID_HZ = listOf(100, 150, 200, 250)

    const val LOW_BAND_FROM_HZ = 85.0
    const val LOW_BAND_TO_HZ = 180.0
    const val HIGH_BAND_FROM_HZ = 165.0
    const val HIGH_BAND_TO_HZ = 255.0

    /** 曲线显示最近多少秒。 */
    const val TRACE_SECONDS = 10.0

    /** 统计用最近多少秒的有声帧。 */
    const val STATS_SECONDS = 60.0

    /** 攒够这么多秒的有声帧才给统计值。 */
    const val MIN_STATS_SECONDS = 0.5

    /** 常用范围取有声帧的第几个百分位到第几个。 */
    const val RANGE_LOW_PERCENTILE = 0.1
    const val RANGE_HIGH_PERCENTILE = 0.9

    /** 频率在纵轴上的位置：0 在下限，1 在上限，超出的贴边。 */
    fun axisFraction(hz: Double): Float {
        if (hz <= AXIS_LOW_HZ) return 0f
        if (hz >= AXIS_HIGH_HZ) return 1f
        return ((hz - AXIS_LOW_HZ) / (AXIS_HIGH_HZ - AXIS_LOW_HZ)).toFloat()
    }

    /** 排好序的 [sorted] 的第 [p]（0..1）个百分位，相邻两个之间线性插值。 */
    fun percentile(sorted: DoubleArray, p: Double, size: Int = sorted.size): Double {
        require(size > 0)
        val position = p.coerceIn(0.0, 1.0) * (size - 1)
        val below = position.toInt()
        val above = minOf(below + 1, size - 1)
        val t = position - below
        return sorted[below] * (1 - t) + sorted[above] * t
    }

    fun formatHz(hz: Double): String = hz.roundToInt().toString()

    /** 「142–196」：两头都取整，中间是短横线（U+2013）。 */
    fun formatRange(lowHz: Double, highHz: Double): String =
        String.format(Locale.ROOT, "%d–%d", lowHz.roundToInt(), highHz.roundToInt())
}
