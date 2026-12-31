package dev.toolbox.feature.search

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.AppLanguage
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.search.SearchEntry
import dev.toolbox.core.search.SearchIndex
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorListing
import dev.toolbox.feature.category.ToolCardStatus
import dev.toolbox.feature.category.ToolCardUi
import dev.toolbox.feature.datasource.shortSensorName

/**
 * 搜索结果点开去哪。由 `catalogSearchEntries` 的条目 id 还原：工具是 `tool:<ToolId>`，数据源是 `source:<DataSourceId>`，
 * 其余的传感器是 `sensor:<键>`（[sensorSearchEntries]）。
 */
sealed interface SearchTarget {
    val category: Category

    data class Tool(val id: ToolId) : SearchTarget {
        override val category: Category get() = ToolCatalog[id].category
    }

    data class Source(val id: DataSourceId) : SearchTarget {
        override val category: Category get() = id.category
    }

    /** 本机的一个传感器，不是 [DataSourceId] 里的那些：第二个实例、未校准的、触发类的、厂商私有的。 */
    data class Sensor(val entry: SensorEntry) : SearchTarget {
        override val category: Category get() = entry.category
    }

    companion object {
        const val TOOL_PREFIX = "tool:"
        const val SOURCE_PREFIX = "source:"
        const val SENSOR_PREFIX = "sensor:"

        /**
         * 认不出的 id（前缀不对、枚举里没有这个名字、[sensors] 里没有这个键）返回 null，这样的条目不显示。
         *
         * @param sensors 本机的传感器清单（[HardwareInventory.sensors]）。
         */
        fun parse(id: String, sensors: List<SensorEntry> = emptyList()): SearchTarget? = when {
            id.startsWith(TOOL_PREFIX) -> {
                val name = id.substring(TOOL_PREFIX.length)
                ToolId.entries.firstOrNull { it.name == name }?.let(::Tool)
            }
            id.startsWith(SOURCE_PREFIX) -> {
                val name = id.substring(SOURCE_PREFIX.length)
                DataSourceId.entries.firstOrNull { it.name == name }?.let(::Source)
            }
            id.startsWith(SENSOR_PREFIX) -> {
                val key = id.substring(SENSOR_PREFIX.length)
                sensors.firstOrNull { it.key.encode() == key }?.let(::Sensor)
            }
            else -> null
        }
    }
}

/**
 * 一条结果能不能点。判断和分类页一样：工具卡用 [ToolCardUi.of]（本机不支持优先于待做），
 * 数据源和「背后的数据源」药丸一样（本机没有优先于待做）。
 */
enum class SearchResultStatus(@StringRes val label: Int?) {
    READY(null),

    /** 工具还没做完（目录里 `implemented = false`）：`openTool` 什么也不做，所以不可点。 */
    TODO(R.string.search_status_todo),

    /** 本机硬件不满足工具的要求。 */
    UNSUPPORTED(R.string.search_status_unsupported),

    /** 数据源这一轮不接（`DataSourceId.pending`）。 */
    PENDING(R.string.search_status_pending),

    /** 本机没有这个数据源的硬件。 */
    ABSENT(R.string.search_status_absent),
    ;

    val clickable: Boolean get() = this == READY

    /** 本机没有它要的硬件。 */
    val missingHardware: Boolean get() = this == UNSUPPORTED || this == ABSENT

    companion object {
        fun of(target: SearchTarget, hardware: HardwareInventory): SearchResultStatus = when (target) {
            is SearchTarget.Tool -> when (ToolCardUi.of(ToolCatalog[target.id], hardware).status) {
                ToolCardStatus.READY -> READY
                ToolCardStatus.TODO -> TODO
                ToolCardStatus.UNSUPPORTED -> UNSUPPORTED
            }
            is SearchTarget.Source -> when {
                !hardware.has(target.id) -> ABSENT
                target.id.pending -> PENDING
                else -> READY
            }
            is SearchTarget.Sensor -> READY
        }
    }
}

/**
 * 在目录的条目（`catalogSearchEntries`）后面接上本机的传感器：按型号、厂商、字符串类型、类型编号都能搜到。
 *
 * - 目录里已经有的（加速度计这些的默认实例）不另加一条，只把型号、厂商补进它的别名，说明里写上型号。
 * - 其余的一个一条，名称和「数据源」页签上的一样；触发类的（显著运动、手势）、厂商私有的那边不单列，只有这里找得到。
 */
fun List<SearchEntry>.withSensors(sensors: List<SensorEntry>, strings: (Int) -> String): List<SearchEntry> {
    val (builtin, others) = sensors.partition { it.dataSource != null }
    val models = builtin.associateBy { SearchTarget.SOURCE_PREFIX + it.dataSource!!.name }
    val known = map { entry ->
        val sensor = models[entry.id] ?: return@map entry
        entry.copy(subtitle = subtitleOf(entry.subtitle, sensor.model), keywords = entry.keywords + sensor.searchWords)
    }
    return known + others.map { sensor ->
        val title = sensor.typeInfo?.title?.let(strings)
        SearchEntry(
            id = SearchTarget.SENSOR_PREFIX + sensor.key.encode(),
            title = title ?: shortSensorName(sensor.name, sensor.stringType),
            subtitle = subtitleOf(strings(sensor.category.title), if (title != null) sensor.model else sensor.vendor),
            keywords = sensor.searchWords,
        )
    }
}

/** 型号，去掉唤醒字样；没写型号的用厂商。 */
private val SensorEntry.model: String get() = SensorListing.baseName(name).ifBlank { vendor }

private val SensorEntry.searchWords: List<String>
    get() = listOf(name, vendor, stringType, type.toString()).filter { it.isNotBlank() }

private fun subtitleOf(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(" · ")

/**
 * 一条搜索结果。
 *
 * @property highlights 标题里命中的字（UTF-16 下标，闭区间），界面用 [titleSegments] 切成分段。
 */
data class SearchResultUi(
    val id: String,
    val target: SearchTarget,
    val title: String,
    val subtitle: String?,
    val highlights: List<IntRange>,
    val status: SearchResultStatus,
) {
    val category: Category get() = target.category
}

enum class SearchPhase {
    /** 搜索词是空的：显示示例和分类入口。 */
    IDLE,

    /** 索引还没建好（刚进页面、进程恢复后），结果马上就到。 */
    SEARCHING,
    RESULTS,
    NO_RESULTS,
}

/** @property query 这份结果对应的搜索词（原样，不去空格）。 */
data class SearchUiState(
    val query: String = "",
    val phase: SearchPhase = SearchPhase.IDLE,
    val results: List<SearchResultUi> = emptyList(),
)

/** 标题的一段：要不要高亮。 */
data class TitleSegment(val text: String, val highlighted: Boolean)

/**
 * 把标题按高亮区间切成连续的分段，拼起来就是原标题。纯函数，单元测试覆盖。
 *
 * - 区间是闭区间，可以重叠、乱序；空区间（`first > last`）忽略；越界的部分截掉，整段越界的忽略。
 * - 不把代理对（emoji 等）切成两半：一半命中就整个字高亮。
 * - 相邻的高亮区间合成一段。
 */
fun titleSegments(title: String, highlights: List<IntRange>): List<TitleSegment> {
    if (title.isEmpty()) return emptyList()
    val marked = BooleanArray(title.length)
    for (range in highlights) {
        val start = range.first.coerceAtLeast(0)
        val end = range.last.coerceAtMost(title.lastIndex)
        for (i in start..end) marked[i] = true
    }
    for (i in 0 until title.lastIndex) {
        if (title[i].isHighSurrogate() && title[i + 1].isLowSurrogate() && (marked[i] || marked[i + 1])) {
            marked[i] = true
            marked[i + 1] = true
        }
    }
    val segments = ArrayList<TitleSegment>()
    var runStart = 0
    for (i in 1..title.length) {
        if (i == title.length || marked[i] != marked[runStart]) {
            segments += TitleSegment(title.substring(runStart, i), marked[runStart])
            runStart = i
        }
    }
    return segments
}

/** 空输入时的「搜索示例」：搜索词和它是哪一种写法。点了把 [query] 填进输入框。 */
data class SearchExample(@StringRes val query: Int, @StringRes val kind: Int) {
    companion object {
        val all = listOf(
            SearchExample(R.string.search_example_chinese, R.string.search_example_chinese_kind),
            SearchExample(R.string.search_example_pinyin, R.string.search_example_pinyin_kind),
            SearchExample(R.string.search_example_initials, R.string.search_example_initials_kind),
            SearchExample(R.string.search_example_english, R.string.search_example_english_kind),
        )

        /** 现在的语言下摆出来的几个。英文界面不举拼音的例子。 */
        val shown: List<SearchExample> get() = if (AppLanguage.english) listOf(all.first(), all.last()) else all
    }
}

/**
 * 建好的索引加上每个条目的跳转目标和状态。构建有成本（拼音表、每个条目的读音），放在后台线程建一次、反复查。
 */
class SearchCatalog(entries: List<SearchEntry>, hardware: HardwareInventory, preferences: AppPreferences = AppPreferences()) {
    // 和分类页一致：用户关掉的工具搜不到；本机缺硬件的工具和数据源默认搜不到，设置里打开以后才进索引
    private val targets: Map<String, Pair<SearchTarget, SearchResultStatus>> =
        entries.mapNotNull { entry ->
            SearchTarget.parse(entry.id, hardware.sensors)?.let { entry.id to (it to SearchResultStatus.of(it, hardware)) }
        }.filter { (_, target) ->
            val hidden = (target.first as? SearchTarget.Tool)?.id in preferences.hiddenTools
            !hidden && (preferences.showUnsupported || !target.second.missingHardware)
        }.toMap()

    // 认不出 id 的条目不进索引
    private val known = entries.filter { it.id in targets }
    private val index = SearchIndex(known)

    /** 全部命中的条目，按相关度排好。条目一共一百来个，不截断。 */
    fun search(query: String): List<SearchResultUi> = index.search(query, limit = known.size).mapNotNull { hit ->
        val (target, status) = targets[hit.entry.id] ?: return@mapNotNull null
        SearchResultUi(
            id = hit.entry.id,
            target = target,
            title = hit.entry.title,
            subtitle = hit.entry.subtitle?.takeIf { it.isNotBlank() },
            highlights = hit.titleHighlights,
            status = status,
        )
    }
}
