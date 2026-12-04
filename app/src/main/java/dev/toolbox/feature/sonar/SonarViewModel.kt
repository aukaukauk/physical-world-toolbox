package dev.toolbox.feature.sonar

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 在测吗、怎么测。 */
enum class SonarMode { IDLE, CONTINUOUS, SINGLE }

/** 主读数区左上角的状态。 */
enum class SonarStatus { READY, STARTING, MEASURING, LAST_RESULT, NOT_HEARD, NO_ECHO }

/**
 * 测量的结果和过程（不含用户设定）。
 *
 * @property lastPing 最近一声的结果（状态用）。
 * @property trace 最近一次听到自己声音时的回波图（没听到时保留上一张，不闪）。
 * @property delaySeconds 最近一个可信的回波延迟；距离按当前气温从它换算，改气温立即重算。
 * @property recent 最近几次可信的回波延迟（连续测量时每声一个，「发一次」每次一个）。
 * @property failure 麦克风打不开或中途断了。
 * @property stopReason 声音那一路不是用户自己停的原因（拔耳机、被抢焦点、打不开）。
 */
data class SonarMeasure(
    val mode: SonarMode = SonarMode.IDLE,
    val lastPing: PingResult? = null,
    val trace: EchoTrace? = null,
    val delaySeconds: Double? = null,
    val recent: List<Double> = emptyList(),
    val failure: MicFailure? = null,
    val stopReason: StopReason? = null,
)

/** 声呐测距的界面状态（纯数据）。 */
data class SonarUiState(
    val tempC: Int = SonarMath.DEFAULT_TEMP_C,
    val measure: SonarMeasure = SonarMeasure(),
    val route: OutputRoute = OutputRoute.SPEAKER,
) {
    val mode: SonarMode get() = measure.mode
    val measuring: Boolean get() = mode != SonarMode.IDLE
    val speed: Double get() = SonarMath.speedOfSound(tempC.toDouble())
    val distance: Double? get() = measure.delaySeconds?.let { SonarMath.distance(it, speed) }
    val recentMedian: Double? get() = SonarMath.median(measure.recent)?.let { SonarMath.distance(it, speed) }
    val snrDb: Double? get() = measure.lastPing?.snrDb
    val canColder: Boolean get() = tempC > SonarMath.MIN_TEMP_C
    val canWarmer: Boolean get() = tempC < SonarMath.MAX_TEMP_C

    /** 声音从耳机、蓝牙出来时测不了：麦克风听不到。 */
    val externalOutput: Boolean get() = route.external

    val status: SonarStatus
        get() {
            val ping = measure.lastPing
            return when {
                measuring && ping == null -> SonarStatus.STARTING
                ping != null && !ping.heard -> SonarStatus.NOT_HEARD
                ping != null && ping.delaySeconds == null -> SonarStatus.NO_ECHO
                measuring -> SonarStatus.MEASURING
                measure.delaySeconds != null -> SonarStatus.LAST_RESULT
                else -> SonarStatus.READY
            }
        }
}

/**
 * 声呐测距。
 *
 * 开始测量时先订阅麦克风（[MicrophoneSource]，只在测量期间订阅），收到第一帧（麦克风真的在录了）才开始发声，
 * 每 0.25 s 一声 chirp（[PingGenerator]，经 [AudioOutput]）。录音逐帧交给 [EchoDetector]，
 * 每凑齐一声的窗口出一个 [PingResult]。录音断档（[StreamGapDetector]）时检测器从头再来。
 *
 * 「发一次」连发 [SonarMath.SINGLE_PINGS] 声，取可信回波的中位数，然后自动停。
 * 麦克风打不开、拔耳机、被别的 app 抢走音频焦点时停下并说明原因。退到后台、离开页面由页面调用 [stop]。
 *
 * @param microphone 麦克风数据源；本机没有麦克风时为 null（目录里声呐要求有麦克风，正常进不来）。
 */
class SonarViewModel(context: Context, private val microphone: MicrophoneSource?) : ViewModel() {

    private val output = AudioOutput(context)
    private val tempC = MutableStateFlow(SonarMath.DEFAULT_TEMP_C)
    private val measure = MutableStateFlow(SonarMeasure())

    val state: StateFlow<SonarUiState> = combine(
        tempC,
        measure,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
        output.state,
    ) { t, m, predicted, out ->
        SonarUiState(tempC = t, measure = m, route = (out as? AudioOutputState.Playing)?.route ?: predicted)
    }.stateInScreen(viewModelScope, SonarUiState())

    /** 只在主线程上读写。 */
    private var job: Job? = null

    init {
        // 声音那一路自己停了：测量跟着停，说明原因
        viewModelScope.launch {
            output.state.collect { out ->
                val reason = (out as? AudioOutputState.Idle)?.lastStop ?: return@collect
                if (reason != StopReason.REQUESTED && job != null) {
                    halt()
                    measure.update { it.copy(stopReason = reason) }
                }
            }
        }
    }

    /** 开始 / 停止连续测量。 */
    fun toggle() {
        if (job != null) stop() else begin(SonarMode.CONTINUOUS)
    }

    /** 发一次（连发几声取中位数）。正在测时不响应。 */
    fun pingOnce() {
        if (job == null) begin(SonarMode.SINGLE)
    }

    /** 麦克风出错后点「重试」：重新开始测量（重新订阅一次就会重新打开麦克风）。 */
    fun retry() {
        if (job == null) begin(SonarMode.CONTINUOUS)
    }

    /** 立即停止。离开页面、退到后台时页面调用。 */
    fun stop() {
        if (job == null) return
        halt()
    }

    fun stepTemp(up: Boolean) =
        tempC.update { (it + if (up) 1 else -1).coerceIn(SonarMath.MIN_TEMP_C, SonarMath.MAX_TEMP_C) }

    private fun begin(mode: SonarMode) {
        val mic = microphone
        if (mic == null) {
            measure.update { it.copy(failure = MicFailure.OPEN_FAILED) }
            return
        }
        measure.update { it.copy(mode = mode, lastPing = null, failure = null, stopReason = null) }
        val single = mode == SonarMode.SINGLE
        job = viewModelScope.launch {
            val since = SystemClock.elapsedRealtimeNanos()
            var framesSeen = false
            // 麦克风状态：订阅之后见到过「正在打开 / 在录」，再变成失败才算这一次失败（之前留下的失败不算）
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
            val session = Session(single)
            var startedAt = 0L
            mic.readings.collect { frame ->
                // 跳过订阅前重放的旧帧
                if (frame.timestampNanos < since) return@collect
                if (!framesSeen) {
                    framesSeen = true
                    startedAt = frame.timestampNanos
                    output.start(PingGenerator(output.sampleRate, if (single) SonarMath.SINGLE_PINGS else Int.MAX_VALUE))
                }
                val results = withContext(Dispatchers.Default) { session.push(frame.samples, frame.sampleRateHz, frame.timestampNanos) }
                results.forEach(::onPing)
                if (single && (session.heard >= SonarMath.SINGLE_PINGS || frame.timestampNanos - startedAt > SINGLE_TIMEOUT_NANOS)) {
                    finishSingle(session.delays)
                }
            }
        }
    }

    private fun onPing(result: PingResult) {
        measure.update { m ->
            val delay = result.delaySeconds
            m.copy(
                lastPing = result,
                trace = result.trace ?: m.trace,
                delaySeconds = if (m.mode == SonarMode.CONTINUOUS) delay ?: m.delaySeconds else m.delaySeconds,
                recent = if (m.mode == SonarMode.CONTINUOUS && delay != null) (m.recent + delay).takeLast(SonarMath.RECENT) else m.recent,
            )
        }
    }

    /** 「发一次」收齐了（或超时）：可信回波取中位数，停。 */
    private fun finishSingle(delays: List<Double>) {
        val median = SonarMath.median(delays)
        halt()
        measure.update { m ->
            m.copy(
                delaySeconds = median ?: m.delaySeconds,
                recent = if (median != null) (m.recent + median).takeLast(SonarMath.RECENT) else m.recent,
                // 这几声都没找到回波时，状态停在「没找到回波」或「没听到」；找到了就以结果为准
                lastPing = if (median != null) m.lastPing?.copy(delaySeconds = median) else m.lastPing,
            )
        }
    }

    private fun fail(reason: MicFailure) {
        halt()
        measure.update { it.copy(failure = reason) }
    }

    private fun halt() {
        job?.cancel()
        job = null
        output.stop()
        measure.update { it.copy(mode = SonarMode.IDLE) }
    }

    override fun onCleared() {
        job?.cancel()
        output.release()
    }

    /**
     * 一次测量里的录音处理（在计算线程上跑，一次只有一个调用）。
     * 刚开始、还没发声或还没传到麦克风的那几个窗口没听到是正常的：第一次听到之前、开头 1 s 内的「没听到」不报。
     */
    private class Session(private val single: Boolean) {
        private var detector: EchoDetector? = null
        private var rate = 0
        private val gaps = StreamGapDetector()
        private var waitedNanos = 0L
        private var anyHeard = false

        /** 听到了几声。 */
        var heard = 0
            private set

        /** 这次测量里可信的回波延迟（「发一次」用）。 */
        val delays = mutableListOf<Double>()

        fun push(samples: FloatArray, sampleRate: Int, timestampNanos: Long): List<PingResult> {
            val d = detector?.takeIf { rate == sampleRate } ?: EchoDetector(sampleRate).also {
                detector = it
                rate = sampleRate
                gaps.reset()
            }
            if (!gaps.accept(timestampNanos, samples.size, sampleRate)) d.reset()
            waitedNanos += samples.size * 1_000_000_000L / sampleRate
            return d.push(samples).filter { r ->
                if (r.heard) {
                    anyHeard = true
                    heard++
                    r.delaySeconds?.let(delays::add)
                }
                // 「发一次」只关心它那几声，之后的静音窗口不报
                r.heard || (anyHeard && !single) || (!anyHeard && waitedNanos > QUIET_START_NANOS)
            }
        }
    }

    private companion object {
        const val START_TIMEOUT_MILLIS = 3_000L
        const val QUIET_START_NANOS = 1_000_000_000L

        /** 「发一次」最多等这么久：前导 0.1 s + 3 声 0.75 s + 最后一个窗口和录音延迟。 */
        const val SINGLE_TIMEOUT_NANOS = 1_800_000_000L
    }
}
