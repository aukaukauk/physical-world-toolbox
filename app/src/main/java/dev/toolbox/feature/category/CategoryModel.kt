package dev.toolbox.feature.category

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Direction
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.HardwareInventory

/** 工具卡的三种样子。 */
enum class ToolCardStatus {
    /** 已实现、本机支持：深色卡片，可点。 */
    READY,

    /** 还没实现：变淡，标「待做」，不可点。 */
    TODO,

    /** 本机硬件不满足：变淡，标「本机不支持」，不可点。优先于 [TODO]。 */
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
 * 一栏工具共同的权限情况，显示在栏标题旁边。
 * 只有整栏一致时才有：都不需要权限，或都需要同一组权限。
 */
sealed interface GroupPermissionNote {
    data object None : GroupPermissionNote
    data class Requires(val permissions: List<AppPermission>) : GroupPermissionNote
}

/** 分类页的一栏：测量或发出。 */
data class ToolGroupUi(
    val direction: Direction,
    val permissionNote: GroupPermissionNote?,
    val cards: List<ToolCardUi>,
)

data class CategoryUiState(
    val category: Category,
    val toolCount: Int,
    /** 分「测量 / 发出」两栏的分类，头部写「X 个测量，Y 个发出」。 */
    val directionCounts: Pair<Int, Int>?,
    val groups: List<ToolGroupUi>,
)

/**
 * 从工具目录和硬件检测结果生成分类页的全部内容。纯函数，单元测试覆盖。
 */
fun buildCategoryUiState(
    category: Category,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
): CategoryUiState {
    val columns = catalog.columns(category)
    val groups = columns.map { (direction, tools) ->
        ToolGroupUi(
            direction = direction,
            permissionNote = groupPermissionNote(tools),
            cards = tools.map { ToolCardUi.of(it, hardware) },
        )
    }
    val counts = if (category.hasEmitColumn) {
        val measure = columns.firstOrNull { it.first == Direction.MEASURE }?.second?.size ?: 0
        val emit = columns.firstOrNull { it.first == Direction.EMIT }?.second?.size ?: 0
        measure to emit
    } else {
        null
    }
    return CategoryUiState(
        category = category,
        toolCount = catalog.inCategory(category).size,
        directionCounts = counts,
        groups = groups,
    )
}

/**
 * 一栏工具的权限是否一致。可选权限（例如指南针的真北）也算「需要权限」的一种，
 * 所以带可选权限的栏不算一致，不写标签。
 */
fun groupPermissionNote(tools: List<Tool>): GroupPermissionNote? {
    if (tools.isEmpty()) return null
    if (tools.any { it.optionalPermissions.isNotEmpty() }) return null
    val first = tools.first().permissions
    if (tools.any { it.permissions != first }) return null
    return if (first.isEmpty()) {
        GroupPermissionNote.None
    } else {
        GroupPermissionNote.Requires(first.sortedBy { it.ordinal })
    }
}
