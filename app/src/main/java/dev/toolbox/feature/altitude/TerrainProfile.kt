package dev.toolbox.feature.altitude

/**
 * 把气压曲线画成一块地的剖面要用的几何：每个点在时间上的位置和高低。纯计算，单元测试覆盖。
 *
 * 高低有两种看法：海拔（按标准大气换算，和参考气压无关，校准时形状不跳）和气压。[TerrainRange] 是竖着看多大一段。
 */
class TerrainProfile(private val snapshot: TrendSnapshot) {
    val size: Int get() = snapshot.size
    val isEmpty: Boolean get() = snapshot.isEmpty

    /** 最后一个点的时间，毫秒。 */
    val lastMillis: Long get() = if (isEmpty) 0L else snapshot.times[size - 1]

    private val meters = FloatArray(size) { i ->
        snapshot.values[i].takeIf { it.isFinite() }?.let { BaroMath.altitude(it.toDouble()) }?.toFloat() ?: Float.NaN
    }

    fun millis(i: Int): Long = snapshot.times[i]

    /** 第 [i] 个点的高低；记录断开的地方是 NaN。 */
    fun value(i: Int, pressure: Boolean): Float = if (pressure) snapshot.values[i] else meters[i]

    /** 最近 [windowMillis] 里的高低范围，至少 [minSpan]，上下各留一点；没有数据时为 null。 */
    fun range(windowMillis: Long, pressure: Boolean, minSpan: Float): TerrainRange? {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (i in 0 until size) {
            if (millis(i) < lastMillis - windowMillis) continue
            val v = value(i, pressure)
            if (v.isNaN()) continue
            if (v < lo) lo = v
            if (v > hi) hi = v
        }
        if (lo > hi) return null
        return TerrainRange((lo + hi) / 2, maxOf(minSpan, (hi - lo) * MARGIN))
    }

    /** [millis] 这一刻的高低：前后两个点之间按时间插值，在两头之外取最近的点。没有数据时为 null。 */
    fun valueAt(millis: Long, pressure: Boolean): Float? {
        var before = -1
        for (i in size - 1 downTo 0) {
            if (value(i, pressure).isNaN()) continue
            if (millis(i) <= millis) {
                val a = value(i, pressure)
                if (before < 0) return a
                val b = value(before, pressure)
                return a + (b - a) * (millis - millis(i)) / (millis(before) - millis(i)).coerceAtLeast(1)
            }
            before = i
        }
        return if (before >= 0) value(before, pressure) else null
    }

    private companion object {
        const val MARGIN = 1.1f
    }
}

/** 竖着看的一段：中间是 [mid]，一共 [span]。 */
data class TerrainRange(val mid: Float, val span: Float) {
    /** [value] 在这一段里的位置，0 是最低，1 是最高。 */
    fun fraction(value: Float): Float = ((value - mid) / span + 0.5f).coerceIn(0f, 1f)
}
