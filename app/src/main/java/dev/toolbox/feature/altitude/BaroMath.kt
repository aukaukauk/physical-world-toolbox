package dev.toolbox.feature.altitude

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 气压 ↔ 高度（国际标准大气的对流层公式）和这一页的读数格式。纯计算，不碰 Android，单元测试覆盖。
 *
 * h = T0 / L · (1 − (p / p0)^(R·L / (g·M)))，T0 = 288.15 K，L = 0.0065 K/m：
 * T0 / L = 44330.77 m，指数 0.190263（倒数 5.25588）。系统的 `SensorManager.getAltitude` 用的是同一个公式的近似常数
 * （44330、1 / 5.255），两者约差万分之一点五（1000 m 处 0.15 m，3000 m 处 0.4 m）。公式假设标准温度递减率，实际气温偏离 15 °C 时
 * 绝对高度会差几个百分点；只看短时间内的变化时影响很小。非有限值、负数返回 null。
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

    /**
     * 水在气压 [pressureHpa] 下的沸点（°C），用 Antoine 方程反解；气压计的量程（300–1100 hPa，69–102 °C）内误差约 0.1 °C。
     * 只看实际气压，和参考气压无关。
     */
    fun boilingPoint(pressureHpa: Double): Double? {
        if (!pressureHpa.isFinite() || pressureHpa <= 0.0) return null
        return ANTOINE_B / (ANTOINE_A - log10(pressureHpa * MMHG_PER_HPA)) - ANTOINE_C
    }

    /**
     * 相对含氧量（%）：同样体积的空气里，氧气相当于标准海平面的百分之几。氧气在空气里的比例不随高度变，
     * 所以就是实际气压和标准大气压的比；气压比标准大气高时会超过 100。
     */
    fun relativeOxygen(pressureHpa: Double): Double? =
        if (pressureHpa.isFinite() && pressureHpa > 0.0) pressureHpa / STANDARD_HPA * 100 else null

    // 水在 1–100 °C 的 Antoine 常数（mmHg、°C、常用对数）
    private const val ANTOINE_A = 8.07131
    private const val ANTOINE_B = 1730.63
    private const val ANTOINE_C = 233.426
    private const val MMHG_PER_HPA = 760.0 / STANDARD_HPA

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

    /** 带正负号的一位小数（「+0.3」「−1.2」「0.0」），气压变化用。 */
    fun formatSigned(value: Double): String? {
        if (!value.isFinite()) return null
        val text = String.format(Locale.ROOT, "%.1f", value)
        return when {
            text.trimStart('-').all { it == '0' || it == '.' } -> text.trimStart('-')
            value > 0 -> "+$text"
            else -> minus(text)
        }
    }

    /** 沸点：一位小数。 */
    fun formatBoilingPoint(celsius: Double): String? = if (celsius.isFinite()) String.format(Locale.ROOT, "%.1f", celsius) else null

    /** 相对含氧量：整数。 */
    fun formatOxygen(percent: Double): String? = if (percent.isFinite()) String.format(Locale.ROOT, "%.0f", percent) else null

    /** 把 ASCII 负号换成「−」；「-0.0」去掉负号。 */
    fun minus(text: String): String =
        if (text.startsWith('-') && text.drop(1).all { it == '0' || it == '.' }) text.drop(1) else text.replace('-', '−')
}
