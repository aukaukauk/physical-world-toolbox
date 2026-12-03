package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.category.ToolCardUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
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
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.sample

/** 读数文字的刷新间隔：每秒 5 次，看得清又不至于整页频繁重组。 */
internal const val DATASOURCE_REFRESH_MILLIS = 200L

/** 波形显示最近多少个采样：48 kHz 下 100 ms。 */
internal const val WAVEFORM_WINDOW_SAMPLES = 4_800

/** 波形抽成多少段（每段一根竖线）。 */
internal const val WAVEFORM_BUCKETS = 120

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class DataSourceViewModel(
    sourceId: DataSourceId,
    sources: DataSources,
    catalog: ToolCatalog,
) : ViewModel() {

    private val sensor = sources.sensor(sourceId)
    private val microphone = if (sourceId == DataSourceId.MICROPHONE) sources.microphone else null
    private val info = sources.get(sourceId)?.info

    private val initial = DataSourceUiState(
        source = sourceId,
        present = sources.get(sourceId) != null,
        needsMicrophone = sourceId == DataSourceId.MICROPHONE,
        // 麦克风的「音源」要等打开以后才知道实际是哪个，先空着
        hardware = hardwareFields(info).let { if (microphone != null) withActualAudioSource(it, null) else it },
        reportsOnChange = info.reportsOnChange(),
        proximityMaxRange = (info as? SensorHardwareInfo)?.maximumRange
            ?.takeIf { sourceId == DataSourceId.PROXIMITY },
        tools = catalog.usingSource(sourceId).map { ToolCardUi.of(it, sources.hardware) },
    )

    /** 权限到位后由页面置 true；只有麦克风看它。 */
    private val active = MutableStateFlow(false)

    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retryMicrophone() {
        microphone?.retry()
    }

    val state: StateFlow<DataSourceUiState> = when {
        sensor != null -> sensor.readings
            .sample(DATASOURCE_REFRESH_MILLIS)
            .map { initial.copy(sensor = it.toLive(sourceId)) }
        microphone != null -> active.flatMapLatest { on ->
            if (!on) {
                flowOf(initial)
            } else {
                combine(
                    microphone.readings
                        .map<AudioFrame, AudioLiveUi?> { AudioLiveUi(AudioLevelMath.levelDbfs(it.samples), it.sampleRateHz) }
                        .sample(DATASOURCE_REFRESH_MILLIS)
                        .onStart { emit(null) },
                    microphone.status,
                ) { audio, status -> microphoneState(initial, audio, status) }
            }
        }
        else -> flowOf(initial)
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, initial)

    /**
     * 麦克风波形：最近 [WAVEFORM_WINDOW_SAMPLES] 个采样抽成 [WAVEFORM_BUCKETS] 段的最小 / 最大值，
     * 排列见 [AudioLevelMath.minMaxEnvelope]。没有数据时是空数组。
     * 每来一帧更新一次，界面在绘制阶段读取，不引起重组。
     */
    val waveform: StateFlow<FloatArray> = if (microphone == null) {
        MutableStateFlow(FloatArray(0)).asStateFlow()
    } else {
        // 麦克风出错时波形清空，不把断流前的最后一段当成还在读
        combine(active, microphone.status) { on, status -> on && status !is MicStatus.Failed }
            .distinctUntilChanged()
            .flatMapLatest { on ->
            if (!on) {
                flowOf(FloatArray(0))
            } else {
                microphone.readings
                    .runningFold(FloatArray(0)) { buffer, frame ->
                        AudioLevelMath.appendRolling(buffer, frame.samples, WAVEFORM_WINDOW_SAMPLES)
                    }
                    .map { AudioLevelMath.minMaxEnvelope(it, WAVEFORM_BUCKETS) }
            }
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, FloatArray(0))
    }
}
