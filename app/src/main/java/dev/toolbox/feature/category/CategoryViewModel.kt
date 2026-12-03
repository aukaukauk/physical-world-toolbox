package dev.toolbox.feature.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.home.LIVE_REFRESH_MILLIS
import dev.toolbox.feature.home.LiveReadings
import dev.toolbox.feature.home.LiveTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.sample

/**
 * 分类页。内容只由目录和硬件决定，进入页面时算一次；另有一个实时读数（深色卡），
 * 只在页面可见时订阅对应的传感器（[stateInScreen]），这个分类没有免权限的实时读数时什么也不订阅。
 */
@OptIn(FlowPreview::class)
class CategoryViewModel(
    category: Category,
    catalog: ToolCatalog,
    sources: DataSources,
) : ViewModel() {

    private val present = LiveReadings.present(sources)
    private val initial = buildCategoryUiState(category, catalog, sources.hardware, LiveTile.available(present))

    val state: StateFlow<CategoryUiState> = MutableStateFlow(initial).asStateFlow()

    /** 深色实时卡的读数；还没有读数或这个分类没有实时卡时为 null。 */
    val live: StateFlow<Float?> = (
        initial.liveTile
            ?.let { LiveReadings.of(it, sources, present).sample(LIVE_REFRESH_MILLIS) }
            ?: flowOf(null)
        )
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, null)
}
