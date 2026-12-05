package dev.toolbox.feature.wifisignal

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * Wi-Fi 信号页。
 *
 * 当前连接（RSSI、频率、速率）不需要权限，页面展开完就订阅；周围接入点要精确位置权限和定位开关，
 * 权限到位（页面调 [setActive]）后才订阅扫描。进入时结果太旧会主动扫一次；「扫描周围」打开连续扫描，
 * 在系统的次数限制之内大约每 30 秒一次（[dev.toolbox.core.source.wifi.WifiScanPlanner]）。
 * 离开页面或退到后台时都停（数据源按前台和订阅者开关）。
 *
 * 点一行热点进详情（[select]）；第一次进详情时在 IO 上读一次厂商表。
 *
 * 主构造函数直接收流，测试用；页面用收 [WifiSource] 的那个。
 *
 * @param present 本机有 Wi-Fi。
 * @param scans 按「是否连续扫描」给扫描快照。
 * @param loadOui 读厂商表（阻塞，在 [io] 上调用）。
 * @param compute 合成页面状态的线程。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiSignalViewModel internal constructor(
    present: Boolean,
    readings: Flow<WifiReading>,
    scans: (Flow<Boolean>) -> Flow<WifiScanSnapshot>,
    private val loadOui: () -> OuiIndex,
    private val io: CoroutineDispatcher,
    compute: CoroutineDispatcher,
    sdkInt: Int,
) : ViewModel() {

    constructor(wifi: WifiSource?, loadOui: () -> OuiIndex = { OuiIndex.EMPTY }) : this(
        present = wifi != null,
        readings = wifi?.readings ?: emptyFlow(),
        scans = { continuous -> wifi?.scans(continuous) ?: emptyFlow() },
        loadOui = loadOui,
        io = Dispatchers.IO,
        compute = Dispatchers.Default,
        sdkInt = Build.VERSION.SDK_INT,
    )

    private val active = MutableStateFlow(false)
    private val continuous = MutableStateFlow(false)
    private val bandChoice = MutableStateFlow<WifiBand?>(null)
    private val selected = MutableStateFlow<String?>(null)
    private val oui = MutableStateFlow(OuiIndex.EMPTY)

    /** 厂商表已经开始读了。只在主线程读写。 */
    private var ouiRequested = false

    /** 上一份状态里的详情：选中的热点这次没扫到时接着显示。只在合成状态的那一个协程里读写（一次一份，不并发）。 */
    private var lastDetail: ApDetail? = null

    /** 精确位置权限和定位开关都到位后由页面置 true。没了权限时回到列表。 */
    fun setActive(value: Boolean) {
        active.value = value
        if (!value) {
            continuous.value = false
            selected.value = null
        }
    }

    /** 「扫描周围」/「停止扫描」。没有权限时不响应。 */
    fun toggleScan() {
        if (active.value) continuous.value = !continuous.value
    }

    fun selectBand(band: WifiBand) {
        bandChoice.value = band
    }

    /** 点开一个热点的详情；null 回到列表。 */
    fun select(bssid: String?) {
        selected.value = bssid
        if (bssid != null && !ouiRequested) {
            ouiRequested = true
            viewModelScope.launch(io) { oui.value = loadOui() }
        }
    }

    val state: StateFlow<WifiSignalUiState> = if (!present) {
        flowOf(WifiSignalUiState(present = false))
    } else {
        val readingFlow = readings.map<WifiReading, WifiReading?> { it }.onStart { emit(null) }
        val scanFlow = active.flatMapLatest { on ->
            if (on) scans(continuous).map<WifiScanSnapshot, WifiScanSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
        }
        val pick = combine(selected, oui) { s, o -> s to o }
        combine(readingFlow, scanFlow, continuous, bandChoice, pick) { r, s, c, b, (sel, table) ->
            buildWifiState(true, r, s, c, b, selectedBssid = sel, lastDetail = lastDetail, oui = table, sdkInt = sdkInt)
                .also {
                    lastDetail = it.detail
                    // 点的那一刻正好来了一份新扫描、里面没有它：不选，免得它之后再被扫到时页面自己跳进详情
                    if (sel != null && it.detail == null) selected.compareAndSet(sel, null)
                }
        }.flowOn(compute)
    }.stateInScreen(viewModelScope, WifiSignalUiState(present = present))
}
