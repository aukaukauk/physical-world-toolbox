package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * 分类页。内容由目录、硬件和设置里显示哪些工具决定，不订阅任何传感器。
 */
class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    sources: DataSources,
    preferences: StateFlow<AppPreferences>,
) : ViewModel() {

    private val initial = buildCategoryUiState(category, catalog, sources.hardware, preferences.value)

    /** 设置里显示哪些工具改了，卡片跟着变。 */
    val state: StateFlow<CategoryUiState> = preferences
        .map { buildCategoryUiState(category, catalog, sources.hardware, it) }
        .stateInScreen(viewModelScope, initial)
}
