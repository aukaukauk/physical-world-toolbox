package dev.toolbox.feature.spectrum

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.onBeat
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.feature.sound.SoundMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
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
 * @property frame 最近一帧的结果；还没有、麦克风出错时为 null。[SpectrumViewModel.state] 只在字和版式要变时才发新的，
 *   所以这里的柱子、频谱图只看有没有，要画的到 [SpectrumPlots] 里取。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」。
 * @property sourceName 实际在用的音源名（「未处理」「语音识别」）；没在录音时为 null。
 * @property calibrationDb 当前音源在声级计页校准的偏移（dB），没校准为 0。
 * @property nyquistHz 频率轴的上限；还没有数据时按预计的采样率。
 */
data class SpectrumUiState(
    val settings: SpectrumSettings = SpectrumSettings(),
    val frame: SpectrumFrame? = null,
    val failure: MicFailure? = null,
    val sourceName: String? = null,
    val calibrationDb: Float = 0f,
    val nyquistHz: Float = DEFAULT_NYQUIST_HZ,
) {
    /**
     * 除了图里的数，和 [other] 是不是一样：每 20 ms 就有新的一帧，而峰值一秒只换五次，其余的几乎不变，
     * 一样时不用叫醒主线程。
     */
    fun readsLike(other: SpectrumUiState): Boolean {
        val mine = frame
        val its = other.frame
        val sameFrame = mine === its || (mine != null && its != null && mine.readsLike(its))
        return sameFrame && copy(frame = its) == other
    }

    companion object {
        const val DEFAULT_NYQUIST_HZ = 24_000f
    }
}

/** 除了柱子和频谱图里的数，两帧是不是一样；柱子、频谱图只比有没有。 */
private fun SpectrumFrame.readsLike(other: SpectrumFrame): Boolean =
    axis == other.axis && averaging == other.averaging && peak == other.peak && binHz == other.binHz && nyquistHz == other.nyquistHz &&
        noSignal == other.noSignal && clipping == other.clipping &&
        (bandDb != null) == (other.bandDb != null) && (holdDb != null) == (other.holdDb != null) &&
        (spectrogram != null) == (other.spectrogram != null)

/**
 * 两张图各自要画的。柱子每帧都变，频谱图每 0.2 秒多一行，页面上的字又是另一种节奏，所以分开给：看着哪张图就只收哪一份。
 *
 * @property bars 最近一帧有柱子的；没有柱子可画（还没攒够、没有信号、麦克风出错）时为 null。
 * @property spectrogram 最近的频谱图；没有时为 null。
 */
class SpectrumPlots(val bars: StateFlow<SpectrumFrame?>, val spectrogram: StateFlow<Spectrogram?>)

/**
 * 频谱分析仪。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每来一帧（20 ms）做一次 FFT（[SpectrumAnalyzer]）。
 * 从收采样到拼出界面状态都排在麦克风分帧的那一条上（[MicrophoneSource.frameDispatcher]），一口气做完，主线程只在有东西要换时才醒。
 *
 * 电平按每帧实际的音源换算：标称灵敏度（[SoundMath.splOffset]）加上声级计页存的用户校准（[SoundCalibration]，
 * 这里只读）。存的偏移在后台线程上读出来之后才开始测量。
 *
 * 录制：每 0.05 秒一行摘要（峰值、总电平、倍频程各带，见 [SpectrumRecording]），和显示设置无关。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumViewModel(
    private val microphone: MicrophoneSource?,
    private val calibration: SoundCalibration,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel(), RecordingPage {
    private val active = MutableStateFlow(false)
    private val settings = MutableStateFlow(
        SpectrumSettings().let {
            SpectrumSettings(
                view = options.choice(OptionKey.VIEW, it.view),
                axis = options.choice(OptionKey.AXIS, it.axis),
                averaging = options.choice(OptionKey.AVERAGING, it.averaging),
            )
        },
    )

    /**
     * 录制器。时间戳用麦克风帧自带的 `elapsedRealtimeNanos`，所以时钟也用它。
     * 离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    init {
        viewModelScope.launch(Dispatchers.IO) { calibration.load() }
        // 麦克风打不开或中途断了：再录下去只是空白，停止并保存已经录下的
        microphone?.let { mic ->
            viewModelScope.launch {
                mic.status.collect { if (it is MicStatus.Failed) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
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
        options.put(OptionKey.VIEW, v)
    }

    fun selectAxis(index: Int) {
        val a = FrequencyAxis.entries.getOrNull(index) ?: return
        settings.update { it.copy(axis = a) }
        options.put(OptionKey.AXIS, a)
    }

    fun selectAveraging(index: Int) {
        val a = Averaging.entries.getOrNull(index) ?: return
        settings.update { it.copy(averaging = a) }
        options.put(OptionKey.AVERAGING, a)
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.SPECTRUM, toolName, SpectrumRecording.COLUMNS, sourceKey = SpectrumRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    // 存的偏移读出来之后才订阅，电平不会先跳一下未校准的值
    private val frames: Flow<SpectrumFrame?> = combine(active, calibration.loaded) { on, loaded -> on && loaded }
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on && microphone != null) analysis(microphone) else emptyFlow() }

    /**
     * 一次订阅：新的分析器；显示方式和偏移每帧读一次。每次（重新）开始先发一个 null。
     * 平均、频谱图、录制的摘要都按帧累计，所以在这里攒：每一帧都经过，合并到界面之后就不一定了。
     */
    private fun analysis(mic: MicrophoneSource): Flow<SpectrumFrame?> = flow {
        emit(null)
        val analyzer = SpectrumAnalyzer()
        val rows = SpectrumRecordRows()
        mic.readings.collect { frame ->
            val s = settings.value
            val offset = SoundMath.splOffset(frame.audioSource) + calibration.offset(frame.audioSource)
            val result = analyzer.process(frame.samples, frame.sampleRateHz, offset, s.axis, s.averaging, frame.timestampNanos)
                ?: return@collect
            if (recorder.isRecording) {
                val ready = rows.add(
                    framePower = analyzer.lastFramePower,
                    frameSamples = frame.samples.size,
                    sampleRateHz = frame.sampleRateHz,
                    binHz = analyzer.currentBinHz,
                    offsetDb = offset,
                    frameClipped = analyzer.lastFrameClipped,
                )
                if (ready) recorder.append(rows.row, frame.timestampNanos)
            } else {
                // 没在录时不攒，下一次开始录时从一整行开始
                rows.reset()
            }
            emit(result)
        }
    }

    private val reducer = SpectrumStateReducer()

    private val latestBars = MutableStateFlow<SpectrumFrame?>(null)
    private val latestSpectrogram = MutableStateFlow<Spectrogram?>(null)

    /** 两张图要画的，跟着 [state] 一起更新。 */
    val plots = SpectrumPlots(latestBars, latestSpectrogram)

    private val fallbackNyquist: Float =
        microphone?.info?.sampleRateHz?.takeIf { it > 0 }?.let { it / 2f } ?: SpectrumUiState.DEFAULT_NYQUIST_HZ

    val state: StateFlow<SpectrumUiState> = combine(
        frames.onStart { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        settings,
        calibration.offsets,
    ) { frame, status, s, offsets ->
        reducer.reduce(frame, status, s, offsets, microphone?.info?.audioSource, fallbackNyquist)
    }
        // 和正在升降的柱子同一拍，画进同一帧
        .onBeat()
        .onEach {
            latestBars.value = it.frame?.takeIf { frame -> frame.bandDb != null }
            latestSpectrogram.value = it.frame?.spectrogram
        }
        .distinctUntilChanged { old, new -> new.readsLike(old) }
        .stateInScreenWhenChanged(
            viewModelScope,
            SpectrumUiState(settings = settings.value),
            on = microphone?.frameDispatcher ?: Dispatchers.Default,
        )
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
        offsets: Map<MicAudioSource, Float>,
        expectedSource: MicAudioSource?,
        fallbackNyquistHz: Float,
    ): SpectrumUiState {
        val running = status as? MicStatus.Running
        val source = running?.source ?: expectedSource
        val base = SpectrumUiState(
            settings = settings,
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
