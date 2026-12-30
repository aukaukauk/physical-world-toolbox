package dev.toolbox.feature.rtt

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.source.wifi.WifiRttMath
import dev.toolbox.core.source.wifi.WifiRttRanger
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update

/**
 * Wi-Fi RTT 测距页。
 *
 * - 权限（精确位置，Android 13 起加附近设备）和定位开关到位后页面调 [setActive]，才订阅扫描和测距可用状态。
 *   进入时扫描结果太旧会主动扫一次；「重新扫描」在系统次数限制内再请求一次。
 * - 「开始测距」后每秒一轮（[WifiRttRanger.rounds]，前一轮没回来不发下一轮），发给选中的接入点和其余信号最强的
 *   支持测距的接入点，一次最多 `getMaxPeers()` 个。开始时清空上一次的记录。
 * - 页面不再收集状态（离开、退后台）时扫描和测距都停：两者都挂在 [state] 的收集上，数据源另外跟随前台。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiRttViewModel(private val wifi: WifiSource?, private val ranger: WifiRttRanger) : ViewModel() {

    private val active = MutableStateFlow(false)
    // 开始和停止是两次独立操作。短时间内停、开可能合并成同一个布尔值，每次开始用单独的标识。
    private class Run(val token: Any? = null, val data: RttSession = RttSession(), val stoppedAtMillis: Long = 0L)
    private val run = MutableStateFlow(Run())
    private val focusChoice = MutableStateFlow<String?>(null)
    private val rescans = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val supported = wifi != null && ranger.supported

    /** 权限和定位开关都到位后由页面置 true；收回时停止测距。 */
    fun setActive(value: Boolean) {
        active.value = value
        if (!value) stop()
    }

    /** 「开始测距」/「停止」。开始时清空上一次的记录。 */
    fun toggleRunning() {
        if (run.value.token != null) stop()
        else if (active.value && supported) run.value = Run(Any())
    }

    private fun stop() {
        if (run.value.token == null) return
        val now = SystemClock.elapsedRealtime()
        run.update { previous -> Run(data = previous.data, stoppedAtMillis = now) }
    }

    /** 点列表里一个支持测距的接入点：主读数换成它。 */
    fun select(bssid: String) {
        focusChoice.value = bssid
    }

    fun rescan() {
        rescans.tryEmit(Unit)
    }

    /** 扫描快照，主读数和测距目标共用一份（两处各收集一次会开两个扫描循环）。 */
    private val scans = if (wifi == null) {
        flowOf(null)
    } else {
        active.flatMapLatest { on ->
            if (on) wifi.scans(flowOf(false), rescans).map<WifiScanSnapshot, WifiScanSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
        }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)
    }

    private val available = active.flatMapLatest { on ->
        if (on && supported) ranger.availability().map<Boolean, Boolean?> { it }.onStart { emit(null) } else flowOf(null)
    }

    /** 扫描每秒报一次时钟。接入点没变，不重复计算下一轮目标。 */
    private val accessPoints = scans.map { scan ->
        scan?.accessPoints?.takeIf { scan.state == WifiScanState.READY }.orEmpty()
    }.distinctUntilChanged()

    /** 这一轮要测的接入点；测不了时为空（测距循环等着，不发请求）。 */
    private val targets = combine(accessPoints, available, focusChoice) { aps, avail, choice ->
        if (avail != true) emptyList() else WifiRttMath.targets(aps, focusOf(aps, choice), ranger.maxPeers)
    }.distinctUntilChanged()

    /** 和页面共用生命周期。结果只经 [run] 刷新一次界面，不另外发送一份刷新通知。 */
    private val ranging = flow {
        emit(Unit)
        run.map { it.token }.distinctUntilChanged().collectLatest { token ->
            if (token == null) return@collectLatest
            ranger.rounds(targets).collect { round ->
                run.update { previous ->
                    if (previous.token === token) Run(token, previous.data + round) else previous
                }
            }
        }
    }

    val state: StateFlow<WifiRttUiState> = if (!supported) {
        flowOf(WifiRttUiState(block = RttBlock.UNSUPPORTED))
    } else {
        combine(active, scans, available, run, focusChoice) { a, s, av, r, f -> Inputs(a, s, av, r, f) }
            .combine(ranging) { i, _ ->
                shown(buildRttState(
                    true, i.active, i.scan, i.available, i.run.token != null, i.focus,
                    i.run.data, ranger.maxPeers, i.run.stoppedAtMillis,
                ))
            }
    }.stateInScreenWhenChanged(
        viewModelScope,
        WifiRttUiState(block = if (supported) null else RttBlock.UNSUPPORTED),
        Dispatchers.Default,
    )

    /**
     * 扫描快照每秒来一份，内容没变时只有两个秒数在走。页面只看「有没有扫描结果」，不写结果有多旧、几秒后再扫，
     * 所以交给页面的那一份里秒数不走：周围没有变化时页面不跟着每秒重组一次。
     */
    private fun shown(state: WifiRttUiState): WifiRttUiState =
        state.copy(resultAgeSeconds = state.resultAgeSeconds?.let { 0L }, nextScanSeconds = null)

    private data class Inputs(
        val active: Boolean,
        val scan: WifiScanSnapshot?,
        val available: Boolean?,
        val run: Run,
        val focus: String?,
    )
}
