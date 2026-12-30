package dev.toolbox.feature.audiocheck

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.outputRouteOrLast
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 硬件体检「声音」那一栏的界面状态（纯数据）。
 *
 * @property hardware 系统声明的声学硬件；还在读时为 null。
 * @property recordSource 录音实际用的音源（「未处理」「语音识别」）；本机没有麦克风为 null。
 * @property route 声音现在会从哪里出来；外接时测不了。
 * @property hasMicrophone 本机有麦克风数据源。
 */
data class AudioCheckUiState(
    val hardware: AcousticHardware? = null,
    val recordSource: String? = null,
    val measure: CheckMeasure = CheckMeasure(),
    val route: OutputRoute = OutputRoute.SPEAKER,
    val hasMicrophone: Boolean = true,
) {
    val measuring: Boolean get() = measure.measuring
    val result: ResponseResult? get() = measure.result

    /** 声音从耳机、蓝牙出来时测不了：麦克风听不到。 */
    val externalOutput: Boolean get() = route.external

    /** 主按钮能不能点：测量中总能点（停止）；没在测时要有麦克风、声音从手机自己出来。 */
    val canToggle: Boolean get() = measuring || (hasMicrophone && !externalOutput)
}

/**
 * 硬件体检的「声音」那一栏。
 *
 * 进页面在 IO 线程上读一次系统的声学硬件信息（[AcousticHardwareReader]）。点「测量频响」时：
 * 先订阅麦克风、丢掉订阅前重放的旧帧，收到第一帧才放扫频（[CheckSweepGenerator]），录音逐帧交给
 * [MeasureSession]，收满后算出结论。麦克风打不开、录音断档、拔插耳机、被抢焦点时中止并说明原因。
 * 退到后台、离开页面由页面调用 [stop]。测成的结果存一份（[SoundCheckStore]），下次进来直接显示。
 *
 * @param microphone 麦克风数据源；本机没有麦克风时为 null。
 */
class AudioCheckViewModel(
    context: Context,
    private val microphone: MicrophoneSource?,
    private val store: SoundCheckStore,
) : ViewModel() {

    private val output = AudioOutput(context)
    private val reader = AcousticHardwareReader(context)
    private val hardware = MutableStateFlow<AcousticHardware?>(null)
    private val recordSource = MutableStateFlow(microphone?.info?.audioSourceName)
    private val _measure = MutableStateFlow(CheckMeasure(restored = false))

    /**
     * 测量的过程和结果，和 [state] 里的是同一份。单独给出来：[state] 等转场走完才有内容，
     * 存着的结果要跟页面一起出现，不能转场完了再展开。
     */
    val measure: StateFlow<CheckMeasure> = _measure.asStateFlow()

    val state: StateFlow<AudioCheckUiState> = combine(
        hardware,
        recordSource,
        measure,
        outputRouteOrLast(context),
        output.state,
    ) { hw, source, m, predicted, out ->
        AudioCheckUiState(
            hardware = hw,
            recordSource = source,
            measure = m,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            hasMicrophone = microphone != null,
        )
    }.stateInScreen(viewModelScope, AudioCheckUiState(hasMicrophone = microphone != null))

    /** 只在主线程上读写。 */
    private var job: Job? = null

    /** 只在主线程上读写。 */
    private var reading: Job? = null

    /** 只在主线程上读写。 */
    private var reloadPending = false

    init {
        loadHardware()
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { store.load() }
            _measure.update { it.restored(saved) }
        }
        viewModelScope.launch {
            output.state.collect { out ->
                if (job == null) return@collect
                when (out) {
                    // 声音那一路自己停了：测量跟着停，说明原因
                    is AudioOutputState.Idle -> {
                        val reason = out.lastStop
                        if (reason != null && reason != StopReason.REQUESTED) {
                            halt()
                            _measure.update { it.outputStopped(reason) }
                        }
                    }
                    // 播放中改从耳机、蓝牙出去：输出自己不会停，这边中止
                    is AudioOutputState.Playing -> if (out.route.external) {
                        halt()
                        _measure.update { it.routeChanged(out.route) }
                    }
                    AudioOutputState.Starting -> Unit
                }
            }
        }
    }

    /** 开始 / 停止测频响。 */
    fun toggle() {
        if (job != null) stop() else begin()
    }

    /** 麦克风出错后点「重试」：重新测一次（重新订阅会重新打开麦克风）。条件和主按钮一样，外接输出时不开始。 */
    fun retry() {
        if (job == null && state.value.canToggle) begin()
    }

    /** 立即停止。离开页面、退到后台、权限被收回时页面调用。 */
    fun stop() {
        if (job == null) return
        halt()
        _measure.update { it.stopped() }
    }

    /** 麦克风清单读不到或是空表时再读一次（权限刚拿到时页面调用：接口要不要权限文档没写）。 */
    fun reloadHardware() {
        val current = hardware.value
        if (current == null || reading?.isActive == true) {
            // 还在读第一次：读完了如果没读到再补一次
            reloadPending = true
            return
        }
        if (current.microphonesMissing) loadHardware()
    }

    private fun loadHardware() {
        if (reading?.isActive == true) return
        reading = viewModelScope.launch {
            var hw = withContext(Dispatchers.IO) { reader.read() }
            if (reloadPending && hw.microphonesMissing) hw = withContext(Dispatchers.IO) { reader.read() }
            reloadPending = false
            hardware.value = hw
        }
    }

    private fun begin() {
        val mic = microphone
        if (mic == null) {
            _measure.update { it.micFailed(MicFailure.OPEN_FAILED) }
            return
        }
        if (reader.mediaVolumeIsZero()) {
            _measure.update { it.volumeZero() }
            return
        }
        _measure.update { it.started() }
        job = viewModelScope.launch {
            val since = SystemClock.elapsedRealtimeNanos()
            var framesSeen = false
            // 麦克风状态：订阅之后见到过「正在打开 / 在录」，再变成失败才算这一次失败
            launch {
                var live = false
                mic.status.collect { s ->
                    when (s) {
                        is MicStatus.Opening, is MicStatus.Running -> live = true
                        is MicStatus.Failed -> if (live) fail(s.reason)
                        MicStatus.Idle -> Unit
                    }
                }
            }
            // 迟迟没有录音（打开失败但状态没变化）：也算打不开
            launch {
                delay(START_TIMEOUT_MILLIS)
                if (!framesSeen) fail((mic.status.value as? MicStatus.Failed)?.reason ?: MicFailure.OPEN_FAILED)
            }
            val session = MeasureSession()
            // 后台录制还占着断了的麦克风时，重新订阅拿到的是同一份，要叫它重开；没断时什么也不做
            mic.retry()
            mic.readings.collect { frame ->
                // 跳过订阅前重放的旧帧
                if (frame.timestampNanos < since) return@collect
                if (!framesSeen) {
                    framesSeen = true
                    output.gain = AudioLevel.dbToGain(CheckSweepGenerator.OUTPUT_DB)
                    output.start(CheckSweepGenerator(output.sampleRate))
                }
                when (withContext(Dispatchers.Default) { session.push(frame.samples, frame.sampleRateHz, frame.timestampNanos) }) {
                    SessionStep.CONTINUE -> Unit
                    SessionStep.GAP -> {
                        halt()
                        _measure.update { it.gap() }
                    }
                    SessionStep.DONE -> {
                        // 先停声，再算（算要一会儿，不该让扫频之后的静音一直占着音频焦点）
                        output.stop()
                        val outcome = withContext(Dispatchers.Default) { session.finish() }
                        (outcome as? ResponseOutcome.Measured)?.result?.let {
                            Log.i(TAG, "gated=${it.gated} agree=${it.agree} delayWindows=${it.delayWindows} clipped=${it.clipped}")
                        }
                        halt()
                        _measure.update { it.finished(outcome) }
                        if (outcome is ResponseOutcome.Measured) {
                            viewModelScope.launch(Dispatchers.IO) { store.save(outcome.result) }
                        }
                    }
                }
            }
        }
    }

    private fun fail(reason: MicFailure) {
        halt()
        _measure.update { it.micFailed(reason) }
    }

    /** 停掉测量（协程、声音），刷新录音音源的名字。状态由调用方接着写。 */
    private fun halt() {
        job?.cancel()
        job = null
        output.stop()
        recordSource.value = microphone?.info?.audioSourceName
    }

    override fun onCleared() {
        job?.cancel()
        output.release()
    }

    private companion object {
        const val TAG = "AudioCheck"
        const val START_TIMEOUT_MILLIS = 3_000L
    }
}
