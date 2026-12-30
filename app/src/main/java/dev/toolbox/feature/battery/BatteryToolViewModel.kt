package dev.toolbox.feature.battery

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * 充电与电池页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有电池（没有电池的平板、电视盒子）。
 * @property reading 最近一条读数；页面刚展开、还没订阅上时为 null。
 * @property estimate 充满 / 用完的估算；还没有读数时为 null。
 */
data class BatteryUiState(
    val present: Boolean = true,
    val reading: BatteryReading? = null,
    val stats: SessionStats = SessionStats(),
    val estimate: BatteryEstimate? = null,
) {
    /** 收到了读数，但本机不上报电流：功率、曲线、按电流的估算都没有，页面说明原因。 */
    val currentUnsupported: Boolean get() = reading != null && reading.currentMilliAmps == null

    /** 带正负号的功率（W）。 */
    val signedWatts: Float? get() = reading?.let { signedPower(it.state.voltageVolts, it.currentMilliAmps) }

    /** 充电器声明的最大功率；没接电源或系统没报时为 null。 */
    val charger: ChargerRating? get() = reading?.state?.let(::chargerRating)

    /** 可以开始录制：本机有电池，并且已经收到读数（数据源开着）。 */
    val canRecord: Boolean get() = present && reading != null
}

/**
 * 充电与电池。有人收集 [state] 时才订阅电池数据源（[stateInScreen]），页面展开完才收集，
 * 离开页面或退到后台一秒后数据源注销广播、停止轮询。
 *
 * 本次统计、估算的趋势、最近 10 分钟的曲线都在 [BatterySession] 里，跟着 ViewModel 走：
 * 退到后台再回来接着攒（中断的那段不算），离开页面就丢掉。
 *
 * 录制（[recorder]）在吃每一条读数的地方追加，每秒最多一行（[BatteryRecording]）；读数的时间戳是
 * `elapsedRealtimeNanos`，录制器用同一个时钟。「重新统计」只清本次统计，不影响录下的读数。
 */
class BatteryToolViewModel(
    private val battery: BatterySource?,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val session = BatterySession()

    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )
    private val row = DoubleArray(BatteryRecording.COLUMNS.size)
    private val throttle = RowThrottle(BatteryRecording.MIN_ROW_INTERVAL_NANOS)

    private val trailState = MutableStateFlow(PowerTrailSnapshot.EMPTY)

    /** 功率曲线。只在有读数时更新（读数流由 [state] 订阅），交给图表自己收集，不让页面重组。 */
    val trail: StateFlow<PowerTrailSnapshot> = trailState.asStateFlow()

    val state: StateFlow<BatteryUiState> = if (battery == null) {
        flowOf(BatteryUiState(present = false))
            .stateInScreen(viewModelScope, BatteryUiState(present = false))
    } else {
        battery.readings
            .map { r ->
                record(r)
                session.add(r).also { trailState.value = it.trail }
            }
            .onStart<SessionView?> { emit(null) }
            .map { view ->
                BatteryUiState(
                    reading = view?.reading,
                    stats = view?.stats ?: SessionStats(),
                    estimate = view?.estimate,
                )
            }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, BatteryUiState())
    }

    /** 每条读数都经过这里（Default 线程上一条接一条）：在录时每秒最多追加一行。 */
    private fun record(r: BatteryReading) {
        val start = recorder.startedAtNanos ?: return
        if (!throttle.tryPass(r.timestampNanos, start)) return
        BatteryRecording.fill(r, row)
        recorder.append(row, r.timestampNanos)
    }

    /** 「重新统计」。下一条读数（最多 250 ms 后）就是清零后的统计。 */
    fun resetStats() = session.resetStats()

    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.BATTERY, toolName, BatteryRecording.COLUMNS, sourceKey = DataSourceId.BATTERY.key.encode())
        }
    }

    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }
}
