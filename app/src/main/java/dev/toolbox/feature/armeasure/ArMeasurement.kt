package dev.toolbox.feature.armeasure

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 三种量法（设计稿的分段切换）。 */
enum class MeasureMode {
    /** 点连成折线，每段的长度和总长。 */
    DISTANCE,

    /** 每段两端的高度差（世界坐标 Y 轴和重力对齐）。 */
    HEIGHT,

    /** 点围成多边形的面积和周长。 */
    AREA,
}

/** 读数的单位。文字在 strings_armeasure.xml 里。 */
enum class MeasureUnit { M, CM, M2, CM2 }

/** 格式化好的读数：数字（「1.42」）+ 单位。 */
data class MeasureText(val number: String, val unit: MeasureUnit)

/** 一次量出来的数：主读数（取景框上方的大字）和概括（读数卡）。都是米或平方米，没有时为 null。 */
data class MeasureResult(val headline: Float?, val summary: Float?)

/** 长度、高度差、面积的计算。纯函数，点的列表按放置顺序。 */
object Measure {

    /** 相邻两点的距离。 */
    fun segmentLengths(points: List<Vec3>): List<Float> = points.zipWithNext { a, b -> a.distanceTo(b) }

    /** 折线总长。 */
    fun totalLength(points: List<Vec3>): Float = segmentLengths(points).sum()

    /** 两点的高度差（绝对值）。 */
    fun heightDifference(a: Vec3, b: Vec3): Float = abs(a.y - b.y)

    /** 所有点里最高和最低之差。 */
    fun heightSpan(points: List<Vec3>): Float =
        if (points.size < 2) 0f else points.maxOf { it.y } - points.minOf { it.y }

    /**
     * 多边形面积（Newell 法：各边叉积之和的一半的模）。点按顺序首尾相连，任意朝向的平面多边形都对；
     * 点不在同一平面时，得到的是投影到「最贴合的平面」上的面积。少于 3 个点为 0。
     */
    fun polygonArea(points: List<Vec3>): Float {
        if (points.size < 3) return 0f
        var sum = Vec3(0f, 0f, 0f)
        // 以第一个点为原点，减小大坐标下的舍入误差
        val o = points[0]
        for (i in points.indices) {
            val a = points[i] - o
            val b = points[(i + 1) % points.size] - o
            sum += a cross b
        }
        return sum.length() / 2f
    }

    /** 闭合周长（最后一点连回第一点）。少于 3 个点时为折线长。 */
    fun perimeter(points: List<Vec3>): Float =
        if (points.size < 3) totalLength(points) else totalLength(points) + points.last().distanceTo(points.first())

    /** 一段在当前量法下标的数：距离、面积模式是长度，高度模式是高度差。 */
    fun segmentValue(mode: MeasureMode, a: Vec3, b: Vec3): Float =
        if (mode == MeasureMode.HEIGHT) heightDifference(a, b) else a.distanceTo(b)

    /**
     * 主读数和概括。[live] 是准星此刻对准的点（还没放下），有时参与计算，让人看到「放在这里会是多少」：
     * - 距离：主读数是最后一点到准星（没有准星命中时是最后一段）；概括是已放下的各段总长。
     * - 高度：主读数是最后一点到准星的高度差（没有命中时是最后一段）；概括是已放下的点里最高和最低之差。
     * - 面积：放下的点加上准星围成的面积（至少 3 个点）；概括是闭合周长。
     */
    fun result(mode: MeasureMode, points: List<Vec3>, live: Vec3?): MeasureResult {
        val last = points.lastOrNull()
        return when (mode) {
            MeasureMode.DISTANCE -> MeasureResult(
                headline = when {
                    last != null && live != null -> last.distanceTo(live)
                    points.size >= 2 -> points[points.size - 2].distanceTo(last!!)
                    else -> null
                },
                summary = if (points.size >= 2) totalLength(points) else null,
            )
            MeasureMode.HEIGHT -> MeasureResult(
                headline = when {
                    last != null && live != null -> heightDifference(last, live)
                    points.size >= 2 -> heightDifference(points[points.size - 2], last!!)
                    else -> null
                },
                summary = if (points.size >= 2) heightSpan(points) else null,
            )
            MeasureMode.AREA -> {
                val vertices = if (live != null) points + live else points
                MeasureResult(
                    headline = if (vertices.size >= 3) polygonArea(vertices) else null,
                    summary = if (vertices.size >= 3) perimeter(vertices) else null,
                )
            }
        }
    }
}

/** 读数格式：小于 1 m 用厘米（一位小数），否则米（两位小数）；面积小于 0.1 m² 用平方厘米。小数点是「.」。 */
object MeasureFormat {

    fun length(meters: Float?): MeasureText? {
        if (meters == null || !meters.isFinite() || meters < 0f) return null
        val tenthsOfCm = (meters * 1000.0).roundToLong()
        if (tenthsOfCm < 1000) return MeasureText(decimal(tenthsOfCm / 10.0, 1), MeasureUnit.CM)
        return MeasureText(decimal(meters.toDouble(), 2), MeasureUnit.M)
    }

    fun area(squareMeters: Float?): MeasureText? {
        if (squareMeters == null || !squareMeters.isFinite() || squareMeters < 0f) return null
        val cm2 = (squareMeters * 10_000.0).roundToInt()
        if (cm2 < 1000) return MeasureText(cm2.toString(), MeasureUnit.CM2)
        return MeasureText(decimal(squareMeters.toDouble(), 2), MeasureUnit.M2)
    }

    /** 按量法选：面积模式的主读数是面积，其余都是长度。 */
    fun headline(mode: MeasureMode, value: Float?): MeasureText? =
        if (mode == MeasureMode.AREA) area(value) else length(value)

    private fun decimal(v: Double, digits: Int): String = String.format(Locale.ROOT, "%.${digits}f", v)
}
