package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Direction
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 分类页的一张工具卡。 */
data class ToolCard(
    val tool: Tool,
    /** 本机硬件是否支持。 */
    val supported: Boolean,
) {
    /** 可点：已实现且本机支持。 */
    val enabled: Boolean get() = tool.implemented && supported
}

data class CategoryUiState(
    val category: Category,
    val toolCount: Int,
    val columns: List<Pair<Direction, List<ToolCard>>>,
)

class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {
    private val _state = MutableStateFlow(
        CategoryUiState(
            category = category,
            toolCount = catalog.inCategory(category).size,
            columns = catalog.columns(category).map { (direction, tools) ->
                direction to tools.map { ToolCard(it, hardware.supports(it)) }
            },
        ),
    )
    val state: StateFlow<CategoryUiState> = _state.asStateFlow()
}
