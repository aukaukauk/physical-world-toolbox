package dev.toolbox.core.source

import dev.toolbox.core.catalog.DataSourceId
import kotlin.math.sqrt

/** 数据层通用的小计算。纯函数，单元测试覆盖。 */
object SensorMath {

    /** 前三个分量的模（合成值）。不足三个分量的数组按缺的分量为 0 计算。 */
    fun magnitude(values: FloatArray): Float {
        var sum = 0.0
        for (i in 0 until minOf(3, values.size)) sum += values[i].toDouble() * values[i]
        return sqrt(sum).toFloat()
    }

    /**
     * 数据源的「主读数」：首页数据源一栏显示的那一个数。
     * 三轴数据源取合成值，单值数据源取第一个分量。不是数值型的数据源返回 null。
     */
    fun primaryValue(id: DataSourceId, values: FloatArray): Float? = when {
        values.isEmpty() -> null
        id.axes == 3 -> magnitude(values)
        id.axes == 1 -> values[0]
        else -> null
    }
}
