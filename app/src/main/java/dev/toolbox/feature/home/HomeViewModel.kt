package dev.toolbox.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample

/** 读数刷新间隔：传感器每秒约 50 条，界面每秒 4 次足够看清，也不会整屏频繁重组。 */
internal const val HOME_REFRESH_MILLIS = 250L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class HomeViewModel(catalog: ToolCatalog, private val sources: DataSources) : ViewModel() {

    private val present: Set<DataSourceId> = sources.available.toSet()
    private val tab = MutableStateFlow(HomeTab.TOOLS)

    private val structure = HomeUiState(
        tab = HomeTab.TOOLS,
        liveTiles = LiveTile.available(present.filterTo(mutableSetOf()) { sources.get(it) != null }),
        categories = CategoryTileUi.all(catalog),
        sources = sources.available,
    )

    val state: StateFlow<HomeUiState> = tab
        .map { structure.copy(tab = it) }
        .stateInScreen(viewModelScope, structure)

    /**
     * 只订阅当前标签用得到的传感器：「工具」标签只开三格常用读数的传感器，
     * 「数据源」标签才开列表里的全部传感器（麦克风除外）。
     */
    val live: StateFlow<HomeLive> = tab
        .flatMapLatest { if (it == HomeTab.TOOLS) toolsLive() else sourcesLive() }
        .sample(HOME_REFRESH_MILLIS)
        .stateInScreen(viewModelScope, HomeLive())

    fun selectTab(value: HomeTab) {
        tab.value = value
    }

    private fun toolsLive(): Flow<HomeLive> {
        val lux = valuesOf(DataSourceId.LIGHT) { it.firstOrNull() }
        // 和水平仪、指南针用同一套计算（core/measure），首页卡片和工具页的读数才对得上
        val tilt = LiveTile.levelSource(present)?.let { id -> valuesOf(id) { TiltMath.fromGravity(it)?.total } }
            ?: flowOf(null)
        val heading = valuesOf(DataSourceId.ROTATION_VECTOR) { HeadingMath.fromRotationVector(it) }
        return combine(lux, tilt, heading) { l, t, h -> HomeLive(lux = l, tiltDegrees = t, headingDegrees = h) }
    }

    private fun sourcesLive(): Flow<HomeLive> {
        val flows = sources.available.mapNotNull { id ->
            // 麦克风不在首页采集：点进详情页才开始
            val sensor = sources.sensor(id) ?: return@mapNotNull null
            sensor.readings
                .map<_, Pair<DataSourceId, Float?>> { id to SensorMath.primaryValue(id, it.values) }
                .onStart { emit(id to null) }
        }
        if (flows.isEmpty()) return flowOf(HomeLive())
        return combine(flows) { pairs ->
            HomeLive(sources = buildMap { pairs.forEach { (id, v) -> if (v != null) put(id, v) } })
        }
    }

    /** 某个传感器的读数换算成一个数；本机没有这个传感器时一直是 null。 */
    private fun valuesOf(id: DataSourceId, transform: (FloatArray) -> Float?): Flow<Float?> {
        val sensor = sources.sensor(id) ?: return flowOf(null)
        return sensor.readings.map { transform(it.values) }.onStart { emit(null) }
    }
}
