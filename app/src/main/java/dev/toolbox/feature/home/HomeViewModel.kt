package dev.toolbox.feature.home

import android.content.Context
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
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.stateInScreen
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.feature.datasource.AudioLevelMath
import dev.toolbox.feature.datasource.PanelKind
import dev.toolbox.feature.datasource.ReadingSlot
import dev.toolbox.feature.datasource.SensorListCsv
import dev.toolbox.feature.datasource.SourceCsvExporter
import dev.toolbox.feature.datasource.latestReadings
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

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

    /**
     * 已经可以用的权限（位置还要系统定位开着）。由页面告诉 ViewModel（权限闸门在页面里），首页自己从不申请。
     * 只有「数据源」页签要查，还没查过时为 null。
     */
    private val allowed = MutableStateFlow<Set<AppPermission>?>(null)

    /**
     * 「数据源」页签的格子：几十个传感器归类、排序。打开首页多半先看「工具」，不为它耽误第一帧，在后台先备着，切过去时是现成的。
     */
    private val sourcesUi: Lazy<HomeSourcesUi> = lazy { HomeSourcesUi.of(sources.hardware) }

    /** 「数据源」页签要不要搭。要了以后格子一直带着：切走以后那一页还留着。 */
    private val sourcesWanted = MutableStateFlow(tab.value == HomeTab.SOURCES)

    private val opening = preferences.value
    private val structure = structureOf(opening)

    // 三格读数、色块和上面的工具数跟着设置变，切页签时不用重算；刚打开时用上面算好的那一份
    val state: StateFlow<HomeUiState> = combine(
        tab,
        sourcesWanted,
        preferences.map { if (it === opening) structure else structureOf(it) },
    ) { t, wanted, s -> s.on(t, wanted) }
        .stateInScreen(viewModelScope, structure.on(tab.value, sourcesWanted.value))

    private val homeTiles: Flow<List<LiveTile>> =
        preferences.map { HomeTiles.resolve(it.homeTiles, available) }.distinctUntilChanged()

    val live: StateFlow<HomeLive> = combine(tab, allowed) { t, permissions -> t to permissions.takeIf { t == HomeTab.SOURCES } }
        .distinctUntilChanged()
        .flatMapLatest { (t, permissions) ->
            when (t) {
                HomeTab.TOOLS -> toolsLive()
                // 页面还没查完权限（一帧的事）时先不开，不然查完又要全部关了重开
                HomeTab.SOURCES -> if (permissions == null) flowOf(HomeLive()) else sourcesLive(permissions)
                HomeTab.RECORDS -> flowOf(HomeLive())
            }
        }
        .stateInScreenWhenChanged(viewModelScope, HomeLive())

    init {
        viewModelScope.launch(Dispatchers.Default) { sourcesUi.value }
    }

    fun selectTab(value: HomeTab) {
        prepare(value)
        tab.value = value
        saved[KEY_TAB] = value.name
    }

    /** 首页闲着时先把 [tab] 这一页搭好，不等切过去。 */
    fun prepare(tab: HomeTab) {
        if (tab == HomeTab.SOURCES) sourcesWanted.value = true
    }

    /** 「数据源」页签底下的「导出清单」。 */
    val exporter = SourceCsvExporter(viewModelScope)

    /**
     * 把整份传感器清单写成 CSV，写好后由页面交给系统分享面板。
     *
     * @param name 文件名开头，后面接设备型号和时间。
     * @param text 取字符串资源，见 [SensorListCsv.build]。
     */
    fun exportSensors(context: Context, name: String, device: SensorListCsv.Device, text: (Int) -> String) {
        val sensors = sources.hardware.sensors
        exporter.export(context, "$name ${device.name}", sensors.size) {
            SensorListCsv.build(sensors, { sources.extras(it.key) }, device, text)
        }
    }

    fun setAllowed(permissions: Set<AppPermission>) {
        allowed.value = permissions
    }

    /** 跟着设置变的那部分。 */
    private fun structureOf(preferences: AppPreferences) = HomeUiState(
        liveTiles = HomeTiles.resolve(preferences.homeTiles, available),
        categories = CategoryTileUi.all(catalog, sources.hardware, preferences),
    )

    private fun HomeUiState.on(tab: HomeTab, wanted: Boolean) = copy(tab = tab, sources = if (wanted) sourcesUi.value else HomeSourcesUi())

    /** 三格常用读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次。只开选中的那三格的传感器，换了一格立即跟着换。 */
    private fun toolsLive(): Flow<HomeLive> = homeTiles
        .flatMapLatest { LiveReadings.of(it, sources, present) }
        .map { HomeLive(tiles = it) }

    /**
     * 「数据源」页签各格的读数，每秒最多刷新 [LIST_REFRESH_HZ]（10）次：一屏好几个数，刷得太快反而看不清，
     * 也费电。传感器按 [LIST_SENSOR_PERIOD_MICROS]（约 15 Hz）订阅；小仪表在两次之间自己补上（`GaugeGlide`）。
     */
    private fun sourcesLive(allowed: Set<AppPermission>): Flow<HomeLive> {
        val slots = sourcesUi.value.rows
            .filter { it.permission == null || it.permission in allowed }
            .mapNotNull { slotOf(it) }
        return latestReadings(slots) { _, old, new -> old.contentEquals(new) }.map { HomeLive(sources = it) }
    }

    /** 一格读什么；不订阅的、本机没有的为 null。 */
    private fun slotOf(row: HomeSourceRow): ReadingSlot<SourceKey, *, FloatArray>? = when (row.kind) {
        HomeSourceRow.Kind.SENSOR -> if (row.layout?.panel == PanelKind.TOF) distanceSlot(row.key) else sensorSlot(row.key)
        HomeSourceRow.Kind.MICROPHONE -> microphoneSlot(row.key)
        HomeSourceRow.Kind.WIFI -> wifiSlot(row.key)
        HomeSourceRow.Kind.CELLULAR -> cellularSlot(row.key)
        HomeSourceRow.Kind.GNSS_MEASUREMENTS -> gnssMeasurementSlot(row.key)
        HomeSourceRow.Kind.VENDOR, HomeSourceRow.Kind.STILL -> null
    }

    /** 一个传感器的原始数组，按列表页的间隔订阅。 */
    private fun sensorSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? =
        sources.sensor(key)?.let { sensor -> ReadingSlot(key, sensor.readings(LIST_SENSOR_PERIOD_MICROS)) { it.values } }

    /** 激光测距只取可信的距离（mm，一个数）；断一小会儿时接着给上一个，见 [TofHold]，所以每一条都要过它。 */
    private fun distanceSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? {
        val readings = sources.sensor(key)?.readings(LIST_SENSOR_PERIOD_MICROS) ?: return null
        val distances: Flow<Float?> = flow {
            val hold = TofHold()
            emitAll(readings.map { hold.accept(it.values, it.timestampNanos) })
        }
        return ReadingSlot(key, distances) { floatArrayOf(it) }
    }

    /**
     * 麦克风的电平（dBFS）。每 20 ms 来一帧，只算刷新时最近的那一帧。打不开或断了时不显示旧值。
     */
    private fun microphoneSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? {
        val mic = sources.microphone ?: return null
        val frames: Flow<AudioFrame?> = combine(mic.readings.onStart<AudioFrame?> { emit(null) }, mic.status) { frame, status ->
            frame.takeUnless { status is MicStatus.Failed }
        }
        return ReadingSlot(key, frames) { floatArrayOf(AudioLevelMath.levelDbfs(it.samples)) }
    }

    /** 当前 Wi-Fi 连接的 RSSI（dBm），数据源每秒读两次。没连上时没有值（「—」），不显示 0。不要权限。 */
    private fun wifiSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? = sources.wifi?.let { wifi ->
        ReadingSlot(key, wifi.readings) { r -> r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED }?.let { floatArrayOf(it.toFloat()) } }
    }

    /** 服务小区的主读数（LTE / NR 是 RSRP，dBm），信号变化时由调制解调器上报。无服务时没有值。不要权限。 */
    private fun cellularSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? = sources.cellular?.let { cellular ->
        ReadingSlot(key, cellular.readings) { r -> r.primary?.power?.let { floatArrayOf(it.toFloat()) } }
    }

    /**
     * GNSS 原始观测量每个历元（约每秒一次）的条数。不要求完整跟踪（`GnssMeasurementSource.listReadings`）。
     * 本机不提供观测量、还没收到第一个历元时没有读数（「—」）。
     */
    private fun gnssMeasurementSlot(key: SourceKey): ReadingSlot<SourceKey, *, FloatArray>? = sources.gnssMeasurements?.let { gnss ->
        ReadingSlot(key, gnss.listReadings) { s -> floatArrayOf(s.observations.size.toFloat()).takeIf { s.status == GnssRawStatus.RUNNING } }
    }

    private companion object {
        const val KEY_TAB = "home_tab"
    }
}
