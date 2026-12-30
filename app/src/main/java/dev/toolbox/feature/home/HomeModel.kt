package dev.toolbox.feature.home

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.fixed
import dev.toolbox.core.fixedUnits
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.datasource.SourceFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 首页的三个页签（新稿 HomeD）。顺序即底部导航的顺序。
 */
enum class HomeTab {
    TOOLS,
    SOURCES,
    RECORDS,
    ;

    /** 标题下面那一整行搜索入口只在「工具」页签显示；「数据源」「记录」的搜索是标题右边、设置左边的圆按钮。 */
    val showsSearchBar: Boolean get() = this == TOOLS

    /**
     * 按系统返回键时去哪个页签：不在「工具」时先回到「工具」；已经在「工具」时返回 null，交给系统（退出）。
     */
    fun backTarget(): HomeTab? = if (this == TOOLS) null else TOOLS

    companion object {
        /** 从保存的名字还原；认不出（旧版本、被截断）时回到「工具」。 */
        fun parse(name: String?): HomeTab = entries.firstOrNull { it.name == name } ?: TOOLS
    }
}

/**
 * 首页的一格能显示的读数。前三个是默认的三格，用户在设置里可以换成别的（[HomeTiles]）。
 *
 * 都不需要权限，也不费什么电：首页不为一格读数打开麦克风或定位（产品负责人已同意），所以没有分贝和速度。
 *
 * @property tool 点了打开的工具；磁场没有单独的工具，为 null，打开的是磁力计的数据源页。
 * @property label 这一格的名称。前三个沿用工具名。
 */
enum class LiveTile(val tool: ToolId?, @StringRes val label: Int) {
    LIGHT(ToolId.LIGHT_METER, R.string.tool_light_meter),
    LEVEL(ToolId.LEVEL, R.string.tool_level),
    COMPASS(ToolId.COMPASS, R.string.tool_compass),
    G_FORCE(ToolId.G_METER, R.string.home_tile_g_force),
    PRESSURE(ToolId.ALTITUDE_PRESSURE, R.string.home_tile_pressure),
    MAGNETIC(null, R.string.home_tile_magnetic),
    BATTERY_LEVEL(ToolId.BATTERY, R.string.home_tile_battery_level),
    BATTERY_TEMPERATURE(ToolId.BATTERY, R.string.home_tile_battery_temperature),
    ;

    companion object {
        /** 本机能显示哪几种，没有对应传感器的不出现。水平仪没有重力传感器时退回加速度计，和水平仪工具一样。 */
        fun available(sources: Set<DataSourceId>): List<LiveTile> = entries.filter { tile ->
            when (tile) {
                LIGHT -> DataSourceId.LIGHT in sources
                LEVEL -> levelSource(sources) != null
                COMPASS -> DataSourceId.ROTATION_VECTOR in sources
                G_FORCE -> DataSourceId.ACCELEROMETER in sources
                PRESSURE -> DataSourceId.PRESSURE in sources
                MAGNETIC -> DataSourceId.MAGNETIC_FIELD in sources
                BATTERY_LEVEL, BATTERY_TEMPERATURE -> DataSourceId.BATTERY in sources
            }
        }

        /** 水平仪格读哪个传感器。 */
        fun levelSource(sources: Set<DataSourceId>): DataSourceId? = when {
            DataSourceId.GRAVITY in sources -> DataSourceId.GRAVITY
            DataSourceId.ACCELEROMETER in sources -> DataSourceId.ACCELEROMETER
            else -> null
        }
    }
}

/** 首页三格各显示哪种读数。纯函数，单元测试覆盖。 */
object HomeTiles {
    const val COUNT = 3

    /**
     * 从设置里存的名称（`AppPreferences.homeTiles`）得到要显示的三格：认不出、本机没有、重复的去掉，
     * 空出来的位置按 [available] 的顺序补上。本机一共不到三种时就显示几种。
     */
    fun resolve(saved: List<String>, available: List<LiveTile>): List<LiveTile> {
        val chosen = saved.mapNotNull { name -> available.firstOrNull { it.name == name } }.distinct().take(COUNT)
        return chosen + (available - chosen.toSet()).take(COUNT - chosen.size)
    }

    /** 把第 [slot] 格换成 [tile]。它已经在另一格时两格对调，不会出现两格一样的。 */
    fun put(tiles: List<LiveTile>, slot: Int, tile: LiveTile): List<LiveTile> {
        if (slot !in tiles.indices) return tiles
        val from = tiles.indexOf(tile)
        return tiles.toMutableList().also {
            if (from >= 0) it[from] = tiles[slot]
            it[slot] = tile
        }
    }
}

/** 首页的一个分类色块。副标题「N 个工具」，N 从目录算出来，不写死。 */
data class CategoryTileUi(val category: Category, val toolCount: Int) {
    companion object {
        /**
         * 个数按设置里显示哪些工具来数，和点进分类页看到的卡片数一致。一个工具都不剩的分类不出色块。
         */
        fun all(catalog: ToolCatalog, hardware: HardwareInventory, preferences: AppPreferences = AppPreferences()): List<CategoryTileUi> =
            Category.entries
                .map { category -> CategoryTileUi(category, catalog.inCategory(category).count { preferences.shows(it, hardware) }) }
                .filter { it.toolCount > 0 }
    }
}

/**
 * 首页分类色块的一行：两块并排，或者一块横跨两列（[wide]，矮一档的横排版式）。
 * 纯数据，单元测试锁住排法。
 */
data class CategoryRowUi(val tiles: List<CategoryTileUi>, val wide: Boolean) {
    companion object {
        /** 设备本体单独一行横跨两列放在最后，其余按枚举顺序两个一行。有分类整个隐藏掉、剩下单个时，落单的那块也横跨两列。 */
        fun of(tiles: List<CategoryTileUi>): List<CategoryRowUi> {
            val (wide, normal) = tiles.partition { it.category == Category.DEVICE }
            return normal.chunked(2).map { CategoryRowUi(it, wide = it.size == 1) } +
                wide.map { CategoryRowUi(listOf(it), wide = true) }
        }
    }
}

/** 首页的结构：哪个页签、哪几格常用读数、哪些色块、哪些数据源。读数另放在 [HomeLive]。 */
data class HomeUiState(
    val tab: HomeTab = HomeTab.TOOLS,
    val liveTiles: List<LiveTile> = emptyList(),
    val categories: List<CategoryTileUi> = emptyList(),
    val sources: HomeSourcesUi = HomeSourcesUi(),
)

/**
 * 首页的实时读数，每秒最多更新 10 次。和 [HomeUiState] 分开，读数变化时只有写数字、画仪表的那几处跟着动。
 *
 * @property tiles 「工具」页签三格常用读数，还没有读数的不在里面。
 * @property sources 「数据源」页签各格的原始数组（麦克风是 dBFS，Wi-Fi、蜂窝是 dBm），还没有读数的不在里面。
 */
data class HomeLive(
    val tiles: Map<LiveTile, Float> = emptyMap(),
    val sources: Map<SourceKey, FloatArray> = emptyMap(),
)

/** 首页读数的文字格式。纯函数，单元测试覆盖。设置里挑读数的那一页也用它，两处显示同样的数字。 */
object HomeFormat {

    /** 照度：原型照度计的写法，1 万以上写成「12.3k」，以下取整。 */
    fun lux(value: Float): String =
        if (value >= 10_000f) SourceFormat.number(value / 1000f, 1) + "k" else value.roundToInt().toString()

    /**
     * 倾角：一位小数加度号。取整方式和水平仪的读数一样（先乘 10 四舍五入），
     * 同一个倾角在首页和水平仪上显示同样的数字。
     */
    fun tilt(degrees: Float): String =
        "${fixed(tiltTenths(degrees) / 10f, 1)}°"

    private fun tiltTenths(degrees: Float) = abs((degrees * 10f).roundToInt())

    /** 方向角：取整，360° 写成 0°。和指南针页的写法一致。 */
    fun heading(degrees: Float): String = "${wholeDegrees(degrees)}°"

    private fun wholeDegrees(degrees: Float) = AngleMath.normalize(degrees).roundToInt() % 360

    /** 一格常用读数的主数字（不带单位）。 */
    fun liveNumber(tile: LiveTile, value: Float): String = when (tile) {
        LiveTile.LIGHT -> lux(value)
        LiveTile.LEVEL -> tilt(value)
        LiveTile.COMPASS -> heading(value)
        LiveTile.G_FORCE -> SourceFormat.number(value, 2)
        LiveTile.PRESSURE, LiveTile.MAGNETIC, LiveTile.BATTERY_LEVEL -> SourceFormat.number(value, 0)
        LiveTile.BATTERY_TEMPERATURE -> SourceFormat.number(value, 1)
    }

    /**
     * 数字下面那一行：单位，或者（水平仪、指南针）这个角度是什么。指南针有读数 [value] 时写方位「西南」。
     */
    @StringRes
    fun liveCaption(tile: LiveTile, value: Float?): Int = when (tile) {
        LiveTile.LIGHT -> R.string.unit_lux
        LiveTile.LEVEL -> R.string.home_tile_level_caption
        LiveTile.COMPASS -> if (value != null) compassPoint(value) else R.string.home_tile_compass_caption
        LiveTile.G_FORCE -> R.string.home_tile_g_force_unit
        LiveTile.PRESSURE -> R.string.unit_hpa
        LiveTile.MAGNETIC -> R.string.unit_micro_tesla
        LiveTile.BATTERY_LEVEL -> R.string.unit_percent
        LiveTile.BATTERY_TEMPERATURE -> R.string.unit_celsius
    }

    /** 两个读数写出来是不是一个样：数字和下面那一行都不变。 */
    fun looksSame(tile: LiveTile, a: Float, b: Float): Boolean = when (tile) {
        LiveTile.LIGHT -> when {
            a >= 10_000f && b >= 10_000f -> sameNumber(a / 1000f, b / 1000f, 1)
            a >= 10_000f || b >= 10_000f -> false
            else -> a.roundToInt() == b.roundToInt()
        }
        LiveTile.LEVEL -> if (abs(a) <= 180f && abs(b) <= 180f) tiltTenths(a) == tiltTenths(b) else tilt(a) == tilt(b)
        LiveTile.COMPASS -> wholeDegrees(a) == wholeDegrees(b) && compassPoint(a) == compassPoint(b)
        LiveTile.G_FORCE -> sameNumber(a, b, 2)
        LiveTile.PRESSURE, LiveTile.MAGNETIC, LiveTile.BATTERY_LEVEL -> sameNumber(a, b, 0)
        LiveTile.BATTERY_TEMPERATURE -> sameNumber(a, b, 1)
    }

    // 用和实际显示相同的舍入单位比较。沿用 SourceFormat 的零不带负号约定。
    private fun sameNumber(a: Float, b: Float, decimals: Int): Boolean {
        val x = fixedUnits(a.toDouble(), decimals)
        val y = fixedUnits(b.toDouble(), decimals)
        if (x < 0 || y < 0) return SourceFormat.number(a, decimals) == SourceFormat.number(b, decimals)
        return x == y && (x == 0 || (a < 0f) == (b < 0f))
    }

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
