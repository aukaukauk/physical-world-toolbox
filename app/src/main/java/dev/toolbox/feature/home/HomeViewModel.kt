package dev.toolbox.feature.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.AudioLevelMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * 首页。页签存在 [SavedStateHandle] 里：从工具页返回、进程被回收后恢复，都回到离开时的页签。
 *
 * 只订阅当前页签用得到的数据源：「工具」只开三格常用读数的传感器；「数据源」开上半部分那几个
 * （麦克风要已经有权限）；「记录」什么也不开。切页签时立即换（flatMapLatest），离开首页按 [stateInScreen] 的约定停。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    catalog: ToolCatalog,
    private val sources: DataSources,
    private val saved: SavedStateHandle,
) : ViewModel() {

    private val present: Set<DataSourceId> = LiveReadings.present(sources)
    private val tab = MutableStateFlow(HomeTab.parse(saved.get<String>(KEY_TAB)))

    /** 麦克风权限是否已经有了。由页面告诉 ViewModel（权限闸门在页面里），首页自己从不申请。 */
    private val microphoneAllowed = MutableStateFlow(false)

    private val structure: HomeUiState = run {
        val rows = HomeSourceRow.of(sources.hardware.homeSources)
        HomeUiState(
            liveTiles = LiveTile.available(present),
            categories = CategoryTileUi.all(catalog),
            sourceRows = rows,
            sensors = SensorListUi.of(sources.hardware, rows),
        )
    }

    val state: StateFlow<HomeUiState> = tab
        .map { structure.copy(tab = it) }
        .stateInScreen(viewModelScope, structure.copy(tab = tab.value))

    val live: StateFlow<HomeLive> = combine(tab, microphoneAllowed) { t, mic -> t to (mic && t == HomeTab.SOURCES) }
        .distinctUntilChanged()
        .flatMapLatest { (t, mic) ->
            when (t) {
                HomeTab.TOOLS -> toolsLive()
                HomeTab.SOURCES -> sourcesLive(mic)
                HomeTab.RECORDS -> flowOf(HomeLive())
            }
        }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, HomeLive())

    fun selectTab(value: HomeTab) {
        tab.value = value
        saved[KEY_TAB] = value.name
    }

    fun setMicrophoneAllowed(allowed: Boolean) {
        microphoneAllowed.value = allowed
    }

    /** 三格常用读数，每帧最多刷新一次：每个传感器先按帧合并（[LiveReadings]），合起来的状态很小，不再合并一次。 */
    private fun toolsLive(): Flow<HomeLive> {
        fun of(tile: LiveTile) = if (tile in structure.liveTiles) LiveReadings.of(tile, sources, present) else flowOf(null)
        return combine(of(LiveTile.LIGHT), of(LiveTile.LEVEL), of(LiveTile.COMPASS)) { l, t, h ->
            HomeLive(lux = l, tiltDegrees = t, headingDegrees = h)
        }
    }

    /**
     * 「数据源」页签上半部分的主读数，每帧最多刷新一次。迷你曲线不跟着这里的节奏走，由页面按固定时间取样
     * （`HomeScreen` 的 SPARKLINE_INTERVAL_MILLIS），文字跟手而曲线的时间跨度不变。
     */
    private fun sourcesLive(microphone: Boolean): Flow<HomeLive> {
        val flows: List<Flow<Pair<DataSourceId, Float?>>> = structure.sourceRows.mapNotNull { row ->
            when (row.kind) {
                HomeSourceRow.Kind.SENSOR -> sensorValues(row.source)
                HomeSourceRow.Kind.MICROPHONE -> if (microphone) microphoneValues() else null
                HomeSourceRow.Kind.PENDING -> null
            }
        }
        if (flows.isEmpty()) return flowOf(HomeLive())
        return combine(flows) { pairs ->
            HomeLive(sources = buildMap { pairs.forEach { (id, v) -> if (v != null) put(id, v) } })
        }
    }

    /** 一个传感器的主读数：先按帧合并再换算，读数比帧快时每帧只算、只合成一次。 */
    private fun sensorValues(id: DataSourceId): Flow<Pair<DataSourceId, Float?>>? {
        val sensor = sources.sensor(id) ?: return null
        return sensor.readings
            .perFrame()
            .map<_, Pair<DataSourceId, Float?>> { id to SensorMath.primaryValue(id, it.values) }
            .onStart { emit(id to null) }
    }

    /** 麦克风每个音频帧（20 ms）的电平（dBFS），比屏幕帧慢，每帧都显示。打不开或断了时不显示旧值。 */
    private fun microphoneValues(): Flow<Pair<DataSourceId, Float?>>? {
        val mic = sources.microphone ?: return null
        val level = mic.readings
            .map<_, Float?> { AudioLevelMath.levelDbfs(it.samples) }
            .onStart { emit(null) }
        return combine(level, mic.status) { v, status ->
            DataSourceId.MICROPHONE to v.takeUnless { status is MicStatus.Failed }
        }
    }

    private companion object {
        const val KEY_TAB = "home_tab"
    }
}
