package dev.toolbox.feature.sound

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 声级计的界面状态。电平都是未校准的近似声压级（dB）。
 *
 * @property measurement 最近一段的结果；还没凑满第一段时为 null。
 * @property audioSourceName 实际用的音源（「未处理」或「语音识别」），说明卡里写明。
 * @property recordHint 刚点了「录制」：按钮暂时显示「后续版本提供」。
 */
data class SoundLevelUiState(
    val measurement: SoundMeasurement? = null,
    val audioSourceName: String = "",
    val recordHint: Boolean = false,
)

/**
 * 声级计。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每 125 ms 出一次结果，
 * 分析（电平、FFT）在 Default 线程上做。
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
        .mapNotNull { analyzer.process(it.samples, it.sampleRateHz) }
        .flowOn(Dispatchers.Default)

    // 页面短暂离开再回来（重新订阅）时先显示上次的读数，而不是闪一下「—」
    private var lastMeasurement: SoundMeasurement? = null

    val state: StateFlow<SoundLevelUiState> = combine(
        measurements.onStart<SoundMeasurement?> { emit(null) },
        recordHint,
    ) { m, hint ->
        lastMeasurement = m ?: lastMeasurement
        SoundLevelUiState(
            measurement = lastMeasurement,
            audioSourceName = microphone?.info?.audioSourceName.orEmpty(),
            recordHint = hint,
        )
    }.stateInScreen(viewModelScope, SoundLevelUiState(audioSourceName = microphone?.info?.audioSourceName.orEmpty()))

    companion object {
        const val RECORD_HINT_MILLIS = 2_000L
    }
}
