package dev.toolbox.feature.altitude

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 气压 ↔ 高度（国际标准大气的对流层公式）和这一页的读数格式。纯计算，不碰 Android，单元测试覆盖。
 *
 * h = T0 / L · (1 − (p / p0)^(R·L / (g·M)))，T0 = 288.15 K，L = 0.0065 K/m：
 * T0 / L = 44330.77 m，指数 0.190263（倒数 5.25588）。系统的 `SensorManager.getAltitude` 用的是同一个公式的近似常数
 * （44330、1 / 5.255），两者约差万分之一点五（1000 m 处 0.15 m，3000 m 处 0.4 m）。公式假设标准温度递减率，实际气温偏离 15 °C 时
 * 绝对高度会差几个百分点；只看相对变化（上下楼）时影响很小。非有限值、负数返回 null。
 */
object BaroMath {
    /** 标准大气的海平面气压。 */
    const val STANDARD_HPA = 1013.25

    /** 参考气压允许的范围（有记录的海平面气压大约在 870–1085 hPa）。 */
    const val QNH_MIN = 900.0
    const val QNH_MAX = 1100.0

    private const val SCALE_HEIGHT = 44330.77
    private const val EXPONENT = 0.190263

    /** 气压 [pressureHpa] 在参考海平面气压 [seaLevelHpa] 下对应的高度（米）。 */
    fun altitude(pressureHpa: Double, seaLevelHpa: Double = STANDARD_HPA): Double? {
        if (!pressureHpa.isFinite() || !seaLevelHpa.isFinite() || pressureHpa <= 0.0 || seaLevelHpa <= 0.0) return null
        return SCALE_HEIGHT * (1.0 - (pressureHpa / seaLevelHpa).pow(EXPONENT))
    }

    /** 反过来：已知此处高度 [altitudeMeters] 和气压，求海平面参考气压（按已知海拔、GNSS 海拔校准时用）。 */
    fun seaLevelPressure(pressureHpa: Double, altitudeMeters: Double): Double? {
        if (!pressureHpa.isFinite() || !altitudeMeters.isFinite() || pressureHpa <= 0.0) return null
        val ratio = 1.0 - altitudeMeters / SCALE_HEIGHT
        if (ratio <= 0.0) return null
        return pressureHpa * ratio.pow(-1.0 / EXPONENT)
    }

    /** 参考气压是否在允许范围内。 */
    fun isPlausibleQnh(hpa: Double): Boolean = hpa.isFinite() && hpa in QNH_MIN..QNH_MAX

    /**
     * 步进器加一格：先对齐到 0.1 hPa 的格子再走一格（标准大气 1013.25 → 1013.3，不是 1013.35），夹在允许范围内。
     */
    fun stepUp(hpa: Double): Double = ((floor(hpa * 10 + GRID_EPS) + 1) / 10).coerceIn(QNH_MIN, QNH_MAX)

    /** 步进器减一格（1013.25 → 1013.2）。 */
    fun stepDown(hpa: Double): Double = ((ceil(hpa * 10 - GRID_EPS) - 1) / 10).coerceIn(QNH_MIN, QNH_MAX)

    private const val GRID_EPS = 1e-6

    // ── 格式 ──

    /** 参考气压：在 0.1 hPa 格子上时一位小数（「1013.3」），否则两位（标准大气「1013.25」、校准算出的值）。 */
    fun formatQnh(hpa: Double): String {
        val tenths = hpa * 10
        val onGrid = abs(tenths - tenths.roundToInt()) < 1e-6
        return String.format(Locale.ROOT, if (onGrid) "%.1f" else "%.2f", hpa)
    }

    /** 气压读数：一位小数（设计稿「1013.2 hPa」）。 */
    fun formatPressure(hpa: Double): String? = if (hpa.isFinite()) String.format(Locale.ROOT, "%.1f", hpa) else null

    /** 高度：一位小数，负数用「−」，四舍五入成 0 时不带负号。 */
    fun formatAltitude(meters: Double): String? =
        if (meters.isFinite()) minus(String.format(Locale.ROOT, "%.1f", meters)) else null

    /** 带正负号的一位小数（「+0.3」「−1.2」「0.0」），相对起点的高度、垂直速度用。 */
    fun formatSigned(value: Double): String? {
        if (!value.isFinite()) return null
        val text = String.format(Locale.ROOT, "%.1f", value)
        return when {
            text.trimStart('-').all { it == '0' || it == '.' } -> text.trimStart('-')
            value > 0 -> "+$text"
            else -> minus(text)
        }
    }

    /** 楼层变化：「+2」「−1」「0」。 */
    fun formatFloors(floors: Int): String = when {
        floors > 0 -> "+$floors"
        floors < 0 -> "−${-floors}"
        else -> "0"
    }

    /** 把 ASCII 负号换成「−」；「-0.0」去掉负号。 */
    fun minus(text: String): String =
        if (text.startsWith('-') && text.drop(1).all { it == '0' || it == '.' }) text.drop(1) else text.replace('-', '−')
}
