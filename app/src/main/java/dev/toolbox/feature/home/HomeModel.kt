package dev.toolbox.feature.home

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.feature.datasource.SourceFormat
import java.util.Locale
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

    /** 标题下面那一整行搜索入口只在「工具」「数据源」两个页签显示；「记录」页签的搜索是标题右边、设置左边的圆按钮。 */
    val showsSearchBar: Boolean get() = this != RECORDS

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
 * 首页三格常用读数，顺序即显示顺序。分类页的深色实时卡也用它。
 * 新稿中间一格是声级计；这里保持照度计 / 水平仪 / 指南针：首页不为一张卡片打开麦克风（产品负责人已同意）。
 * 三个都不需要权限。
 */
enum class LiveTile(val tool: ToolId) {
    LIGHT(ToolId.LIGHT_METER),
    LEVEL(ToolId.LEVEL),
    COMPASS(ToolId.COMPASS),
    ;

    companion object {
        /**
         * 本机能显示哪几格。没有对应传感器的格不出现：
         * 照度计要光线；水平仪要重力（没有时退回加速度计，和水平仪工具一样）；指南针要旋转向量。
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

/** 首页的一个分类色块。副标题「N 个工具」，N 从目录算出来，不写死。 */
data class CategoryTileUi(val category: Category, val toolCount: Int) {
    companion object {
        /**
         * @param showUnsupported 本机缺硬件的工具算不算进去（设置里的开关）。不算时个数和点进分类页看到的卡片数一致。
         */
        fun all(catalog: ToolCatalog, hardware: HardwareInventory, showUnsupported: Boolean): List<CategoryTileUi> =
            Category.entries.map { category ->
                CategoryTileUi(category, catalog.inCategory(category).count { showUnsupported || hardware.supports(it) })
            }
    }
}

/**
 * 首页分类色块的一行：两块并排，或者一块横跨两列（[wide]，矮一档的横排版式）。
 * 纯数据，单元测试锁住排法。
 */
data class CategoryRowUi(val tiles: List<CategoryTileUi>, val wide: Boolean) {
    companion object {
        /** 设备本体单独一行横跨两列放在最后，其余按枚举顺序两个一行，所以倒数第二个分类落在网格右下角。 */
        fun of(tiles: List<CategoryTileUi>): List<CategoryRowUi> {
            val (wide, normal) = tiles.partition { it.category == Category.DEVICE }
            return normal.chunked(2).map { CategoryRowUi(it, wide = false) } +
                wide.map { CategoryRowUi(listOf(it), wide = true) }
        }
    }
}

/**
 * 「数据源」页签上半部分（新稿 DataList 的那几行）的一行。
 *
 * - [Kind.SENSOR]：传感器，页签可见时订阅，显示迷你曲线和主读数。
 * - [Kind.MICROPHONE]：麦克风。有权限时和传感器一样；没有权限时不订阅、不申请，读数显示「—」，点进去由数据源页处理权限。
 * - [Kind.WIFI]、[Kind.CELLULAR]：当前 Wi-Fi 连接的 RSSI、服务小区的主读数（dBm），不要权限；没连上、无服务时是「—」。
 * - [Kind.STATIC]：不订阅、只显示一个静态的数（厂商私有这一组：本机有几个，单位「个」），没有迷你曲线，可点。
 * - [Kind.GNSS_MEASUREMENTS]：GNSS 原始观测量，读数是每历元的观测量条数。和麦克风一样：有精确位置权限、
 *   系统定位开着时才订阅，否则「—」，首页从不申请。
 * - [Kind.PENDING]：这一轮不接的数据源（目录里 `pending`），只显示名称和「待做」，不可点、不订阅。
 *
 * @property count [Kind.STATIC] 的行显示的数；其余为 null。
 */
data class HomeSourceRow(val source: DataSourceId, val kind: Kind, val count: Int? = null) {
    enum class Kind { SENSOR, MICROPHONE, WIFI, CELLULAR, GNSS_MEASUREMENTS, STATIC, PENDING }

    val clickable: Boolean get() = kind != Kind.PENDING

    /** 首页要订阅、画迷你曲线的行。 */
    val live: Boolean get() = kind != Kind.STATIC && kind != Kind.PENDING

    companion object {
        /**
         * [homeSources] 是 `HardwareInventory.homeSources`（本机有的，按新稿顺序）；[vendorSensorCount] 是本机厂商私有传感器的个数。
         * 既不是传感器也不是麦克风、又没有标 pending 的（目录以后加的非传感器数据源）也按「待做」处理：首页没有办法读它。
         */
        fun of(homeSources: List<DataSourceId>, vendorSensorCount: Int = 0): List<HomeSourceRow> = homeSources.map { id ->
            when {
                id.pending -> HomeSourceRow(id, Kind.PENDING)
                id == DataSourceId.MICROPHONE -> HomeSourceRow(id, Kind.MICROPHONE)
                id == DataSourceId.WIFI -> HomeSourceRow(id, Kind.WIFI)
                id == DataSourceId.CELLULAR -> HomeSourceRow(id, Kind.CELLULAR)
                id == DataSourceId.GNSS_MEASUREMENTS -> HomeSourceRow(id, Kind.GNSS_MEASUREMENTS)
                id == DataSourceId.VENDOR_SENSORS -> HomeSourceRow(id, Kind.STATIC, count = vendorSensorCount)
                SensorTypes.typeOf(id) != null -> HomeSourceRow(id, Kind.SENSOR)
                else -> HomeSourceRow(id, Kind.PENDING)
            }
        }
    }
}

/**
 * 「数据源」页签下半部分「全部传感器 · N 个」：上面那组之外的全部系统传感器。只有静态信息，不订阅。
 *
 * @property total 清单里一共几项（和 `dumpsys sensorservice` 对得上，唤醒 / 非唤醒合并算一项），标题里的 N。
 * @property listedAbove 其中已经在上面那组里的个数，下面不再重复。
 * @property vendorCount 厂商私有的个数（全部清单里的）。
 * @property onChangeCount 只在变化时上报的个数（全部清单里的）。
 * @property entries 要列出的项，保持清单的顺序。
 */
data class SensorListUi(
    val total: Int,
    val listedAbove: Int,
    val vendorCount: Int,
    val onChangeCount: Int,
    val entries: List<SensorEntry>,
) {
    companion object {
        val EMPTY = SensorListUi(0, 0, 0, 0, emptyList())

        fun of(inventory: HardwareInventory, rows: List<HomeSourceRow>): SensorListUi {
            val above: Set<SourceKey> = rows.mapTo(HashSet()) { SourceKey.Builtin(it.source) }
            val (listed, rest) = inventory.sensors.partition { it.key in above }
            return SensorListUi(
                total = inventory.sensorCount,
                listedAbove = listed.size,
                vendorCount = inventory.vendorSensorCount,
                onChangeCount = inventory.onChangeSensorCount,
                entries = rest,
            )
        }
    }
}

/** 全部传感器列表里「类型」一栏写什么。 */
sealed interface SensorTypeText {
    /** 标准类型：中文名。 */
    data class Known(@StringRes val title: Int) : SensorTypeText

    /** 厂商私有或不认识的类型：系统给的字符串类型，原样显示。 */
    data class Raw(val text: String) : SensorTypeText

    /** 连字符串类型都没有：只能写类型编号。 */
    data class Number(val type: Int) : SensorTypeText

    companion object {
        fun of(entry: SensorEntry): SensorTypeText {
            entry.typeInfo?.let { return Known(it.title) }
            val raw = entry.stringType.trim()
            return if (raw.isNotEmpty()) Raw(raw) else Number(entry.type)
        }
    }
}

/** 首页的结构：哪个页签、哪几格常用读数、哪些色块、哪些数据源。读数另放在 [HomeLive]。 */
data class HomeUiState(
    val tab: HomeTab = HomeTab.TOOLS,
    val liveTiles: List<LiveTile> = emptyList(),
    val categories: List<CategoryTileUi> = emptyList(),
    val sourceRows: List<HomeSourceRow> = emptyList(),
    val sensors: SensorListUi = SensorListUi.EMPTY,
)

/**
 * 首页的实时读数，每帧最多更新一次。和 [HomeUiState] 分开，读数变化时只有用到它的几小块重组。
 * 值为 null 表示还没有读数。迷你曲线不靠它的更新节奏，由页面按固定时间从这里取值。
 *
 * @property sources 「数据源」页签上半部分每个数据源的主读数（麦克风是 dBFS）。
 */
data class HomeLive(
    val lux: Float? = null,
    val tiltDegrees: Float? = null,
    val headingDegrees: Float? = null,
    val sources: Map<DataSourceId, Float> = emptyMap(),
)

/** 首页读数的文字格式。纯函数，单元测试覆盖。分类页的深色实时卡也用它，两处显示同样的数字。 */
object HomeFormat {

    /** 照度：原型照度计的写法，1 万以上写成「12.3k」，以下取整。 */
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

    /** 一格常用读数的主数字（不带单位）。 */
    fun liveNumber(tile: LiveTile, value: Float): String = when (tile) {
        LiveTile.LIGHT -> lux(value)
        LiveTile.LEVEL -> tilt(value)
        LiveTile.COMPASS -> heading(value)
    }

    /**
     * 「数据源」页签一行的读数。麦克风按 dBFS 一位小数；Wi-Fi、蜂窝的 dBm 是整数；GNSS 原始观测量是条数，取整；
     * 其余按数据源页的精度（[SourceFormat]）。
     */
    fun source(id: DataSourceId, value: Float): String = when (id) {
        DataSourceId.WIFI, DataSourceId.CELLULAR -> SourceFormat.number(value, 0)
        DataSourceId.GNSS_MEASUREMENTS -> value.roundToInt().toString()
        else -> SourceFormat.format(id, value)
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
