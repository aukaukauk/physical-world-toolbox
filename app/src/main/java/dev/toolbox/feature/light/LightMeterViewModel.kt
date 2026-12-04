package dev.toolbox.feature.light

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.frameTicks
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 测光表的文字状态，每秒最多刷新 60 次。刻度条游标另走 [LightMeterViewModel.lux] 的轨迹。
 *
 * @property lux 平滑后的照度；还没有读数时为 null。[min]、[average]、[max] 按原始读数算。
 * @property maxRangeLux 系统报告的量程；没有传感器或系统没报告时为 null。
 */
data class LightMeterUiState(
    val available: Boolean = true,
    val lux: Float? = null,
    val min: Float? = null,
    val average: Float? = null,
    val max: Float? = null,
    val maxRangeLux: Float? = null,
    val dimmed: Boolean = false,
    val recordingNotice: Boolean = false,
)

class LightMeterViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.LIGHT)
    private val stats = LightStats()

    private data class Controls(val dimmed: Boolean = false, val recordingNotice: Boolean = false)

    private val controls = MutableStateFlow(Controls())

    private fun now() = SystemClock.elapsedRealtimeNanos()

    // 统计按读数到达时的时钟算，不用传感器时间戳：不同机型的时间戳基准不一定一致。
    // 统计（LightStats）不是线程安全的：写（这里）和读（build）都在 viewModelScope 的主线程上。
    // 光线传感器「变了才报」，最多也就约 60 Hz，逐条进统计不占什么。最小、平均、最大按原始读数算，不平滑。
    private val readings = (source?.readings ?: emptyFlow())
        .map { r -> r.x.also { stats.add(it, now()) } }
        .onStart { stats.pause(now()) }
        .onCompletion { stats.pause(now()) }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    // 大数字和游标用平滑后的照度：在 ln(1 + lx) 上过 One Euro（Smoothing.LUX），每条读数都进滤波器（在 Default 上）。
    // 读数停下来（「变了才报」）后照样每帧发，直到走到最后一条读数为止。
    private val smoothed = readings
        .smoothPerFrame(oneEuro<Float>(Smoothing.LUX) { it })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 平滑后照度的轨迹，每秒最多换 60 次；刻度条游标在每个显示帧上求值、在绘制阶段读。 */
    val lux: StateFlow<Trajectory<Float>?> =
        smoothed.map<SmoothedFrame<OneEuroState>, Trajectory<Float>?> { it.state }.stateInScreen(viewModelScope, null)

    /**
     * 文字每秒最多刷新 60 次：平滑后的读数在变时，以及读数不变时的每一帧（平均值按时间加权，读数不变也在变）。
     * 两者合起来每帧最多拼一次状态。
     */
    val state: StateFlow<LightMeterUiState> =
        combine(merge(smoothed.map { }, frameTicks().map { }).perFrame(), controls) { _, c -> build(c) }
            .stateInScreen(viewModelScope, build(Controls()))

    private var noticeJob: Job? = null

    fun setDimmed(dimmed: Boolean) = controls.update { it.copy(dimmed = dimmed) }

    /** 录制在这个版本不提供：按钮文字换成「后续版本提供」约两秒，再换回来。 */
    fun onRecord() {
        noticeJob?.cancel()
        controls.update { it.copy(recordingNotice = true) }
        noticeJob = viewModelScope.launch {
            delay(RECORD_NOTICE_MILLIS)
            controls.update { it.copy(recordingNotice = false) }
        }
    }

    private fun build(c: Controls): LightMeterUiState {
        val t = now()
        return LightMeterUiState(
            available = source != null,
            // 平滑器的时间用 System.nanoTime()（和帧时间同一个基准），不是统计用的 elapsedRealtime
            lux = smoothed.replayCache.lastOrNull()?.state?.at(System.nanoTime()),
            min = stats.min,
            average = stats.average(t),
            max = stats.max,
            maxRangeLux = source?.info?.maximumRange?.takeIf { it > 0f },
            dimmed = c.dimmed,
            recordingNotice = c.recordingNotice,
        )
    }

    companion object {
        const val RECORD_NOTICE_MILLIS = 2_000L
    }
}
