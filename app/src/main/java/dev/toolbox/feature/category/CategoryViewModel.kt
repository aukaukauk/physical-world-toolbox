package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 分类页的内容只由目录和硬件决定，进入页面时算一次，之后不变。 */
class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {
    val state: StateFlow<CategoryUiState> =
        MutableStateFlow(buildCategoryUiState(category, catalog, hardware)).asStateFlow()
}
