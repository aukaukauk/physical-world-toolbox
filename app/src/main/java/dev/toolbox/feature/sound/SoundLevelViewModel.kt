package dev.toolbox.feature.sound

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 声级计的界面状态。电平都是未校准的近似 A 计权声级，单位 dB(A)。
 *
 * @property measurement 最近一帧的结果；还没收到第一帧、或麦克风出了问题时为 null。
 * @property audioSource 实际打开的音源，说明卡里写明；还没打开时为 null。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」，不显示旧读数。
 * @property recordHint 刚点了「录制」：按钮暂时显示「后续版本提供」。
 */
data class SoundLevelUiState(
    val measurement: SoundMeasurement? = null,
    val audioSource: MicAudioSource? = null,
    val failure: MicFailure? = null,
    val recordHint: Boolean = false,
)

/**
 * 声级计。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；麦克风每来一帧（20 ms）就出一次结果，
 * 读数和频谱都按这个速度刷新。分析（A 计权、时间计权、FFT）在 Default 线程上做。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundLevelViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    // 只在 Default 线程上串行使用；统计跨越前后台切换保留，对应「这次打开页面」
    private val analyzer = SoundAnalyzer()

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 录制这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onRecord() {
        hintJob?.cancel()
        recordHint.value = true
        hintJob = viewModelScope.launch {
            delay(RECORD_HINT_MILLIS)
            recordHint.value = false
        }
    }

    private val measurements = active
        .flatMapLatest { on -> if (on && microphone != null) microphone.readings else emptyFlow() }
        // 每一帧带着实际的音源，偏移按它取（两种音源的标称灵敏度差约 17.6 dB）；
        // 时间戳用来跳过重放的旧帧、发现退到后台造成的断档
        .mapNotNull { analyzer.process(it.samples, it.sampleRateHz, it.audioSource, it.timestampNanos) }
        .flowOn(Dispatchers.Default)

    private val reducer = SoundStateReducer()

    val state: StateFlow<SoundLevelUiState> = combine(
        measurements.onStart<SoundMeasurement?> { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        recordHint,
    ) { m, status, hint -> reducer.reduce(m, status, hint) }
        .stateInScreen(viewModelScope, SoundLevelUiState())

    companion object {
        const val RECORD_HINT_MILLIS = 2_000L
    }
}

/**
 * 把「最近一帧的结果 + 麦克风状态」合成界面状态。有状态（记着上一帧），单元测试覆盖。
 *
 * - 麦克风出错：只给原因，不给读数（replay 里的最后一帧不能当成仍在测量）。
 * - 恢复后：出错前的那一帧不再显示，等新的一帧。
 * - 页面短暂离开再回来（重新订阅）时先显示上次的读数，而不是闪一下「—」。
 */
internal class SoundStateReducer {
    private var lastMeasurement: SoundMeasurement? = null

    /** 出错时手里的最后一帧；恢复后它不算新读数。 */
    private var staleMeasurement: SoundMeasurement? = null

    fun reduce(m: SoundMeasurement?, status: MicStatus, hint: Boolean): SoundLevelUiState {
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            lastMeasurement = null
            staleMeasurement = m
            return SoundLevelUiState(failure = failure, recordHint = hint)
        }
        // 重试后、新的一帧还没出来之前，combine 手里还是出错前那一帧，不显示它
        val fresh = m?.takeUnless { it === staleMeasurement }
        lastMeasurement = fresh ?: lastMeasurement
        return SoundLevelUiState(
            measurement = lastMeasurement,
            audioSource = (status as? MicStatus.Running)?.source,
            recordHint = hint,
        )
    }
}