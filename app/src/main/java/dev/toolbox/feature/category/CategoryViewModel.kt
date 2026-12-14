package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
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
 * 分类页。内容由目录、硬件和「缺硬件的工具显示不显示」这个设置决定；另有一个实时读数（深色卡），
 * 只在页面可见时订阅对应的传感器（[stateInScreen]），这个分类没有免权限的实时读数时什么也不订阅。
 * 读数按列表页的节奏：传感器约 15 Hz 订阅，每秒最多刷新 10 次（[LiveReadings] 已经合并好，见 `LIST_REFRESH_HZ`）。
 */
class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    sources: DataSources,
    showUnsupported: StateFlow<Boolean>,
) : ViewModel() {

    private val present = LiveReadings.present(sources)
    private val liveTiles = LiveTile.available(present)
    private val initial = buildCategoryUiState(category, catalog, sources.hardware, liveTiles, showUnsupported.value)

    /** 缺硬件的工具显示不显示在设置里改了，卡片跟着变；哪张卡显示实时读数不受它影响（缺硬件的本来就不会是实时卡）。 */
    val state: StateFlow<CategoryUiState> = showUnsupported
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
