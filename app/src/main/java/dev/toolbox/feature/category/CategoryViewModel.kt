package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.home.LiveReadings
import dev.toolbox.feature.home.LiveTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * 分类页。内容由目录、硬件和设置里显示哪些工具决定；另有一个实时读数（深色卡），
 * 只在页面可见时订阅对应的传感器（[stateInScreen]），这个分类没有免权限的实时读数时什么也不订阅。
 * 读数按列表页的节奏：传感器约 15 Hz 订阅，每秒最多刷新 10 次（[LiveReadings] 已经合并好，见 `LIST_REFRESH_HZ`）。
 */
class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    sources: DataSources,
    preferences: StateFlow<AppPreferences>,
) : ViewModel() {

    private val present = LiveReadings.present(sources)
    private val liveTiles = LiveTile.available(present)
    private val initial = buildCategoryUiState(category, catalog, sources.hardware, liveTiles, preferences.value)

    /** 设置里显示哪些工具改了，卡片跟着变。读数订阅的是进页面时的那张实时卡：改设置要先离开这一页，回来时会重新建。 */
    val state: StateFlow<CategoryUiState> = preferences
        .map { buildCategoryUiState(category, catalog, sources.hardware, liveTiles, it) }
        .stateInScreen(viewModelScope, initial)

    /** 深色实时卡的读数；还没有读数或这个分类没有实时卡时为 null。 */
    val live: StateFlow<Float?> = (
        initial.liveTile
            ?.let { LiveReadings.of(it, sources, present) }
            ?: flowOf(null)
        )
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, null)
}
