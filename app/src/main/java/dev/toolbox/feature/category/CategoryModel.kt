package dev.toolbox.feature.category

import androidx.annotation.StringRes
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory

/** 工具卡的两种样子（数据源页「用到它的工具」也用）。 */
enum class ToolCardStatus {
    /** 本机支持：可点。 */
    READY,

    /** 本机硬件不满足：浅灰卡片，标「本机不支持」，不可点。 */
    UNSUPPORTED,
}

/** 分类页（以及数据源页「用到它的工具」）的一张工具卡。 */
data class ToolCardUi(val tool: Tool, val status: ToolCardStatus) {
    val clickable: Boolean get() = status == ToolCardStatus.READY

    companion object {
        fun of(tool: Tool, hardware: HardwareInventory) = ToolCardUi(
            tool = tool,
            status = if (hardware.supports(tool)) ToolCardStatus.READY else ToolCardStatus.UNSUPPORTED,
        )
    }
}

/** 分类页的一栏（目录的 `ToolCatalog.sections`）：标题、工具卡。 */
data class CategorySectionUi(@StringRes val title: Int, val cards: List<ToolCardUi>)

/** 「背后的数据源」里一个药丸。只有 [AVAILABLE] 的可点。 */
enum class SourcePillStatus {
    /** 本机有：白底，可点，打开数据源页。 */
    AVAILABLE,

    /** 本机没有这个硬件：灰的，不可点。 */
    ABSENT,
}

data class SourcePillUi(val source: DataSourceId, val status: SourcePillStatus) {
    val clickable: Boolean get() = status == SourcePillStatus.AVAILABLE
}

/** 分类页的全部内容。 */
data class CategoryUiState(
    val category: Category,
    val sections: List<CategorySectionUi>,
    val sources: List<SourcePillUi>,
)

/**
 * 从工具目录和硬件检测结果生成分类页的全部内容。纯函数，单元测试覆盖。
 *
 * @param preferences 设置里显示哪些工具（本机缺硬件的默认不显示，用户还可以逐个关掉）。不显示的不在任何一栏里，
 *   空了的栏整栏去掉。本机没有的数据源跟着缺硬件的工具走。
 */
fun buildCategoryUiState(
    category: Category,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    preferences: AppPreferences = AppPreferences(),
): CategoryUiState {
    val sections = catalog.sections(category).mapNotNull { section ->
        val cards = section.tools.map { catalog[it] }
            .filter { preferences.shows(it, hardware) }
            .map { ToolCardUi.of(it, hardware) }
        if (cards.isEmpty()) null else CategorySectionUi(section.title, cards)
    }
    val sources = catalog.sourcesBehind(category).map { id ->
        SourcePillUi(
            source = id,
            status = if (hardware.has(id)) SourcePillStatus.AVAILABLE else SourcePillStatus.ABSENT,
        )
    }.filter { preferences.showUnsupported || it.status != SourcePillStatus.ABSENT }
    return CategoryUiState(
        category = category,
        sections = sections,
        sources = sources,
    )
}
