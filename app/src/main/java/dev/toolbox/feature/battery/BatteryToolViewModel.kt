package dev.toolbox.feature.battery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** 「后续版本提供」在按钮上停留多久。 */
private const val LATER_HINT_MILLIS = 2_000L

/**
 * 充电与电池页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有电池（没有电池的平板、电视盒子）。
 * @property reading 最近一条读数；页面刚展开、还没订阅上时为 null。
 * @property estimate 充满 / 用完的估算；还没有读数时为 null。
 * @property recordHint 刚点了「录制」：按钮上写「后续版本提供」。
 */
data class BatteryUiState(
    val present: Boolean = true,
    val reading: BatteryReading? = null,
    val stats: SessionStats = SessionStats(),
    val estimate: BatteryEstimate? = null,
    val recordHint: Boolean = false,
) {
    /** 收到了读数，但本机不上报电流：功率、曲线、按电流的估算都没有，页面说明原因。 */
    val currentUnsupported: Boolean get() = reading != null && reading.currentMilliAmps == null

    /** 带正负号的功率（W）。 */
    val signedWatts: Float? get() = reading?.let { signedPower(it.state.voltageVolts, it.currentMilliAmps) }

    /** 充电器声明的最大功率；没接电源或系统没报时为 null。 */
    val charger: ChargerRating? get() = reading?.state?.let(::chargerRating)
}

/**
 * 充电与电池。有人收集 [state] 时才订阅电池数据源（[stateInScreen]），页面展开完才收集，
 * 离开页面或退到后台一秒后数据源注销广播、停止轮询。
 *
 * 本次统计、估算的趋势、最近 10 分钟的曲线都在 [BatterySession] 里，跟着 ViewModel 走：
 * 退到后台再回来接着攒（中断的那段不算），离开页面就丢掉。
 */
class BatteryToolViewModel(private val battery: BatterySource?) : ViewModel() {

    private val session = BatterySession()
    private val hint = MutableStateFlow(false)
    private var hintJob: Job? = null

    private val trailState = MutableStateFlow(PowerTrailSnapshot.EMPTY)

    /** 功率曲线。只在有读数时更新（读数流由 [state] 订阅），交给图表自己收集，不让页面重组。 */
    val trail: StateFlow<PowerTrailSnapshot> = trailState.asStateFlow()

    val state: StateFlow<BatteryUiState> = if (battery == null) {
        hint.map { BatteryUiState(present = false, recordHint = it) }
            .stateInScreen(viewModelScope, BatteryUiState(present = false))
    } else {
        combine(
            battery.readings
                .map { r -> session.add(r).also { trailState.value = it.trail } }
                .onStart<SessionView?> { emit(null) },
            hint,
        ) { view, h ->
            BatteryUiState(
                reading = view?.reading,
                stats = view?.stats ?: SessionStats(),
                estimate = view?.estimate,
                recordHint = h,
            )
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, BatteryUiState())
    }

    /** 「重新统计」。下一条读数（最多 250 ms 后）就是清零后的统计。 */
    fun resetStats() = session.resetStats()

    /** 录制这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onRecord() {
        hint.value = true
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            hint.value = false
        }
    }
}
