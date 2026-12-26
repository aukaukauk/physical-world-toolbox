package dev.toolbox.feature.celllog

import dev.toolbox.core.measure.GeoMath
import dev.toolbox.core.measure.GeoPoint
import dev.toolbox.core.measure.LocalPoint
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/** 足迹图看多大范围。 */
internal enum class MapScope {
    /** 以当前位置为中心、边长 2 × [CellLogGeo.NEARBY_RADIUS_M] 的方框。 */
    NEARBY,

    /** 包住全部的点。 */
    ALL,
}

/** 足迹图上的一个点：以原点为准的东、北坐标（米）。[highlight] 的画成空心圆（选中的、现在连着的）。 */
internal data class MapDot(val key: String, val at: LocalPoint, val highlight: Boolean)

/**
 * 足迹图的取景：图按 [WIDTH] × [HEIGHT] 个设计单位画（实际画时整体缩放），四周留 [MARGIN]。
 *
 * @property metersPerUnit 一个设计单位代表多少米。
 * @property gridStep 网格间距（米），网格线对齐原点。
 */
internal data class CellLogViewport(
    val centerEast: Double,
    val centerNorth: Double,
    val metersPerUnit: Double,
    val gridStep: Double,
) {
    companion object {
        const val WIDTH = 306.0
        const val HEIGHT = 260.0
        const val MARGIN = 24.0

        /** 横向大约画几格。 */
        private const val GRID_CELLS = 5

        /** 把东西向 [minE]..[maxE]、南北向 [minN]..[maxN] 等比例放进图里；跨度不到 [minSpan] 时按它算。 */
        fun fit(minE: Double, maxE: Double, minN: Double, maxN: Double, minSpan: Double): CellLogViewport {
            val spanE = maxOf(maxE - minE, minSpan)
            val spanN = maxOf(maxN - minN, minSpan)
            val metersPerUnit = maxOf(spanE / (WIDTH - 2 * MARGIN), spanN / (HEIGHT - 2 * MARGIN))
            return CellLogViewport(
                centerEast = (minE + maxE) / 2,
                centerNorth = (minN + maxN) / 2,
                metersPerUnit = metersPerUnit,
                gridStep = CellLogGeo.gridStep(WIDTH * metersPerUnit, GRID_CELLS),
            )
        }
    }
}

/**
 * 一张足迹图要画的东西。
 *
 * @property here 当前位置；没有为 null。
 * @property located 带位置的小区一共几个（「附近」时可能比 [dots] 多）。
 */
internal data class CellLogMap(
    val dots: List<MapDot>,
    val here: LocalPoint?,
    val viewport: CellLogViewport,
    val located: Int,
) {
    companion object {
        val EMPTY = CellLogMap(
            dots = emptyList(),
            here = null,
            viewport = CellLogViewport.fit(0.0, 0.0, 0.0, 0.0, CellLogGeo.MIN_SPAN_M),
            located = 0,
        )
    }
}

/**
 * 足迹图的几何（纯函数，有单元测试）。点用 [GeoMath.toLocal] 投到原点处的切平面上，原点取当前位置
 * （没有时取第一个点）。跨省的范围投影误差大，只是示意。
 */
internal object CellLogGeo {

    /** 「附近」的半径：方框半边长。 */
    const val NEARBY_RADIUS_M = 5_000.0

    /** 「全部」跨度不到这么大时按它画，免得一两个点被放大成满屏。 */
    const val MIN_SPAN_M = 2_000.0

    /** 一个小区在图上画在哪：它信号最强的那个点（信号一样时取最近的）；没有点为 null。 */
    fun representative(points: List<CellPoint>): CellPoint? =
        points.maxWithOrNull(compareBy<CellPoint> { it.dbm ?: Int.MIN_VALUE }.thenBy { it.timeMillis })

    /**
     * 网格间距：把 [spanMeters] 大致分成 [targetCells] 格，取 1、2、5 × 10ⁿ 米里不小于平均格宽的最小值，
     * 这样图上写的数字总是整的。
     */
    fun gridStep(spanMeters: Double, targetCells: Int): Double {
        require(spanMeters > 0 && targetCells > 0) { "跨度和格数要大于 0" }
        val raw = spanMeters / targetCells
        val magnitude = 10.0.pow(floor(log10(raw)))
        return listOf(1.0, 2.0, 5.0, 10.0).map { it * magnitude }.first { it >= raw * (1 - 1e-9) }
    }

    /** 网格间距「500 m」「2 km」。跨度不小于 [MIN_SPAN_M]，间距总是整米、整公里。 */
    fun gridStepText(meters: Double): String =
        if (meters >= 1000) "${(meters / 1000).roundToLong()} km" else "${meters.roundToLong()} m"

    /**
     * 取景。
     *
     * @param places 每个小区（键）的代表位置。
     * @param here 当前位置；[MapScope.NEARBY] 要它，没有时按 [MapScope.ALL] 画。
     * @param highlight 画成空心圆的键。
     */
    fun frame(places: List<Pair<String, GeoPoint>>, here: GeoPoint?, scope: MapScope, highlight: Set<String>): CellLogMap {
        val origin = here ?: places.firstOrNull()?.second ?: return CellLogMap.EMPTY
        val local = places.map { (key, p) -> MapDot(key, GeoMath.toLocal(origin, p), key in highlight) }
        val hereLocal = here?.let { LocalPoint(0.0, 0.0) }
        if (scope == MapScope.NEARBY && here != null) {
            val r = NEARBY_RADIUS_M
            val inside = local.filter { abs(it.at.east) <= r && abs(it.at.north) <= r }
            return CellLogMap(inside, hereLocal, CellLogViewport.fit(-r, r, -r, r, MIN_SPAN_M), places.size)
        }
        val xs = local.map { it.at.east }.ifEmpty { listOf(0.0) }
        val ys = local.map { it.at.north }.ifEmpty { listOf(0.0) }
        val viewport = CellLogViewport.fit(xs.min(), xs.max(), ys.min(), ys.max(), MIN_SPAN_M)
        return CellLogMap(local, hereLocal, viewport, places.size)
    }
}
