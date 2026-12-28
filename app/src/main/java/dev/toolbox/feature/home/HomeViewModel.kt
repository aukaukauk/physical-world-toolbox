package dev.toolbox.feature.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.TofHold
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.AudioLevelMath
import dev.toolbox.feature.datasource.PanelKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * 首页。页签存在 [SavedStateHandle] 里：从工具页返回、进程被回收后恢复，都回到离开时的页签。
 *
 * 只订阅当前页签用得到的数据源：「工具」只开三格常用读数的传感器；「数据源」开列出来的全部
 * （要权限的已经有了才开，一次性触发的和厂商私有的不开）；「记录」什么也不开。切页签时立即换（flatMapLatest），离开首页按 [stateInScreen] 的约定停。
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

    /** 已经可以用的权限（位置还要系统定位开着）。由页面告诉 ViewModel（权限闸门在页面里），首页自己从不申请。 */
    private val allowed = MutableStateFlow(emptySet<AppPermission>())

    private val structure = HomeUiState(
        liveTiles = HomeTiles.resolve(preferences.value.homeTiles, available),
        categories = CategoryTileUi.all(catalog, sources.hardware, preferences.value),
        sources = HomeSourcesUi.of(sources.hardware),
    )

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

    val live: StateFlow<HomeLive> = combine(tab, allowed) { t, permissions ->
        t to if (t == HomeTab.SOURCES) permissions else emptySet()
    }
        .distinctUntilChanged()
        .flatMapLatest { (t, permissions) ->
            when (t) {
                HomeTab.TOOLS -> toolsLive()
                HomeTab.SOURCES -> sourcesLive(permissions)
                HomeTab.RECORDS -> flowOf(HomeLive())
            }
        }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, HomeLive())

    fun selectTab(value: HomeTab) {
        tab.value = value
        saved[KEY_TAB] = value.name
    }

    fun setAllowed(permissions: Set<AppPermission>) {
        allowed.value = permissions
    }

    /** 三格常用读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次。只开选中的那三格的传感器，换了一格立即跟着换。 */
    private fun toolsLive(): Flow<HomeLive> = homeTiles
        .flatMapLatest { LiveReadings.of(it, sources, present) }
        .map { HomeLive(tiles = it) }

    /**
     * 「数据源」页签各格的读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次：一屏好几个数，刷得太快反而看不清，
     * 也费电。传感器按 [LIST_SENSOR_PERIOD_MICROS]（约 15 Hz）订阅；小仪表在两次之间自己补上（`GaugeGlide`）。
     */
    private fun sourcesLive(allowed: Set<AppPermission>): Flow<HomeLive> {
        val flows: List<Flow<Pair<SourceKey, FloatArray?>>> = structure.sources.rows
            .filter { it.permission == null || it.permission in allowed }
            .mapNotNull { row ->
                val values = when (row.kind) {
                    HomeSourceRow.Kind.SENSOR -> if (row.layout?.panel == PanelKind.TOF) distanceValues(row.key) else sensorValues(row.key)
                    HomeSourceRow.Kind.MICROPHONE -> microphoneValues()
                    HomeSourceRow.Kind.WIFI -> wifiValues()
                    HomeSourceRow.Kind.CELLULAR -> cellularValues()
                    HomeSourceRow.Kind.GNSS_MEASUREMENTS -> gnssMeasurementValues()
                    HomeSourceRow.Kind.VENDOR, HomeSourceRow.Kind.STILL -> null
                }
                values?.onStart { emit(null) }?.map { row.key to it }
            }
        if (flows.isEmpty()) return flowOf(HomeLive())
        return combine(flows) { pairs ->
            HomeLive(sources = buildMap { pairs.forEach { (key, v) -> if (v != null) put(key, v) } })
        }.perFrame(maxHz = LIST_REFRESH_HZ)
    }

    /** 一个传感器的原始数组：按列表页的间隔订阅，先合并到每秒 10 次。 */
    private fun sensorValues(key: SourceKey): Flow<FloatArray?>? =
        sources.sensor(key)?.readings(LIST_SENSOR_PERIOD_MICROS)?.perFrame(maxHz = LIST_REFRESH_HZ)?.map { it.values }

    /** 激光测距只取可信的距离（mm，一个数）；断一小会儿时接着给上一个，见 [TofHold]。 */
    private fun distanceValues(key: SourceKey): Flow<FloatArray?>? {
        val readings = sources.sensor(key)?.readings(LIST_SENSOR_PERIOD_MICROS) ?: return null
        return flow {
            val hold = TofHold()
            emitAll(readings.map { r -> hold.accept(r.values, r.timestampNanos)?.let { floatArrayOf(it) } })
        }.perFrame(maxHz = LIST_REFRESH_HZ)
    }

    /**
     * 麦克风每个音频帧（20 ms）的电平（dBFS）。麦克风本身不动，合起来的状态每秒最多刷新 10 次，显示的是最近一帧。
     * 打不开或断了时不显示旧值。
     */
    private fun microphoneValues(): Flow<FloatArray?>? {
        val mic = sources.microphone ?: return null
        val level = mic.readings
            .map<_, FloatArray?> { floatArrayOf(AudioLevelMath.levelDbfs(it.samples)) }
            .onStart { emit(null) }
        return combine(level, mic.status) { v, status -> v.takeUnless { status is MicStatus.Failed } }
    }

    /** 当前 Wi-Fi 连接的 RSSI（dBm），数据源每秒读两次。没连上时没有值（「—」），不显示 0。不要权限。 */
    private fun wifiValues(): Flow<FloatArray?>? =
        sources.wifi?.readings?.map { r -> r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED }?.let { floatArrayOf(it.toFloat()) } }

    /** 服务小区的主读数（LTE / NR 是 RSRP，dBm），信号变化时由调制解调器上报。无服务时没有值。不要权限。 */
    private fun cellularValues(): Flow<FloatArray?>? =
        sources.cellular?.readings?.map { r -> r.primary?.power?.let { floatArrayOf(it.toFloat()) } }

    /**
     * GNSS 原始观测量每个历元（约每秒一次）的条数。不要求完整跟踪（`GnssMeasurementSource.listReadings`）。
     * 本机不提供观测量、还没收到第一个历元时没有读数（「—」）。
     */
    private fun gnssMeasurementValues(): Flow<FloatArray?>? =
        sources.gnssMeasurements?.listReadings?.map { s ->
            floatArrayOf(s.observations.size.toFloat()).takeIf { s.status == GnssRawStatus.RUNNING }
        }

    private companion object {
        const val KEY_TAB = "home_tab"
    }
}
