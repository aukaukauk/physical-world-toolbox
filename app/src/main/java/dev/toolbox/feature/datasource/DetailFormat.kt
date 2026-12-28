package dev.toolbox.feature.datasource

import dev.toolbox.ui.components.ReadingUnits
import dev.toolbox.core.fixed
import dev.toolbox.core.source.HistorySpan
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 读数的小数位规则。
 *
 * @property decimals 固定保留几位；null 表示按数值自动取（见 [DetailFormat.smart]），给不知道精度的分量用。
 * @property extraDecimalBelowTen 绝对值小于 10 时多留一位（光线：暗处 0–10 lux 之间的变化也看得出来）。
 */
data class NumberStyle(val decimals: Int?, val extraDecimalBelowTen: Boolean = false)

/**
 * 数据源详情页的数字格式。纯函数，单元测试覆盖。
 *
 * 和 [SourceFormat] 的分工：[SourceFormat] 是首页列表用的（每种数据源一个固定精度），这里按 v2 详情页稿的精度
 * （气压两位、接近不留小数）和未知传感器的「自动」精度来。负号一律用 U+2212，四舍五入后为 0 的不带负号。
 */
object DetailFormat {

    /**
     * 按 [style] 格式化；非有限值返回 null（界面显示「—」）。
     * 大到 10⁷ 以上的（有的传感器用 −1e30 这类值表示「没有读数」）不按固定小数位展开成几十位，改用指数写法。
     */
    fun value(value: Float, style: NumberStyle): String? {
        if (!value.isFinite()) return null
        if (abs(value) >= EXPONENT_ABOVE) return smart(value)
        val d = style.decimals ?: return smart(value)
        val decimals = if (style.extraDecimalBelowTen && abs(value) < 10f) d + 1 else d
        return SourceFormat.number(value, decimals)
    }

    /** 带正负号的分量（「+0.21」「−9.80」「0.00」），主读数区右边的 X / Y / Z 用。 */
    fun signed(value: Float, style: NumberStyle): String? {
        val text = value(value, style) ?: return null
        val zero = text.none { it in '1'..'9' }
        return if (zero || text.startsWith(SourceFormat.MINUS)) text else "+$text"
    }

    /**
     * 不知道精度时的写法：整数不带小数点；其余保留 4 位有效数字、去掉末尾的 0；
     * 特别大（≥ 10⁷）或特别小（< 10⁻⁴）的用「1.23e−5」这种写法，格子里放得下。
     */
    fun smart(value: Float): String? {
        if (!value.isFinite()) return null
        if (value == 0f) return "0"
        val a = abs(value)
        if (a >= EXPONENT_ABOVE || a < EXPONENT_BELOW) return scientific(value)
        if (value == floor(value)) return withMinus(value.roundToLong().toString())
        fourDigits(value)?.let { return it }
        val text = BigDecimal(value.toString()).round(MathContext(4)).stripTrailingZeros().toPlainString()
        return withMinus(text).let { if (it.trimStart(SourceFormat.MINUS).all { c -> c == '0' || c == '.' }) "0" else it }
    }

    /**
     * [smart] 里 4 位有效数字的快写法，结果和 `BigDecimal` 的一个字不差：厂商私有的数组可能有几十个分量，每秒各写几十次。
     * 正好在「五入」边上的（`Float` 本身的误差大到分不清进不进）、太大太小的返回 null，照旧用 `BigDecimal`。
     */
    private fun fourDigits(value: Float): String? {
        val a = abs(value)
        val decimals = when {
            a >= 10_000f || a < 0.001f -> return null
            a >= 1_000f -> 0
            a >= 100f -> 1
            a >= 10f -> 2
            a >= 1f -> 3
            a >= 0.1f -> 4
            a >= 0.01f -> 5
            else -> 6
        }
        val scaled = a * 10.0.pow(decimals)
        if (abs(scaled - floor(scaled) - 0.5) < NEAR_HALF) return null
        val text = fixed(value, decimals)
        return withMinus(if (decimals == 0) text else text.trimEnd('0').trimEnd('.'))
    }

    /**
     * 键值格里的硬件参数（量程、分辨率、功耗）：一般按 [SourceFormat.hardwareNumber] 写成普通小数；
     * 特别小（< 10⁻⁴，例如旋转矢量的分辨率 5.96e−8）的用指数写法，大字号下也不会从数字中间折行。
     * 大数照常写全（计步器量程「1000000000」，普通人读得懂），只有到 10¹⁰ 以上的异常值才用指数写法。
     */
    fun hardware(value: Float): String {
        val a = abs(value)
        val extreme = value.isFinite() && a > 0f && (a < EXPONENT_BELOW || a >= HARDWARE_EXPONENT_ABOVE)
        return if (extreme) scientific(value) else SourceFormat.hardwareNumber(value)
    }

    private fun scientific(value: Float): String {
        val exp = floor(log10(abs(value.toDouble()))).toInt()
        var mantissa = value / 10.0.pow(exp)
        var e = exp
        // 舍入后可能变成 10.00
        if (abs(SourceFormat.number(mantissa.toFloat(), 2).trimStart(SourceFormat.MINUS).toFloat()) >= 10f) {
            mantissa /= 10.0
            e += 1
        }
        return SourceFormat.number(mantissa.toFloat(), 2) + "e" + withMinus(e.toString())
    }

    /** 实际采样率：10 Hz 以上取整，以下留一位（「50」「4.5」）。 */
    fun rate(hz: Float): String? {
        if (!hz.isFinite() || hz <= 0f) return null
        return if (hz >= 10f) hz.roundToLong().toString() else SourceFormat.number(hz, 1)
    }

    /**
     * 采样率该写多少，已经取到 [rate] 写得出的那一位；写不出时为 null。
     *
     * 实测值正好在两个数中间时（62.5 Hz），直接取整会在「62」和「63」之间一秒跳几十次。
     * 所以离现在写着的 [shown] 不到大半格就不改。
     */
    fun steadyRate(hz: Float?, shown: Float?): Float? {
        val text = hz?.let(::rate) ?: return null
        val grid = if (hz >= 10f) 1f else 0.1f
        return if (shown != null && abs(hz - shown) < grid * 0.75f) shown else text.toFloat()
    }

    /**
     * 图表上按住的那一刻是多久以前。看 10 秒时留一位小数（「3.8 秒前」），看得更长时取整（「42 秒前」「3 分 20 秒前」）；
     * 就是最新那一点时写 [now]。
     *
     * @param seconds 「%1$s 秒前」。
     * @param minutes 「%1$d 分 %2$d 秒前」。
     */
    fun ago(millis: Long, span: HistorySpan, now: String, seconds: String, minutes: String): String {
        val whole = (millis + 500) / 1000
        return when {
            span == HistorySpan.TEN_SECONDS && millis < 50 -> now
            span == HistorySpan.TEN_SECONDS -> String.format(Locale.ROOT, seconds, SourceFormat.number(millis / 1000f, 1))
            whole == 0L -> now
            whole < 60 -> String.format(Locale.ROOT, seconds, whole.toString())
            else -> String.format(Locale.ROOT, minutes, whole / 60, whole % 60)
        }
    }

    /**
     * 角度的「°」紧跟数字写（「360°」）；摄氏度「°C」和其他单位照常和数字之间空一格。
     * 和主读数区（`HeroReading`）用同一条规则。
     */
    fun unitHugsNumber(unit: String): Boolean = ReadingUnits.attachesToNumber(unit)

    private fun withMinus(text: String): String =
        if (text.startsWith("-")) SourceFormat.MINUS + text.substring(1) else text

    /** 绝对值到这么大就用指数写法。 */
    private const val EXPONENT_ABOVE = 1e7f

    /** 绝对值小于这个（且不是 0）就用指数写法。 */
    private const val EXPONENT_BELOW = 1e-4f

    /** 硬件参数到这么大才用指数写法：计步器量程常见 10⁹，照常写全。 */
    private const val HARDWARE_EXPONENT_ABOVE = 1e10f

    /** 4 位有效数字以后，`Float` 自己的误差最多到 0.0006；离 0.5 比它多一点就不会进错。 */
    private const val NEAR_HALF = 1e-3
}
