package dev.toolbox.feature.home

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Direction
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.feature.datasource.SourceFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 首页顶部的两个标签。 */
enum class HomeTab { TOOLS, SOURCES }

/**
 * 「常用 · 实时读数」的三格，顺序即显示顺序。
 * 原型中间一格是声级计；v0.0.1 换成指南针，首页不能触发任何权限申请（见任务书「和原型不同的地方」）。
 */
enum class LiveTile(val tool: ToolId) {
    LIGHT(ToolId.LIGHT_METER),
    LEVEL(ToolId.LEVEL),
    COMPASS(ToolId.COMPASS),
    ;

    companion object {
        /**
         * 本机能显示哪几格。没有对应传感器的格不出现：
         * 测光表要光线；水平仪要重力（没有时退回加速度计，和水平仪工具一样）；指南针要旋转向量。
         */
        fun available(sources: Set<DataSourceId>): List<LiveTile> = buildList {
            if (DataSourceId.LIGHT in sources) add(LIGHT)
            if (levelSource(sources) != null) add(LEVEL)
            if (DataSourceId.ROTATION_VECTOR in sources) add(COMPASS)
        }

        /** 水平仪格读哪个传感器。 */
        fun levelSource(sources: Set<DataSourceId>): DataSourceId? = when {
            DataSourceId.GRAVITY in sources -> DataSourceId.GRAVITY
            DataSourceId.ACCELEROMETER in sources -> DataSourceId.ACCELEROMETER
            else -> null
        }
    }
}

/** 首页的一个分类色块。副标题从目录算出来，不写死。 */
data class CategoryTileUi(
    val category: Category,
    val toolCount: Int,
    /** 这个分类里有「发出」类工具，副标题写「测 / 发」。 */
    val hasEmit: Boolean,
) {
    companion object {
        fun all(catalog: ToolCatalog): List<CategoryTileUi> = Category.entries.map { category ->
            val tools = catalog.inCategory(category)
            CategoryTileUi(
                category = category,
                toolCount = tools.size,
                hasEmit = tools.any { Direction.EMIT in it.directions },
            )
        }
    }
}

/** 首页的结构：哪个标签、哪几格常用读数、哪些色块、哪些数据源。读数另放在 [HomeLive]。 */
data class HomeUiState(
    val tab: HomeTab = HomeTab.TOOLS,
    val liveTiles: List<LiveTile> = emptyList(),
    val categories: List<CategoryTileUi> = emptyList(),
    val sources: List<DataSourceId> = emptyList(),
)

/**
 * 首页的实时读数，已经降到每秒几次。和 [HomeUiState] 分开，读数变化时只有用到它的几格重组。
 * 值为 null 表示还没有读数。
 */
data class HomeLive(
    val lux: Float? = null,
    val tiltDegrees: Float? = null,
    val headingDegrees: Float? = null,
    /** 「数据源」标签下每个数据源的主读数。麦克风永远不在这里：首页不开麦克风。 */
    val sources: Map<DataSourceId, Float> = emptyMap(),
)

/** 首页读数的文字格式。纯函数，单元测试覆盖。 */
object HomeFormat {

    /** 照度：原型测光表的写法，1 万以上写成「12.3k」，以下取整。 */
    fun lux(value: Float): String =
        if (value >= 10_000f) SourceFormat.number(value / 1000f, 1) + "k" else value.roundToInt().toString()

    /**
     * 倾角：一位小数加度号。取整方式和水平仪的读数一样（先乘 10 四舍五入），
     * 同一个倾角在首页和水平仪上显示同样的数字。
     */
    fun tilt(degrees: Float): String =
        String.format(Locale.ROOT, "%.1f°", abs((degrees * 10f).roundToInt()) / 10f)

    /** 方向角：取整，360° 写成 0°。和指南针页的写法一致。 */
    fun heading(degrees: Float): String = "${AngleMath.normalize(degrees).roundToInt() % 360}°"

    /** 八方位名称。北 = 0，顺时针每 45° 一格；每格以方位为中心，±22.5°。和指南针页共用 [HeadingMath.octant]。 */
    @StringRes
    fun compassPoint(degrees: Float): Int = COMPASS_POINTS[HeadingMath.octant(degrees)]

    private val COMPASS_POINTS = intArrayOf(
        R.string.home_point_n,
        R.string.home_point_ne,
        R.string.home_point_e,
        R.string.home_point_se,
        R.string.home_point_s,
        R.string.home_point_sw,
        R.string.home_point_w,
        R.string.home_point_nw,
    )
}
