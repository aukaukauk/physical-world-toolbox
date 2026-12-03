package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.historySnapshots
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch

/**
 * 麦克风数据源页。和 v0.0.1 一样：权限到位（页面调 [setActive]）才订阅，打不开或中途断了说明原因、给「重试」，
 * 「音频源」写实际打开的那个。电平每个音频帧（20 ms）算一次，文字和曲线也跟着每个音频帧刷新（[perFrame]）；
 * 曲线是最近 10 秒的电平。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MicDetailViewModel(
    private val microphone: MicrophoneSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {

    private val base = MicDetailUiState(
        present = microphone != null,
        tools = toolChips(catalog.usingSource(DataSourceId.MICROPHONE)) { hardware.supports(it) },
    )

    /** 权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)
    private val hint = MutableStateFlow<LaterAction?>(null)
    private var hintJob: Job? = null

    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    fun onLater(action: LaterAction) {
        hint.value = action
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            hint.value = null
        }
    }

    val state: StateFlow<MicDetailUiState> = if (microphone == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        val live = active.flatMapLatest { on ->
            if (!on) {
                flowOf(null)
            } else {
                microphone.readings
                    .scan<AudioFrame, MicLive?>(null) { prev, frame -> micLiveStep(prev, frame.samples, frame.timestampNanos) }
                    // 音频每 20 ms 一帧，比屏幕帧慢，实际上每个音频帧都刷新；屏幕卡顿时只取最新的
                    .perFrame()
                    .onStart { emit(null) }
            }
        }
        combine(active, live, microphone.status, hint) { on, l, status, h ->
            micDetailState(base, on, l, status).copy(laterHint = h)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)

    /** 最近 10 秒的电平（dBFS）。出了问题时清空，不把断流前的一段当成还在读。 */
    val history: StateFlow<HistorySnapshot> = if (microphone == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        combine(active, microphone.status) { on, status -> on && status !is MicStatus.Failed }
            .distinctUntilChanged()
            .flatMapLatest { on ->
                if (!on) {
                    flowOf(HistorySnapshot.empty(1))
                } else {
                    microphone.readings
                        .map { f ->
                            SensorReading(
                                floatArrayOf(AudioLevelMath.levelDbfs(f.samples)),
                                f.timestampNanos,
                                SensorAccuracy.HIGH,
                                null,
                            )
                        }
                        .historySnapshots(axes = 1)
                }
            }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
