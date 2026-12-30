package dev.toolbox.feature.search

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.search.SearchEntry
import dev.toolbox.core.search.SearchIndex
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.category.ToolCardStatus
import dev.toolbox.feature.category.ToolCardUi
import java.util.IdentityHashMap

/**
 * 搜索结果点开去哪。由 `catalogSearchEntries` 的条目 id 还原：工具是 `tool:<ToolId>`，数据源是 `source:<DataSourceId>`。
 */
sealed interface SearchTarget {
    val category: Category

    data class Tool(val id: ToolId) : SearchTarget {
        override val category: Category get() = ToolCatalog[id].category
    }

    data class Source(val id: DataSourceId) : SearchTarget {
        override val category: Category get() = id.category
    }

    companion object {
        const val TOOL_PREFIX = "tool:"
        const val SOURCE_PREFIX = "source:"

        /** 认不出的 id（前缀不对、枚举里没有这个名字）返回 null，这样的条目不显示。 */
        fun parse(id: String): SearchTarget? = when {
            id.startsWith(TOOL_PREFIX) -> {
                val name = id.substring(TOOL_PREFIX.length)
                ToolId.entries.firstOrNull { it.name == name }?.let(::Tool)
            }
            id.startsWith(SOURCE_PREFIX) -> {
                val name = id.substring(SOURCE_PREFIX.length)
                DataSourceId.entries.firstOrNull { it.name == name }?.let(::Source)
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
        }
    }
}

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
    }
}

/**
 * 建好的索引加上每个条目的跳转目标和状态。构建有成本（拼音表、每个条目的读音），放在后台线程建一次、反复查。
 */
class SearchCatalog(entries: List<SearchEntry>, hardware: HardwareInventory, preferences: AppPreferences = AppPreferences()) {
    // 命中别名或说明时不需要高亮，同一条结果可直接复用。按索引传回的条目本身查找，
    // 不用把关键词列表逐个算进哈希，相同 id 的不同标题也不会串在一起。
    private val rows = IdentityHashMap<SearchEntry, SearchResultUi>(entries.size)
    private val index = SearchIndex(entries.filter { entry ->
        val target = SearchTarget.parse(entry.id) ?: return@filter false
        if ((target as? SearchTarget.Tool)?.id in preferences.hiddenTools) return@filter false
        val status = SearchResultStatus.of(target, hardware)
        if (!preferences.showUnsupported && status.missingHardware) return@filter false
        rows[entry] = SearchResultUi(
            id = entry.id,
            target = target,
            title = entry.title,
            subtitle = entry.subtitle?.takeIf { it.isNotBlank() },
            highlights = emptyList(),
            status = status,
        )
        true
    })

    /** 全部命中的条目，按相关度排好。条目一共几十个，不截断。 */
    fun search(query: String): List<SearchResultUi> = index.search(query, limit = Int.MAX_VALUE).map { hit ->
        val row = rows.getValue(hit.entry)
        if (hit.titleHighlights.isEmpty()) row else row.copy(highlights = hit.titleHighlights)
    }
}
