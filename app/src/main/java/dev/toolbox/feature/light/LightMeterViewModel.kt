package dev.toolbox.feature.light

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 测光表的文字状态，每 [LightMeterViewModel.TEXT_INTERVAL_MILLIS] 刷新一次。刻度条游标另走 [LightMeterViewModel.lux]。
 *
 * @property lux 最近一条读数；还没有读数时为 null。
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

    // 统计按读数到达时的时钟算，不用传感器时间戳：不同机型的时间戳基准不一定一致
    private val readings = (source?.readings ?: emptyFlow())
        .map { r -> r.x.also { stats.add(it, now()) } }
        .onStart { stats.pause(now()) }
        .onCompletion { stats.pause(now()) }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 最新照度，每条读数都更新；刻度条游标在绘制阶段读。 */
    val lux: StateFlow<Float?> = readings.stateInScreen(viewModelScope, null)

    // 平均值在读数不变时也在变（时间加权），所以除了读数之外还要定时刷新
    private val ticks = flow {
        while (true) {
            emit(Unit)
            delay(TEXT_INTERVAL_MILLIS)
        }
    }

    @OptIn(FlowPreview::class)
    val state: StateFlow<LightMeterUiState> =
        combine(merge(readings.map { }, ticks).sample(TEXT_INTERVAL_MILLIS), controls) { _, c -> build(c) }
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
            lux = readings.replayCache.lastOrNull(),
            min = stats.min,
            average = stats.average(t),
            max = stats.max,
            maxRangeLux = source?.info?.maximumRange?.takeIf { it > 0f },
            dimmed = c.dimmed,
            recordingNotice = c.recordingNotice,
        )
    }

    companion object {
        /** 读数文字每秒刷新 5 次（和原型的 200 ms 一致）。 */
        const val TEXT_INTERVAL_MILLIS = 200L
        const val RECORD_NOTICE_MILLIS = 2_000L
    }
}
