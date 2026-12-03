package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.DataSourceId
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlin.math.abs

/**
 * 数据层读数的文字格式。首页「数据源」一栏和数据源详情页共用，纯函数，单元测试覆盖。
 *
 * 负号用 U+2212「−」，和原型一致；四舍五入后为 0 的值不带负号。
 */
object SourceFormat {

    /** 正式的负号。 */
    const val MINUS = '−'

    /** 每个数据源读数保留几位小数。光线另有规则，见 [format]。 */
    fun decimals(id: DataSourceId): Int = when (id) {
        DataSourceId.ACCELEROMETER,
        DataSourceId.LINEAR_ACCELERATION,
        DataSourceId.GRAVITY,
        -> 2
        DataSourceId.GYROSCOPE,
        DataSourceId.ROTATION_VECTOR,
        -> 3
        DataSourceId.MAGNETIC_FIELD,
        DataSourceId.PRESSURE,
        DataSourceId.PROXIMITY,
        DataSourceId.MICROPHONE,
        -> 1
        DataSourceId.LIGHT -> 0
        else -> 2
    }

    /** 一个读数，按数据源的精度格式化。光线低于 10 lux 时多留一位小数，否则看不出变化。 */
    fun format(id: DataSourceId, value: Float): String {
        val d = if (id == DataSourceId.LIGHT && abs(value) < 10f) 1 else decimals(id)
        return number(value, d)
    }

    /** 固定小数位数，用正式负号，「−0.00」写成「0.00」。 */
    fun number(value: Float, decimals: Int): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", value)
        val isZero = text.all { it == '-' || it == '0' || it == '.' }
        return when {
            isZero -> text.removePrefix("-")
            text.startsWith("-") -> MINUS + text.substring(1)
            else -> text
        }
    }

    /**
     * 硬件参数（量程、分辨率）：保留 4 位有效数字，去掉末尾的 0，不用科学计数法。
     * 例如 39.2266 → 「39.23」，0.0011971008 → 「0.001197」，40000 → 「40000」。
     */
    fun hardwareNumber(value: Float): String =
        BigDecimal(value.toString())
            .round(MathContext(4))
            .stripTrailingZeros()
            .toPlainString()
            .let { if (it.startsWith("-")) MINUS + it.substring(1) else it }
}
