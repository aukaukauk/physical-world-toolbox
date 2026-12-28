package dev.toolbox.feature.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.wifi.WifiLink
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
 * （麦克风要已经有权限，GNSS 原始观测量要已经有精确位置权限、定位开着）；「记录」什么也不开。切页签时立即换（flatMapLatest），离开首页按 [stateInScreen] 的约定停。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val catalog: ToolCatalog,
    private val sources: DataSources,
    preferences: StateFlow<AppPreferences>,
    private val saved: SavedStateHandle,
) : ViewModel() {

    private val present: Set<DataSourceId> = LiveReadings.present(sources)
    private val available: List<LiveTile> = LiveTile.available(present)
    private val tab = MutableStateFlow(HomeTab.parse(saved.get<String>(KEY_TAB)))

    /** 麦克风权限是否已经有了。由页面告诉 ViewModel（权限闸门在页面里），首页自己从不申请。 */
    private val microphoneAllowed = MutableStateFlow(false)

    /** 精确位置权限有了、系统定位开着（GNSS 原始观测量那一行用）。和麦克风一样由页面告诉，首页从不申请。 */
    private val preciseLocationAllowed = MutableStateFlow(false)

    private val structure: HomeUiState = run {
        val rows = HomeSourceRow.of(sources.hardware.homeSources, sources.hardware.vendorSensorCount)
        HomeUiState(
            liveTiles = HomeTiles.resolve(preferences.value.homeTiles, available),
            categories = CategoryTileUi.all(catalog, sources.hardware, preferences.value),
            sourceRows = rows,
            sensors = SensorListUi.of(sources.hardware, rows),
        )
    }

    // 三格读数、色块和上面的工具数跟着设置变；其余结构进页面时算一次
    val state: StateFlow<HomeUiState> = combine(tab, preferences) { t, prefs ->
        structure.copy(
            tab = t,
            liveTiles = HomeTiles.resolve(prefs.homeTiles, available),
            categories = CategoryTileUi.all(catalog, sources.hardware, prefs),
        )
    }.stateInScreen(viewModelScope, structure.copy(tab = tab.value))

    private val homeTiles: Flow<List<LiveTile>> =
        preferences.map { HomeTiles.resolve(it.homeTiles, available) }.distinctUntilChanged()

    val live: StateFlow<HomeLive> = combine(tab, microphoneAllowed, preciseLocationAllowed) { t, mic, location ->
        val sources = t == HomeTab.SOURCES
        Triple(t, mic && sources, location && sources)
    }
        .distinctUntilChanged()
        .flatMapLatest { (t, mic, location) ->
            when (t) {
                HomeTab.TOOLS -> toolsLive()
                HomeTab.SOURCES -> sourcesLive(mic, location)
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

    fun setPreciseLocationAllowed(allowed: Boolean) {
        preciseLocationAllowed.value = allowed
    }

    /** 三格常用读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次。只开选中的那三格的传感器，换了一格立即跟着换。 */
    private fun toolsLive(): Flow<HomeLive> = homeTiles
        .flatMapLatest { LiveReadings.of(it, sources, present) }
        .map { HomeLive(tiles = it) }

    /**
     * 「数据源」页签上半部分的主读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次：一屏好几个数，刷得太快反而看不清，
     * 也费电。传感器按 [LIST_SENSOR_PERIOD_MICROS]（约 15 Hz）订阅。迷你曲线不跟着这里的节奏走，由页面按固定时间取样
     * （`HomeScreen` 的 SPARKLINE_INTERVAL_MILLIS），曲线的时间跨度不变。
     */
    private fun sourcesLive(microphone: Boolean, preciseLocation: Boolean): Flow<HomeLive> {
        val flows: List<Flow<Pair<DataSourceId, Float?>>> = structure.sourceRows.mapNotNull { row ->
            when (row.kind) {
                HomeSourceRow.Kind.SENSOR -> sensorValues(row.source)
                HomeSourceRow.Kind.MICROPHONE -> if (microphone) microphoneValues() else null
                HomeSourceRow.Kind.WIFI -> wifiValues()
                HomeSourceRow.Kind.CELLULAR -> cellularValues()
                HomeSourceRow.Kind.GNSS_MEASUREMENTS -> if (preciseLocation) gnssMeasurementValues() else null
                HomeSourceRow.Kind.STATIC, HomeSourceRow.Kind.PENDING -> null
            }
        }
        if (flows.isEmpty()) return flowOf(HomeLive())
        return combine(flows) { pairs ->
            HomeLive(sources = buildMap { pairs.forEach { (id, v) -> if (v != null) put(id, v) } })
        }.perFrame(maxHz = LIST_REFRESH_HZ)
    }

    /** 一个传感器的主读数：按列表页的间隔订阅，先合并到每秒 10 次再换算。 */
    private fun sensorValues(id: DataSourceId): Flow<Pair<DataSourceId, Float?>>? {
        val sensor = sources.sensor(id) ?: return null
        return sensor.readings(LIST_SENSOR_PERIOD_MICROS)
            .perFrame(maxHz = LIST_REFRESH_HZ)
            .map<_, Pair<DataSourceId, Float?>> { id to SensorMath.primaryValue(id, it.values) }
            .onStart { emit(id to null) }
    }

    /**
     * 麦克风每个音频帧（20 ms）的电平（dBFS）。麦克风本身不动，合起来的状态每秒最多刷新 10 次，显示的是最近一帧。
     * 打不开或断了时不显示旧值。
     */
    private fun microphoneValues(): Flow<Pair<DataSourceId, Float?>>? {
        val mic = sources.microphone ?: return null
        val level = mic.readings
            .map<_, Float?> { AudioLevelMath.levelDbfs(it.samples) }
            .onStart { emit(null) }
        return combine(level, mic.status) { v, status ->
            DataSourceId.MICROPHONE to v.takeUnless { status is MicStatus.Failed }
        }
    }

    /** 当前 Wi-Fi 连接的 RSSI（dBm），数据源每秒读两次。没连上时没有值（「—」），不显示 0。不要权限。 */
    private fun wifiValues(): Flow<Pair<DataSourceId, Float?>>? {
        val wifi = sources.wifi ?: return null
        return wifi.readings
            .map<_, Pair<DataSourceId, Float?>> { r ->
                DataSourceId.WIFI to r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED }?.toFloat()
            }
            .onStart { emit(DataSourceId.WIFI to null) }
    }

    /** 服务小区的主读数（LTE / NR 是 RSRP，dBm），信号变化时由调制解调器上报。无服务时没有值。不要权限。 */
    private fun cellularValues(): Flow<Pair<DataSourceId, Float?>>? {
        val cellular = sources.cellular ?: return null
        return cellular.readings
            .map<_, Pair<DataSourceId, Float?>> { DataSourceId.CELLULAR to it.primary?.power?.toFloat() }
            .onStart { emit(DataSourceId.CELLULAR to null) }
    }

    /**
     * GNSS 原始观测量每个历元（约每秒一次）的条数。不要求完整跟踪（`GnssMeasurementSource.listReadings`）。
     * 本机不提供观测量、还没收到第一个历元时没有读数（「—」）。
     */
    private fun gnssMeasurementValues(): Flow<Pair<DataSourceId, Float?>>? {
        val source = sources.gnssMeasurements ?: return null
        val id = DataSourceId.GNSS_MEASUREMENTS
        return source.listReadings
            .map<_, Pair<DataSourceId, Float?>> { s ->
                id to s.observations.size.toFloat().takeIf { s.status == GnssRawStatus.RUNNING }
            }
            .onStart { emit(id to null) }
    }

    private companion object {
        const val KEY_TAB = "home_tab"
    }
}
