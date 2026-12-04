package dev.toolbox.feature.spectrum

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.feature.sound.SoundMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 用户选的显示方式。 */
data class SpectrumSettings(
    val view: SpectrumView = SpectrumView.BARS,
    val axis: FrequencyAxis = FrequencyAxis.LOG,
    val averaging: Averaging = Averaging.LIVE,
)

/**
 * 频谱分析仪的界面状态（纯数据）。
 *
 * @property frame 最近一帧的结果；还没有、麦克风出错时为 null。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」。
 * @property recordHint 刚点了「录制」：按钮暂时显示「后续版本提供」。
 * @property sourceName 实际在用的音源名（「未处理」「语音识别」）；没在录音时为 null。
 * @property calibrationDb 当前音源在声级计页校准的偏移（dB），没校准为 0。
 * @property nyquistHz 频率轴的上限；还没有数据时按预计的采样率。
 */
data class SpectrumUiState(
    val settings: SpectrumSettings = SpectrumSettings(),
    val frame: SpectrumFrame? = null,
    val failure: MicFailure? = null,
    val recordHint: Boolean = false,
    val sourceName: String? = null,
    val calibrationDb: Float = 0f,
    val nyquistHz: Float = DEFAULT_NYQUIST_HZ,
) {
    companion object {
        const val DEFAULT_NYQUIST_HZ = 24_000f
    }
}

/**
 * 频谱分析仪。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每来一帧（20 ms）做一次 FFT（[SpectrumAnalyzer]），
 * 分析在 Default 线程上做。
 *
 * 电平按每帧实际的音源换算：标称灵敏度（[SoundMath.splOffset]）加上声级计页存的用户校准（[SoundCalibration]，
 * 这里只读）。存的偏移在后台线程上读出来之后才开始测量。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumViewModel(
    private val microphone: MicrophoneSource?,
    private val calibration: SoundCalibration,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val settings = MutableStateFlow(SpectrumSettings())
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) { calibration.load() }
    }

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    fun selectView(index: Int) {
        val v = SpectrumView.entries.getOrNull(index) ?: return
        settings.update { it.copy(view = v) }
    }

    fun selectAxis(index: Int) {
        val a = FrequencyAxis.entries.getOrNull(index) ?: return
        settings.update { it.copy(axis = a) }
    }

    fun selectAveraging(index: Int) {
        val a = Averaging.entries.getOrNull(index) ?: return
        settings.update { it.copy(averaging = a) }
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

    // 存的偏移读出来之后才订阅，电平不会先跳一下未校准的值
    private val frames: Flow<SpectrumFrame?> = combine(active, calibration.loaded) { on, loaded -> on && loaded }
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on && microphone != null) analysis(microphone) else emptyFlow() }
        // 平均、频谱图按帧累计，分析要吃到每一帧；界面只要最新的一个
        .conflate()
        .flowOn(Dispatchers.Default)

    /** 一次订阅：新的分析器；显示方式和偏移每帧读一次。每次（重新）开始先发一个 null。 */
    private fun analysis(mic: MicrophoneSource): Flow<SpectrumFrame?> = flow {
        emit(null)
        val analyzer = SpectrumAnalyzer()
        mic.readings.collect { frame ->
            val s = settings.value
            val offset = SoundMath.splOffset(frame.audioSource) + calibration.offset(frame.audioSource)
            analyzer.process(frame.samples, frame.sampleRateHz, offset, s.axis, s.averaging, frame.timestampNanos)
                ?.let { emit(it) }
        }
    }

    private val reducer = SpectrumStateReducer()

    private val fallbackNyquist: Float =
        microphone?.info?.sampleRateHz?.takeIf { it > 0 }?.let { it / 2f } ?: SpectrumUiState.DEFAULT_NYQUIST_HZ

    val state: StateFlow<SpectrumUiState> = combine(
        frames.onStart { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        settings,
        recordHint,
        calibration.offsets,
    ) { frame, status, s, hint, offsets ->
        reducer.reduce(frame, status, s, hint, offsets, microphone?.info?.audioSource, fallbackNyquist)
    }.stateInScreen(viewModelScope, SpectrumUiState())

    private companion object {
        const val RECORD_HINT_MILLIS = 2_000L
    }
}

/**
 * 「最近一帧 + 麦克风状态 + 设置 + 校准」合成界面状态。有状态（记着出错时的那一帧），单元测试覆盖。
 *
 * 麦克风出错：只给原因，不给频谱。恢复后出错前那一帧不再显示，等新的。
 */
internal class SpectrumStateReducer {
    private var staleFrame: SpectrumFrame? = null

    fun reduce(
        frame: SpectrumFrame?,
        status: MicStatus,
        settings: SpectrumSettings,
        recordHint: Boolean,
        offsets: Map<MicAudioSource, Float>,
        expectedSource: MicAudioSource?,
        fallbackNyquistHz: Float,
    ): SpectrumUiState {
        val running = status as? MicStatus.Running
        val source = running?.source ?: expectedSource
        val base = SpectrumUiState(
            settings = settings,
            recordHint = recordHint,
            sourceName = running?.sourceName,
            calibrationDb = source?.let { offsets[it] } ?: 0f,
            nyquistHz = fallbackNyquistHz,
        )
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            staleFrame = frame
            return base.copy(failure = failure)
        }
        val fresh = frame?.takeUnless { it === staleFrame } ?: return base
        return base.copy(frame = fresh, nyquistHz = fresh.nyquistHz.takeIf { it > 0f } ?: fallbackNyquistHz)
    }
}
