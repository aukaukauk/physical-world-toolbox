package dev.toolbox.feature.timegrapher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlin.math.roundToInt

/**
 * 校表仪的界面状态。
 *
 * @property listening 用户点了「开始测量」，并且有麦克风权限。
 * @property snapshot 测量中最近一帧的样子；没在测时为 null。
 * @property last 最近一次测量里最后一个有结果的分析；停下以后显示它。
 * @property bphIndex 节拍选项：0 是自动，其余见 [TimegrapherViewModel.BPH_OPTIONS]。
 * @property liftAngle 提升角（度），算摆幅用。
 * @property interrupted 这次测量中麦克风断过，之前听到的嘀嗒声清掉了。
 */
data class TimegrapherUiState(
    val listening: Boolean = false,
    val available: Boolean = true,
    val snapshot: TimegrapherSnapshot? = null,
    val last: TickAnalysis? = null,
    val bphIndex: Int = 0,
    val liftAngle: Int = TimegrapherMath.DEFAULT_LIFT_ANGLE.roundToInt(),
    val interrupted: Boolean = false,
    val failure: MicFailure? = null,
) {
    /** 现在显示的分析：测量中是最新的（可能暂时没有），停下后是最后一个有结果的。 */
    val analysis: TickAnalysis? get() = if (listening) snapshot?.analysis else last

    /** 手动选的摆频；自动时为 null。 */
    val nominalBph: Int? get() = TimegrapherViewModel.BPH_OPTIONS.getOrNull(bphIndex)
}

/**
 * 校表仪。点「开始测量」后（并且有麦克风权限）订阅麦克风，用一个新的 [TimegrapherEngine] 一直听，
 * 每 0.5 s 用最近 15 s 的嘀嗒声分析一次。节拍选项、提升角随时可以改，下一次分析就用上。
 * 处理在 Default 线程上逐帧做，界面只拿最新的（conflate）。停止、离开页面、退到后台时麦克风关闭。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TimegrapherViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val running = MutableStateFlow(false)
    private val bphIndex = MutableStateFlow(0)
    private val liftAngle = MutableStateFlow(TimegrapherMath.DEFAULT_LIFT_ANGLE.roundToInt())
    private val last = MutableStateFlow<TickAnalysis?>(null)
    private val interrupted = MutableStateFlow(false)

    // 处理线程每次分析时读
    @Volatile
    private var nominal: Int? = null

    @Volatile
    private var lift: Double = TimegrapherMath.DEFAULT_LIFT_ANGLE

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    fun toggle() {
        if (running.value) {
            stop()
        } else if (microphone != null) {
            interrupted.value = false
            last.value = null
            running.value = true
        }
    }

    fun stop() {
        running.value = false
    }

    fun retry() {
        microphone?.retry()
    }

    fun selectBph(index: Int) {
        val i = index.coerceIn(0, BPH_OPTIONS.lastIndex)
        nominal = BPH_OPTIONS[i]
        bphIndex.value = i
    }

    fun increaseLiftAngle() = setLiftAngle(liftAngle.value + 1)

    fun decreaseLiftAngle() = setLiftAngle(liftAngle.value - 1)

    private fun setLiftAngle(value: Int) {
        val v = value.coerceIn(TimegrapherMath.MIN_LIFT_ANGLE.toInt(), TimegrapherMath.MAX_LIFT_ANGLE.toInt())
        lift = v.toDouble()
        liftAngle.value = v
    }

    /** 处理线程上调用。 */
    private fun onSnapshot(s: TimegrapherSnapshot) {
        if (s.interrupted) interrupted.value = true
        s.analysis?.let {
            last.value = it
            interrupted.value = false
        }
    }

    private val snapshots: Flow<TimegrapherSnapshot?> = combine(permitted, running) { p, r -> p && r }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on || microphone == null) {
                flowOf(null)
            } else {
                val engine = TimegrapherEngine(nominalBph = { nominal }, liftAngle = { lift })
                microphone.readings
                    .mapNotNull { frame -> engine.process(frame.samples, frame.sampleRateHz, frame.timestampNanos)?.also(::onSnapshot) }
                    .onStart<TimegrapherSnapshot?> { emit(null) }
            }
        }
        .conflate()
        .flowOn(Dispatchers.Default)

    private val settings = combine(permitted, running, bphIndex, liftAngle) { p, r, b, l -> Settings(p && r, b, l) }

    private data class Settings(val listening: Boolean, val bphIndex: Int, val liftAngle: Int)

    val state: StateFlow<TimegrapherUiState> = combine(
        snapshots,
        settings,
        last,
        interrupted,
        microphone?.status ?: flowOf(MicStatus.Idle),
    ) { snapshot, s, lastAnalysis, broke, status ->
        val failure = if (s.listening) (status as? MicStatus.Failed)?.reason else null
        TimegrapherUiState(
            listening = s.listening,
            available = microphone != null,
            snapshot = if (s.listening && failure == null) snapshot else null,
            last = lastAnalysis,
            bphIndex = s.bphIndex,
            liftAngle = s.liftAngle,
            interrupted = s.listening && broke,
            failure = failure,
        )
    }.stateInScreen(viewModelScope, TimegrapherUiState(available = microphone != null))

    companion object {
        /** 节拍选项（与页面上的「自动 / 21600 / 28800」一一对应），null 是自动。 */
        val BPH_OPTIONS: List<Int?> = listOf(null, 21_600, 28_800)
    }
}
