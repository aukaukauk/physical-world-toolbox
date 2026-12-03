package dev.toolbox.feature.datasource

import java.math.BigDecimal
import java.math.MathContext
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

    /** 按 [style] 格式化；非有限值返回 null（界面显示「—」）。 */
    fun value(value: Float, style: NumberStyle): String? {
        if (!value.isFinite()) return null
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
        if (a >= 1e7f || a < 1e-4f) return scientific(value)
        if (value == floor(value)) return withMinus(value.roundToLong().toString())
        val text = BigDecimal(value.toString()).round(MathContext(4)).stripTrailingZeros().toPlainString()
        return withMinus(text).let { if (it.trimStart(SourceFormat.MINUS).all { c -> c == '0' || c == '.' }) "0" else it }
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
     * 纵轴两端的数字（图例「纵轴 −4 到 12」）：最多两位小数，去掉末尾的 0。
     */
    fun axisEnd(value: Float): String {
        val text = BigDecimal(SourceFormat.number(value, 2).replace(SourceFormat.MINUS, '-'))
            .stripTrailingZeros()
            .toPlainString()
        return withMinus(text).let { if (it == "${SourceFormat.MINUS}0") "0" else it }
    }

    private fun withMinus(text: String): String =
        if (text.startsWith("-")) SourceFormat.MINUS + text.substring(1) else text
}
