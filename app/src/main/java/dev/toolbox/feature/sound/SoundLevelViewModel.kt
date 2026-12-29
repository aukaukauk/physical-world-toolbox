package dev.toolbox.feature.sound

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.onBeat
import dev.toolbox.core.stateInScreenWhenChanged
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 声级计的界面状态。电平都是近似的 A 计权声级，单位 dB(A)，已经加上当前音源的校准偏移。
 *
 * @property measurement 最近一帧的结果；还没收到第一帧、或麦克风出了问题时为 null。
 * @property audioSource 实际打开的音源，说明卡里写明；还没打开时为 null。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」，不显示旧读数。
 * @property recordHint 不再使用（录制已经接上，状态在 SoundLevelViewModel.recorder），一直是 false；留着是为了 [SoundStateReducer] 的签名不变。
 * @property calibrationSource 校准作用在哪个音源上：在录音时是实际的音源，没在录音时是预计会用的那个。
 * @property userOffsets 每个音源的用户校准偏移（dB）；没校准的不在表里。
 * @property calibrationReady 存的校准偏移已经读出来了，校准卡里的按钮这时才可用。
 * @property compare 校准卡里「对比」进行到哪一步。
 */
data class SoundLevelUiState(
    val measurement: SoundMeasurement? = null,
    val audioSource: MicAudioSource? = null,
    val failure: MicFailure? = null,
    val recordHint: Boolean = false,
    val calibrationSource: MicAudioSource? = null,
    val userOffsets: Map<MicAudioSource, Float> = emptyMap(),
    val calibrationReady: Boolean = false,
    val compare: CompareStep = CompareStep.Idle,
) {
    /** 当前音源的用户偏移（dB），没校准为 0。 */
    val userOffsetDb: Float get() = calibrationSource?.let { userOffsets[it] } ?: 0f

    /** 当前音源校准过。 */
    val calibrated: Boolean get() = userOffsetDb != 0f
}

/**
 * 声级计。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；麦克风每来一帧（20 ms）就出一次结果，
 * 读数和频谱都按这个速度刷新。分析（A 计权、时间计权、FFT、对比用的 LAeq）和拼界面状态都在麦克风收帧的那一条上做
 * （[MicrophoneSource.frameDispatcher]），不占主线程。
 *
 * 校准偏移按音源分别保存（[SoundCalibration]）：每一帧按它实际来自的音源取偏移，
 * 所以「未处理」打不开、退回「语音识别」时不会用错偏移。存的偏移在后台线程上读出来之后才开始测量。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundLevelViewModel(
    private val microphone: MicrophoneSource?,
    private val calibration: SoundCalibration,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {
    private val active = MutableStateFlow(false)
    private val compare = CompareController()

    /**
     * 录制：每来一帧麦克风（约 20 ms，每秒约 50 行）记一行 LAF 和当时的校准偏移。时间戳用帧自带的
     * `elapsedRealtimeNanos`，所以录制器的时钟也用它。离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 每帧一个，读数线程上复用（录制器会复制）
    private val row = DoubleArray(SoundRecording.COLUMNS.size)

    // 第一帧来了才建（要备好 FFT 的窗和各种缓冲，不占打开页面时的主线程），之后只在收帧的那一条上用；
    // 统计跨越前后台切换保留，对应「这次打开页面」
    private val analyzer by lazy { SoundAnalyzer() }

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

    /**
     * 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。
     * 录制中不能打开校准卡（改偏移会改变读数的含义），见 `SoundLevelScreen`；偏移也写进了每一行。
     */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.SOUND_LEVEL, toolName, SoundRecording.COLUMNS, sourceKey = SoundRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    // ---- 校准 ----

    /** 「对比」：开始测 [CalibrationMath.COMPARE_SECONDS] 秒的 LAeq。 */
    fun startCompare() = compare.start()

    /** 取消对比（点「取消」、关掉校准卡）。 */
    fun cancelCompare() = compare.cancel()

    /** 输入了参照读数：偏移 = 参照 − 测得（夹在 ±15 dB），存下来，回到说明。 */
    fun applyReference(referenceDb: Float) {
        val entry = compare.step.value as? CompareStep.Entry ?: return
        calibration.calibrate(entry.source, referenceDb, entry.nominalDb)
        compare.finish()
    }

    /** 微调当前音源的偏移，正数调高读数。 */
    fun nudgeOffset(deltaDb: Float) {
        val source = currentSource() ?: return
        calibration.nudge(source, deltaDb)
    }

    /** 恢复默认：当前音源的偏移回到 0。 */
    fun resetOffset() {
        val source = currentSource() ?: return
        calibration.reset(source)
    }

    /** 校准作用的音源：在录音时是实际的，否则是预计会用的。 */
    private fun currentSource(): MicAudioSource? =
        (microphone?.status?.value as? MicStatus.Running)?.source ?: microphone?.info?.audioSource

    // 存的偏移读出来之后才订阅：麦克风打开本来就要上百毫秒，读一个小文件只要几毫秒，读数不会先跳一下未校准的值
    private val measurements = combine(active, calibration.loaded) { on, loaded -> on && loaded }
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on && microphone != null) microphone.readings else emptyFlow() }
        // 每一帧带着实际的音源，标称偏移和用户偏移都按它取；
        // 时间戳用来跳过重放的旧帧、发现退到后台造成的断档
        .mapNotNull { frame ->
            val offset = calibration.offset(frame.audioSource)
            // 锁屏、切到别的应用以后，这些帧只有录制还要：照样每帧记一行，只是不算频谱，也不更新没人看的界面状态
            val visible = DisplayFrameClock.foreground?.value != false
            analyzer.userCalibrationDb = offset
            analyzer.spectrumWanted = visible
            val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.audioSource, frame.timestampNanos)
                ?: return@mapNotNull null
            compare.onFrame(analyzer.lastFrameSumOfSquares, analyzer.lastFrameSamples, frame.sampleRateHz, frame.audioSource)
            if (recorder.isRecording) {
                // 数字静音的帧没有读数：LAF 一格留空
                row[0] = result.levelDb?.toDouble() ?: Double.NaN
                row[1] = offset.toDouble()
                recorder.append(row, frame.timestampNanos)
            }
            result.takeIf { visible }
        }

    private val reducer = SoundStateReducer()

    private val calibrationState = combine(calibration.offsets, calibration.loaded, compare.step) { offsets, loaded, step ->
        Triple(offsets, loaded, step)
    }

    /**
     * 从收到一帧到写进这个状态，中间不经过主线程。分析要吃到每一帧（统计、对比的 5 秒 LAeq 都按收到的样本算）：
     * 哪一步要等主线程，主线程一慢，背压就会一路传回麦克风的读线程，那边的缓冲满了就丢帧。
     * 界面自己来取最新的一份，取得慢也只是少看几份。
     */
    val state: StateFlow<SoundLevelUiState> = combine(
        measurements.onStart<SoundMeasurement?> { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        calibrationState,
    ) { m, status, (offsets, loaded, step) ->
        val base = reducer.reduce(m, status, hint = false)
        base.copy(
            calibrationSource = base.audioSource ?: microphone?.info?.audioSource,
            userOffsets = offsets,
            calibrationReady = loaded,
            compare = step,
        )
    }
        // 和跟着声音走的柱子同一拍，画进同一帧
        .onBeat()
        .stateInScreenWhenChanged(viewModelScope, SoundLevelUiState(), microphone?.frameDispatcher ?: Dispatchers.Default)
}

/** 声级计录什么：每帧一行。 */
internal object SoundRecording {
    /** 数据源：麦克风（详情页以后可以据此链到数据源页）。 */
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.MICROPHONE).encode()

    /**
     * 两列：A 计权、Fast 时间计权的声级（已含校准偏移；数字静音的帧留空），和这一帧用的用户校准偏移
     * （没校准为 0）。计权方式写在列名里：这个工具只有 A 计权、Fast 一种。
     */
    val COLUMNS = listOf(
        RecordColumn("laf", "A 计权声级 LAF", "dB(A)"),
        RecordColumn("user_offset", "校准偏移", "dB"),
    )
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
