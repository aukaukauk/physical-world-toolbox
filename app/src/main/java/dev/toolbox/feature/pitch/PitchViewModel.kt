package dev.toolbox.feature.pitch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.onBeat
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart

/** 大读数下面画什么：和标准音差多少，或者最近 10 秒的曲线。顺序即页面上分段的顺序。 */
enum class PitchView { DEVIATION, CURVE }

/**
 * 音高页的界面状态（纯数据）。曲线不在里面：有声音时它每帧都是新的一份，另走 [PitchViewModel.curve]，只有画它的那块收。
 *
 * @property view 大读数下面画什么。
 * @property referenceIndex 参考音高在 [PitchMath.REFERENCE_OPTIONS_HZ] 里的下标。
 * @property reading 当前（或暂停那一刻）的读数；没有时为 null。
 * @property status 没有读数时该说什么。
 * @property traced 最近 10 秒的曲线里有没有点，[window] 是曲线的纵轴。
 * @property stats 中位数和常用范围；有声时长不够时为 null。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」。
 * @property paused 暂停了：麦克风关掉，读数、曲线和统计停在暂停那一刻。
 */
data class PitchUiState(
    val view: PitchView = PitchView.DEVIATION,
    val referenceIndex: Int = 0,
    val reading: PitchReading? = null,
    val status: PitchStatus = PitchStatus.WAITING,
    val traced: Boolean = false,
    val window: CurveWindow = CurveWindow.SPEECH,
    val stats: PitchStats? = null,
    val failure: MicFailure? = null,
    val paused: Boolean = false,
) {
    val referenceHz: Int get() = PitchMath.REFERENCE_OPTIONS_HZ[referenceIndex]

    /** 有没有可以清掉的东西。 */
    val hasData: Boolean get() = stats != null || (paused && reading != null) || traced
}

/** 分析线程交给界面的一份：此刻的读数（刚开始时为 null），和到此刻为止的曲线、统计。 */
internal class PitchUpdate(val output: PitchOutput?, val history: PitchHistorySnapshot)

/**
 * 音高。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每来一帧（20 ms）估计一次基频（[PitchAnalyzer]），
 * 同一份估计交给两边：[PitchTracker] 平滑、防跳，出音名和频率；[PitchHistory] 不平滑，出曲线和统计。
 * 从收采样到拼出界面状态都排在麦克风分帧的那一条上（[MicrophoneSource.frameDispatcher]），一口气做完；内容和上一帧一样
 * （安静、没有明确音高）就到此为止，不叫醒主线程。
 *
 * 暂停时不再订阅麦克风（麦克风随之关闭），读数、曲线留在原处；继续时读数从头来，曲线接着画、统计接着算。
 * 「清空」清掉曲线和统计，暂停着的读数也一起清掉。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PitchViewModel(
    private val microphone: MicrophoneSource?,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val paused = MutableStateFlow(false)
    private val referenceIndex =
        MutableStateFlow(options.int(OptionKey.REFERENCE, default = 0, range = PitchMath.REFERENCE_OPTIONS_HZ.indices))
    private val view = MutableStateFlow(options.choice(OptionKey.VIEW, PitchView.DEVIATION))
    private val clears = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** 曲线和统计。分析线程和「清空」都会碰它，进出都先锁住，见 [withHistory]。 */
    private val history = PitchHistory()

    private val latestCurve = MutableStateFlow(PitchCurve.EMPTY)

    /** 最近 10 秒的音高曲线，纵轴是 [PitchUiState.window]。 */
    val curve: StateFlow<PitchCurve> = latestCurve.asStateFlow()

    /** 最近一次的读数：暂停时退到后台再回来，还显示它。 */
    @Volatile
    private var lastOutput: PitchOutput? = null

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 选参考音高（A4 = 440 / 442 Hz）。 */
    fun selectReference(index: Int) {
        if (index !in PitchMath.REFERENCE_OPTIONS_HZ.indices) return
        referenceIndex.value = index
        options.put(OptionKey.REFERENCE, index)
    }

    fun selectView(value: PitchView) {
        view.value = value
        options.put(OptionKey.VIEW, value)
    }

    fun togglePause() {
        paused.value = !paused.value
    }

    fun clear() {
        clears.tryEmit(Unit)
    }

    private val listening = combine(active, paused) { on, p -> on && !p }.distinctUntilChanged()

    private val analysis: Flow<PitchUpdate> = listening
        .flatMapLatest { on -> if (on && microphone != null) analyze(microphone) else emptyFlow() }

    /** 一次订阅：新的分析器和跟踪器，曲线沿用；先发一份没有读数的，免得接着显示上一次的读数。 */
    private fun analyze(mic: MicrophoneSource): Flow<PitchUpdate> = flow {
        emit(update(null))
        val analyzer = PitchAnalyzer()
        val tracker = PitchTracker()
        mic.readings.collect { frame ->
            tracker.referenceHz = PitchMath.REFERENCE_OPTIONS_HZ[referenceIndex.value].toDouble()
            val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.audioSource, frame.timestampNanos)
            if (result != null) {
                val snapshot = withHistory { update(result) }
                emit(PitchUpdate(tracker.update(result).also { lastOutput = it }, snapshot))
            }
        }
    }

    private fun update(output: PitchOutput?): PitchUpdate {
        lastOutput = output
        return PitchUpdate(output, withHistory { snapshot() })
    }

    /** 锁住曲线和统计取一份，曲线也在锁里交出去：分析和「清空」撞在一起时，[curve] 不会倒回清空前的样子。 */
    private inline fun withHistory(take: PitchHistory.() -> PitchHistorySnapshot): PitchHistorySnapshot =
        synchronized(history) { history.take().also { latestCurve.value = it.curve } }

    private val updates: Flow<PitchUpdate> = merge(
        analysis,
        clears.map {
            synchronized(history) { history.clear() }
            update(lastOutput.takeUnless { paused.value })
        },
    )
        .onStart { emit(update(lastOutput.takeIf { paused.value })) }

    private val reducer = PitchStateReducer()

    val state: StateFlow<PitchUiState> = combine(
        updates,
        microphone?.status ?: flowOf(MicStatus.Idle),
        combine(view, referenceIndex, ::Pair),
        paused,
    ) { update, status, (view, reference), p -> reducer.reduce(update, status, view, reference, p) }
        // 和正在滑动的圆点同一拍，画进同一帧
        .onBeat()
        .stateInScreenWhenChanged(
            viewModelScope,
            PitchUiState(view = view.value, referenceIndex = referenceIndex.value),
            on = microphone?.frameDispatcher ?: Dispatchers.Default,
        )
}

/**
 * 「最近一份分析结果 + 麦克风状态 + 页面上的选择」合成界面状态。有状态（记着出错时的那次读数），单元测试覆盖。
 *
 * - 暂停：显示暂停那一刻的读数（换了参考音高就按新参考重新取音名），不看麦克风状态。
 * - 麦克风出错：只给原因，不给读数。恢复后出错前那次读数不再显示，等新的。
 */
internal class PitchStateReducer {
    private var staleOutput: PitchOutput? = null

    fun reduce(update: PitchUpdate, status: MicStatus, view: PitchView, referenceIndex: Int, paused: Boolean): PitchUiState {
        val base = PitchUiState(view = view, referenceIndex = referenceIndex, paused = paused)
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null && !paused) {
            staleOutput = update.output
            return base.copy(failure = failure)
        }
        val fresh = update.output?.takeUnless { it === staleOutput }
        val reading = if (paused) fresh?.reading?.withReference(base.referenceHz.toDouble()) else fresh?.reading
        return base.copy(
            reading = reading,
            status = fresh?.status ?: PitchStatus.WAITING,
            traced = update.history.curve.traced,
            window = update.history.window,
            stats = update.history.stats,
        )
    }
}
