package dev.toolbox.feature.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.pitch.PitchAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart

/**
 * 嗓音音高的界面状态（纯数据）。
 *
 * @property trace 最近 10 秒的音高曲线。
 * @property currentHz 这会儿的音高；没在说话时为 null。
 * @property stats 中位数和常用范围；有声时长不够时为 null。
 * @property failure 麦克风打不开或中途断了。
 * @property paused 暂停了：麦克风关掉，曲线和统计停在暂停那一刻。
 */
data class VoiceUiState(
    val trace: VoiceTrace = VoiceTrace.EMPTY,
    val currentHz: Double? = null,
    val stats: VoiceStats? = null,
    val failure: MicFailure? = null,
    val paused: Boolean = false,
) {
    /** 有没有可以清掉的东西。 */
    val hasData: Boolean get() = stats != null || currentHz != null || trace.values.any { !it.isNaN() }
}

/**
 * 嗓音音高。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每帧用 [PitchAnalyzer] 估计基频，
 * 交给 [VoiceTracker] 画曲线、算统计。分析在 Default 线程上做。
 *
 * 暂停时不订阅麦克风，跟踪器留着，继续时接着画、接着统计；「清空」把曲线和统计都清掉。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val paused = MutableStateFlow(false)
    private val clears = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** 曲线和统计。分析线程和「清空」都会碰它，进出都先锁住。 */
    private val tracker = VoiceTracker()

    fun setActive(value: Boolean) {
        active.value = value
    }

    fun retry() {
        microphone?.retry()
    }

    fun togglePause() {
        paused.value = !paused.value
    }

    fun clear() {
        clears.tryEmit(Unit)
    }

    private val listening = combine(active, paused) { on, p -> on && !p }.distinctUntilChanged()

    private val analysis: Flow<VoiceSnapshot> = listening
        .flatMapLatest { on -> if (on && microphone != null) analyze(microphone) else emptyFlow() }

    /** 一次订阅一个新的分析器；跟踪器沿用。 */
    private fun analyze(mic: MicrophoneSource): Flow<VoiceSnapshot> = flow {
        val analyzer = PitchAnalyzer()
        mic.readings.collect { frame ->
            val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.audioSource, frame.timestampNanos)
            if (result != null) emit(synchronized(tracker) { tracker.update(result) })
        }
    }

    private val snapshots: Flow<VoiceSnapshot> = merge(
        analysis,
        clears.map { synchronized(tracker) { tracker.clear(); tracker.snapshot() } },
    )
        // 跟踪器要吃到每一帧，界面只要最新的一份
        .conflate()
        .flowOn(Dispatchers.Default)

    private val reducer = VoiceStateReducer()

    val state: StateFlow<VoiceUiState> = combine(
        snapshots.onStart { emit(synchronized(tracker) { tracker.snapshot() }) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        paused,
    ) { snapshot, status, p -> reducer.reduce(snapshot, status, p) }
        .stateInScreen(viewModelScope, VoiceUiState())
}

/** 「最近的输出 + 麦克风状态 + 暂停」合成界面状态。出错时不给读数，恢复后从下一帧接着显示。 */
internal class VoiceStateReducer {
    fun reduce(snapshot: VoiceSnapshot, status: MicStatus, paused: Boolean): VoiceUiState {
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null && !paused) return VoiceUiState(failure = failure)
        return VoiceUiState(
            trace = snapshot.trace,
            // 暂停时不算「这会儿在说话」
            currentHz = snapshot.currentHz.takeUnless { paused },
            stats = snapshot.stats,
            paused = paused,
        )
    }
}
