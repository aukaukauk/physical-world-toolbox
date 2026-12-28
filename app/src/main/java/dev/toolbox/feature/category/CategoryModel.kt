package dev.toolbox.feature.category

import androidx.annotation.StringRes
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.CategoryHeader
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory

/** 工具卡的三种样子。 */
enum class ToolCardStatus {
    /** 已实现、本机支持：可点。 */
    READY,

    /** 还没实现：浅灰卡片，标「待做」，不可点。 */
    TODO,

    /** 本机硬件不满足：浅灰卡片，标「本机不支持」，不可点。优先于 [TODO]。 */
    UNSUPPORTED,
}

/** 分类页（以及数据源页「用到它的工具」）的一张工具卡。 */
data class ToolCardUi(val tool: Tool, val status: ToolCardStatus) {
    val clickable: Boolean get() = status == ToolCardStatus.READY

    companion object {
        fun of(tool: Tool, hardware: HardwareInventory) = ToolCardUi(
            tool = tool,
            status = when {
                !hardware.supports(tool) -> ToolCardStatus.UNSUPPORTED
                !tool.implemented -> ToolCardStatus.TODO
                else -> ToolCardStatus.READY
            },
        )
    }
}

/**
 * 分类页的一栏（目录的 `ToolCatalog.sections`）：标题、标题旁的标签（「需要麦克风权限」「不需要权限」）、工具卡。
 */
data class CategorySectionUi(
    @StringRes val title: Int,
    @StringRes val note: Int?,
    val cards: List<ToolCardUi>,
)

/** 「背后的数据源」里一个药丸。只有 [AVAILABLE] 的可点。 */
enum class SourcePillStatus {
    /** 本机有、这一轮接了：白底，可点，打开数据源页。 */
    AVAILABLE,

    /** 这一轮不接（目录里 `pending`）：灰的，不可点。 */
    PENDING,

    /** 本机没有这个硬件：灰的，不可点。优先于 [PENDING]。 */
    ABSENT,
}

data class SourcePillUi(val source: DataSourceId, val status: SourcePillStatus) {
    val clickable: Boolean get() = status == SourcePillStatus.AVAILABLE
}

/**
 * 分类页的全部内容。
 *
 * @property header 头部统计（「9 个工具 · 6 个测量，3 个发出」），在界面里用字符串资源拼成文字。
 */
data class CategoryUiState(
    val category: Category,
    val header: CategoryHeader,
    val sections: List<CategorySectionUi>,
    val sources: List<SourcePillUi>,
)

/**
 * 从工具目录和硬件检测结果生成分类页的全部内容。纯函数，单元测试覆盖。
 *
 * @param preferences 设置里显示哪些工具（本机缺硬件的默认不显示，用户还可以逐个关掉）。不显示的不在任何一栏里，
 *   空了的栏整栏去掉，头部的工具数只数显示出来的。本机没有的数据源跟着缺硬件的工具走。
 */
fun buildCategoryUiState(
    category: Category,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    preferences: AppPreferences = AppPreferences(),
): CategoryUiState {
    val allSections = catalog.sections(category)
    val counted = catalog.showsSectionCounts(category)
    val shown = allSections.map { section ->
        section to section.tools.map { catalog[it] }
            .filter { preferences.shows(it, hardware) }
            .map { ToolCardUi.of(it, hardware) }
    }.filter { (_, cards) -> cards.isNotEmpty() }
    val sections = shown.map { (section, cards) -> CategorySectionUi(section.title, section.note, cards) }
    val sources = catalog.sourcesBehind(category).map { id ->
        SourcePillUi(
            source = id,
            status = when {
                !hardware.has(id) -> SourcePillStatus.ABSENT
                id.pending -> SourcePillStatus.PENDING
                else -> SourcePillStatus.AVAILABLE
            },
        )
    }.filter { preferences.showUnsupported || it.status != SourcePillStatus.ABSENT }
    return CategoryUiState(
        category = category,
        header = CategoryHeader(
            total = sections.sumOf { it.cards.size },
            parts = if (counted) shown.map { (section, cards) -> CategoryHeader.Part(section.countLabel!!, cards.size) } else emptyList(),
        ),
        sections = sections,
        sources = sources,
    )
}
