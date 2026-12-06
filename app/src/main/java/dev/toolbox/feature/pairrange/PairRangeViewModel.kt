package dev.toolbox.feature.pairrange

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
import dev.toolbox.feature.sonar.SonarMath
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

/** 主读数区左上角的状态。 */
enum class PairStatus { READY, STARTING, NOT_HEARD, SEARCHING, RANGING, LOST, LAST }

/**
 * 测量的过程和结果（不含用户设定）。
 *
 * @property running 正在测（麦克风开着、在发声应答）。
 * @property readout 最近一帧的读数；停下后保留。
 * @property zeroX 归零时记下的 x（秒）；只在这次打开页面期间有效，不存盘。
 * @property failure 麦克风打不开或中途断了。
 * @property stopReason 声音那一路不是用户自己停的原因（拔耳机、被抢焦点、打不开）。
 */
data class PairMeasure(
    val running: Boolean = false,
    val readout: PairReadout? = null,
    val zeroX: Double? = null,
    val failure: MicFailure? = null,
    val stopReason: StopReason? = null,
)

/**
 * 双机声学测距的界面状态（纯数据）。
 *
 * @property available 本机有麦克风（目录要求扬声器和麦克风，正常进来时都有）。
 * @property route 声音从哪里出来：在放时是实际路由，没在放时是系统给媒体声音选的设备。
 */
data class PairUiState(
    val available: Boolean = true,
    val tempC: Int = SonarMath.DEFAULT_TEMP_C,
    val measure: PairMeasure = PairMeasure(),
    val route: OutputRoute = OutputRoute.SPEAKER,
) {
    val running: Boolean get() = measure.running
    val readout: PairReadout? get() = measure.readout
    val speed: Double get() = SonarMath.speedOfSound(tempC.toDouble())
    private val recent: List<Double> get() = readout?.recent.orEmpty()
    val distance: Double? get() = PairMath.distance(recent, measure.zeroX, speed)
    val spread: Double? get() = PairMath.spread(recent, speed)
    val snrDb: Double? get() = readout?.snrDb
    val replyErrorSeconds: Double? get() = readout?.replyErrorSeconds
    val zeroed: Boolean get() = measure.zeroX != null
    val canToggleZero: Boolean get() = zeroed || distance != null
    val canColder: Boolean get() = tempC > SonarMath.MIN_TEMP_C
    val canWarmer: Boolean get() = tempC < SonarMath.MAX_TEMP_C

    /** 回应偏差连续超出容差：右上角换成红色「回应不准」。 */
    val replyBad: Boolean get() = running && readout?.replyBad == true

    /** 声音从耳机、蓝牙出来时测不了：两台的麦克风都听不到。 */
    val externalOutput: Boolean get() = route.external

    val status: PairStatus
        get() {
            val r = readout
            return when {
                !running -> if (PairMath.shownMedian(recent) != null) PairStatus.LAST else PairStatus.READY
                r == null -> PairStatus.STARTING
                else -> when (r.phase) {
                    PairPhase.BOOT -> PairStatus.STARTING
                    PairPhase.NOT_HEARD -> PairStatus.NOT_HEARD
                    PairPhase.SEARCHING -> PairStatus.SEARCHING
                    PairPhase.RANGING -> PairStatus.RANGING
                    PairPhase.LOST -> PairStatus.LOST
                }
            }
        }

    /** 在找对方或对方不见了，而本机连着几次来不及应答：说明换成「这台当不了应答的一方」。 */
    val tooSlow: Boolean
        get() = (status == PairStatus.SEARCHING || status == PairStatus.LOST) &&
            (readout?.lateStreak ?: 0) >= PairMath.LATE_STREAK_LIMIT
}

/**
 * 声音那一路停了（[lastStop]）时测量要不要跟着停、显示什么原因：只有正在测、又不是自己点的停，才停并说明原因。
 */
internal fun outputStopReason(lastStop: StopReason?, running: Boolean): StopReason? =
    lastStop?.takeIf { running && it != StopReason.REQUESTED }

/** 点了开始：清掉上一次的读数、失败和停止原因；零点留着（只在这次打开页面期间有效）。 */
internal fun PairMeasure.started(): PairMeasure = copy(running = true, readout = null, failure = null, stopReason = null)

/** 停下：读数留着，页面显示成「上次结果」。 */
internal fun PairMeasure.halted(): PairMeasure = copy(running = false)

/** 麦克风打不开或中途断了：停下并记下原因。 */
internal fun PairMeasure.failed(reason: MicFailure): PairMeasure = halted().copy(failure = reason)

/** 声音那一路自己停了：停下并记下原因。 */
internal fun PairMeasure.outputStopped(reason: StopReason): PairMeasure = halted().copy(stopReason = reason)

/** 新的一帧读数：只在还在测时收下，停下之后迟到的一帧不改「上次结果」。 */
internal fun PairMeasure.withStep(readout: PairReadout): PairMeasure = if (running) copy(readout = readout) else this

/** 点「归零 / 取消归零」：已归零就取消；否则把当前的中位数记成零点（攒够次数之前不变）。 */
internal fun toggledZero(zeroX: Double?, recent: List<Double>): Double? =
    if (zeroX != null) null else PairMath.shownMedian(recent)

/**
 * 双机声学测距。
 *
 * 开始时先订阅麦克风（只在测量期间），收到第一帧真实录音才开始放音（[ReplyGenerator]，经 [AudioOutput]），
 * 确保发出的第一声能被录到。录音逐帧在计算线程上交给 [PairSession]，它决定什么时候发声，
 * 算完当场把帧号交给生成器（不等切回主线程，免得那一帧在等的时候已经渲染过去）。
 * 写法同声呐：丢掉订阅前重放的旧帧，另起协程盯麦克风状态，3 秒没有帧算打不开；
 * 声音那一路自己停了（拔耳机、被抢焦点、打不开）时测量跟着停并说明原因。退到后台、离开页面由页面调用 [stop]。
 *
 * @param microphone 麦克风数据源；本机没有麦克风时为 null（页面显示本机不支持）。
 */
class PairRangeViewModel(context: Context, private val microphone: MicrophoneSource?) : ViewModel() {

    private val output = AudioOutput(context)
    private val tempC = MutableStateFlow(SonarMath.DEFAULT_TEMP_C)
    private val measure = MutableStateFlow(PairMeasure())
    private val base = PairUiState(available = microphone != null)

    val state: StateFlow<PairUiState> = combine(
        tempC,
        measure,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
        output.state,
    ) { t, m, predicted, out ->
        base.copy(tempC = t, measure = m, route = (out as? AudioOutputState.Playing)?.route ?: predicted)
    }.stateInScreen(viewModelScope, base)

    /** 只在主线程上读写。 */
    private var job: Job? = null

    init {
        // 声音那一路自己停了：测量跟着停，说明原因
        viewModelScope.launch {
            output.state.collect { out ->
                val reason = outputStopReason((out as? AudioOutputState.Idle)?.lastStop, running = job != null) ?: return@collect
                halt()
                measure.update { it.outputStopped(reason) }
            }
        }
    }

    /** 开始 / 停止。 */
    fun toggle() {
        if (job != null) stop() else begin()
    }

    /** 麦克风出错后点「重试」：重新开始（重新订阅一次就会重新打开麦克风）。 */
    fun retry() {
        if (job == null) begin()
    }

    /** 立即停止。离开页面、退到后台、权限被收回时页面调用。 */
    fun stop() {
        if (job == null) return
        halt()
    }

    fun toggleZero() = measure.update { it.copy(zeroX = toggledZero(it.zeroX, it.readout?.recent.orEmpty())) }

    fun stepTemp(up: Boolean) =
        tempC.update { (it + if (up) 1 else -1).coerceIn(SonarMath.MIN_TEMP_C, SonarMath.MAX_TEMP_C) }

    private fun begin() {
        val mic = microphone
        if (mic == null) {
            measure.update { it.failed(MicFailure.OPEN_FAILED) }
            return
        }
        measure.update { it.started() }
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
            // 生成器和会话每次新建：上一次排的帧号、量的偏移都不带过来
            val generator = ReplyGenerator(PairMath.chirp(output.sampleRate))
            val session = PairSession()
            val playRate = output.sampleRate
            mic.readings.collect { frame ->
                // 跳过订阅前重放的旧帧
                if (frame.timestampNanos < since) return@collect
                if (!framesSeen) {
                    framesSeen = true
                    output.start(generator)
                }
                val step = withContext(Dispatchers.Default) {
                    // 先读丢掉的帧号再读渲染位置：看到丢了，渲染位置一定已经过了那一帧
                    val dropped = generator.dropped
                    val rendered = generator.renderedUpTo
                    session.push(frame.samples, frame.sampleRateHz, frame.timestampNanos, rendered, dropped, playRate)
                        .also { it.emitAtFrame?.let(generator::schedule) }
                }
                measure.update { it.withStep(step.readout) }
            }
        }
    }

    private fun fail(reason: MicFailure) {
        halt()
        measure.update { it.failed(reason) }
    }

    private fun halt() {
        job?.cancel()
        job = null
        output.stop()
        measure.update { it.halted() }
    }

    override fun onCleared() {
        job?.cancel()
        output.release()
    }

    private companion object {
        const val START_TIMEOUT_MILLIS = 3_000L
    }
}
