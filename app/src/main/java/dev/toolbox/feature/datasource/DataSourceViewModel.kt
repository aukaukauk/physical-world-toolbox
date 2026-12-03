package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Tool
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.stub.RawSensorUi
import dev.toolbox.feature.stub.toRawUi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold

data class DataSourceUiState(
    val source: DataSourceId,
    /** 本机是否有这个数据源。 */
    val present: Boolean,
    val info: SourceInfo?,
    /** 需要先拿到的权限（麦克风页）；不需要为 null。 */
    val permission: AppPermission?,
    val raw: RawSensorUi? = null,
    /** 三轴数据源的合成值。 */
    val magnitude: Float? = null,
    /** 麦克风占位：收到的帧数。 */
    val audioFrames: Int = 0,
    val tools: List<Tool> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class DataSourceViewModel(
    private val sourceId: DataSourceId,
    sources: DataSources,
    catalog: ToolCatalog,
) : ViewModel() {

    private val sensor = sources.sensor(sourceId)
    private val microphone = if (sourceId == DataSourceId.MICROPHONE) sources.microphone else null

    private val initial = DataSourceUiState(
        source = sourceId,
        present = sources.get(sourceId) != null,
        info = sources.get(sourceId)?.info,
        permission = if (sourceId == DataSourceId.MICROPHONE) AppPermission.MICROPHONE else null,
        tools = catalog.usingSource(sourceId),
    )

    /** 权限到位后由页面置 true；没有权限要求的数据源不看它。 */
    private val active = MutableStateFlow(false)

    fun setActive(value: Boolean) {
        active.value = value
    }

    val state: StateFlow<DataSourceUiState> = when {
        sensor != null -> sensor.readings.map {
            initial.copy(
                raw = it.toRawUi(sourceId),
                magnitude = if (sourceId.axes == 3) SensorMath.magnitude(it.values) else null,
            )
        }
        microphone != null -> active
            .flatMapLatest { if (it) microphone.readings else emptyFlow() }
            .runningFold(initial) { s, _ -> s.copy(audioFrames = s.audioFrames + 1) }
        else -> emptyFlow()
    }.stateInScreen(viewModelScope, initial)
}
