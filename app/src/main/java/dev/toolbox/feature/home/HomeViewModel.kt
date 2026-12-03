package dev.toolbox.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample

data class CategoryTile(val category: Category, val toolCount: Int)

/** 首页数据源一栏的一行。[value] 为 null：还没有读数，或这个数据源在首页不显示实时读数（麦克风）。 */
data class SourceRow(val source: DataSourceId, val value: Float?)

data class HomeUiState(
    val categories: List<CategoryTile> = emptyList(),
    val sources: List<SourceRow> = emptyList(),
)

class HomeViewModel(catalog: ToolCatalog, sources: DataSources) : ViewModel() {

    private val tiles = Category.entries.map { CategoryTile(it, catalog.inCategory(it).size) }
    private val available = sources.available

    @OptIn(FlowPreview::class)
    private val liveValues: Flow<Map<DataSourceId, Float?>> = run {
        val flows = available.mapNotNull { id ->
            // 麦克风不在首页采集：点进去才开始
            val source = sources.sensor(id) ?: return@mapNotNull null
            source.readings
                .map<_, Pair<DataSourceId, Float?>> { id to SensorMath.primaryValue(id, it.values) }
                .onStart { emit(id to null) }
        }
        if (flows.isEmpty()) {
            flowOf(emptyMap())
        } else {
            // 十个传感器各 50 Hz，界面每 100 ms 刷一次就够
            combine(flows) { pairs -> pairs.toMap() }.sample(100)
        }
    }

    val state: StateFlow<HomeUiState> = liveValues
        .map { values -> HomeUiState(tiles, available.map { SourceRow(it, values[it]) }) }
        .stateInScreen(viewModelScope, HomeUiState(tiles, available.map { SourceRow(it, null) }))
}
