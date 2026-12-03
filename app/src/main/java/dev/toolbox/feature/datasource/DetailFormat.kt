package dev.toolbox.feature.datasource

import dev.toolbox.ui.components.ReadingUnits
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ceil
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
        val text = BigDecimal(value.toString()).round(MathContext(4)).stripTrailingZeros().toPlainString()
        return withMinus(text).let { if (it.trimStart(SourceFormat.MINUS).all { c -> c == '0' || c == '.' }) "0" else it }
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
     * 纵轴两端的数字（图例「纵轴 −4 到 12」）。两端一起定小数位：大约分四格时一格的大小要看得出来，
     * 所以 −4 到 12 不带小数，1012.5 到 1014 留一位，−0.0005 到 0.0005 留四位；去掉末尾的 0，
     * 浮点误差留下的「−0」写成 0。特别大（≥ 10⁷）或两端都特别小（< 10⁻⁴）的用指数写法。
     */
    fun axisEnds(lo: Float, hi: Float): Pair<String, String> {
        val big = maxOf(abs(lo), abs(hi))
        if (!lo.isFinite() || !hi.isFinite()) return (smart(lo) ?: "") to (smart(hi) ?: "")
        if (big >= EXPONENT_ABOVE || (big > 0f && big < EXPONENT_BELOW)) {
            return (smart(lo) ?: "") to (smart(hi) ?: "")
        }
        val quarter = (hi - lo) / 4f
        val decimals = if (quarter > 0f) ceil(-log10(quarter.toDouble())).toInt().coerceIn(0, MAX_AXIS_DECIMALS) else 2
        return axisNumber(lo, decimals) to axisNumber(hi, decimals)
    }

    private fun axisNumber(value: Float, decimals: Int): String {
        val text = BigDecimal(value.toDouble()).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        return withMinus(text).let { if (it.trimStart(SourceFormat.MINUS).all { c -> c == '0' || c == '.' }) "0" else it }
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

    private const val MAX_AXIS_DECIMALS = 4
}
