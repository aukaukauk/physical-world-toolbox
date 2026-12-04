package dev.toolbox.feature.wifisignal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Wi-Fi 信号页。
 *
 * 当前连接（RSSI、频率、速率）不需要权限，页面展开完就订阅；周围接入点要精确位置权限和定位开关，
 * 权限到位（页面调 [setActive]）后才订阅扫描。进入时结果太旧会主动扫一次；「扫描周围」打开连续扫描，
 * 在系统的次数限制之内大约每 30 秒一次（[dev.toolbox.core.source.wifi.WifiScanPlanner]）。
 * 离开页面或退到后台时都停（数据源按前台和订阅者开关）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiSignalViewModel(private val wifi: WifiSource?) : ViewModel() {

    private val active = MutableStateFlow(false)
    private val continuous = MutableStateFlow(false)
    private val bandChoice = MutableStateFlow<WifiBand?>(null)

    /** 精确位置权限和定位开关都到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
        if (!value) continuous.value = false
    }

    /** 「扫描周围」/「停止扫描」。没有权限时不响应。 */
    fun toggleScan() {
        if (active.value) continuous.value = !continuous.value
    }

    fun selectBand(band: WifiBand) {
        bandChoice.value = band
    }

    val state: StateFlow<WifiSignalUiState> = if (wifi == null) {
        flowOf(WifiSignalUiState(present = false))
    } else {
        val readings = wifi.readings.map<WifiReading, WifiReading?> { it }.onStart { emit(null) }
        val scans = active.flatMapLatest { on ->
            if (on) wifi.scans(continuous).map<WifiScanSnapshot, WifiScanSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
        }
        combine(readings, scans, continuous, bandChoice) { r, s, c, b -> buildWifiState(true, r, s, c, b) }
            .flowOn(Dispatchers.Default)
    }.stateInScreen(viewModelScope, WifiSignalUiState(present = wifi != null))
}
