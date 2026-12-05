package dev.toolbox.feature.mains

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** 曲线上的一个点：[hz] 是 NaN 时是断点（这一段没有读数，曲线在这里断开）。 */
@Immutable
data class MainsPoint(val timeMillis: Long, val hz: Double)

/**
 * 曲线的历史：每秒的结论来了就记一个点。有读数记读数；没有读数且上一个点不是断点时记一个断点（NaN），
 * 连着几秒没有读数只留一个断点，它的时间跟着最新一秒走。最多留 [capacity] 个点（10 分钟），旧的丢掉。
 *
 * 不是线程安全的：只在分析线程上用，交给界面的是 [snapshot] 拷贝出来的不可变列表。
 */
class MainsHistory(private val capacity: Int = CAPACITY) {
    private val points = ArrayDeque<MainsPoint>()

    /** 收下一个每秒的结论；不是 [MainsFrame.fresh] 的帧忽略。 */
    fun add(frame: MainsFrame) {
        if (!frame.fresh) return
        val timeMillis = frame.timestampNanos / 1_000_000
        val estimate = frame.estimate
        when {
            estimate != null -> push(MainsPoint(timeMillis, estimate.mainsHz))
            points.isEmpty() -> Unit
            points.last().hz.isFinite() -> push(MainsPoint(timeMillis, Double.NaN))
            // 已经断开：断点跟着时间往前挪，曲线右端和一分钟窗口才会继续走，断开前的读数自然滑出去
            else -> points[points.lastIndex] = MainsPoint(timeMillis, Double.NaN)
        }
    }

    fun snapshot(): List<MainsPoint> = points.toList()

    private fun push(point: MainsPoint) {
        points.addLast(point)
        while (points.size > capacity) points.removeFirst()
    }

    companion object {
        /** 10 分钟每秒一个点。 */
        const val CAPACITY = 600
    }
}

/** 分析线程交给界面的一份：最近一帧、到这一帧为止的历史、是按哪个标称频率分析的。 */
@Immutable
class MainsView(val frame: MainsFrame, val history: List<MainsPoint>, val nominalHz: Int)

/** 主读数区的状态标签说哪一句。 */
enum class MainsStatus { NO_SIGNAL, COLLECTING, TRACKING, SINGLE, NONE, CONFLICT }

/** 没有读数时那一行提示说哪一句。 */
enum class MainsHint { NO_SIGNAL, RESTARTED, COLLECTING, NONE, CONFLICT, AMBIGUOUS }

/**
 * 电网频率表的界面状态（纯数据）。
 *
 * @property frame 最近一次分析；还没有、麦克风出错时为 null。
 * @property history 曲线的点（见 [MainsHistory]）。
 * @property failure 麦克风打不开或中途断了。
 */
data class MainsUiState(
    val available: Boolean = true,
    val nominalHz: Int = MainsMath.DEFAULT_NOMINAL_HZ,
    val frame: MainsFrame? = null,
    val history: List<MainsPoint> = emptyList(),
    val failure: MicFailure? = null,
) {
    val estimate: MainsEstimate? get() = frame?.estimate

    /** 读数偏离标称多少（Hz）；没有读数为 null。 */
    val deviationHz: Double? get() = estimate?.let { it.mainsHz - nominalHz }

    /** 最近一分钟读数的最高减最低（Hz）；读数不够、或者眼下没有读数时为 null（和另外两格一起显示「—」）。 */
    val swingHz: Double? get() = if (estimate == null) null else MainsMath.swing(history)

    /** 参照刻度条上的位置；没有读数为 null。 */
    val scalePosition: Float? get() = estimate?.let { MainsMath.scalePosition(it.mainsHz, nominalHz) }

    /** 还要攒几秒才出第一个读数（至少 1）。 */
    val secondsToGo: Int get() = (MainsMath.MIN_SECONDS - (frame?.secondsCollected ?: 0)).coerceAtLeast(1)

    /** [nominalHz] 在 [MainsMath.NOMINALS] 里排第几。 */
    val nominalIndex: Int get() = MainsMath.NOMINALS.indexOf(nominalHz).coerceAtLeast(0)

    val status: MainsStatus
        get() {
            // 静音时分析器把数据清空了，并没有在听，不能说「正在听」
            if (frame?.noSignal == true) return MainsStatus.NO_SIGNAL
            return when (val o = frame?.outcome) {
                null -> MainsStatus.COLLECTING
                is MainsOutcome.Reading ->
                    if (o.estimate.quality == MainsQuality.GOOD) MainsStatus.TRACKING else MainsStatus.SINGLE
                MainsOutcome.Ambiguous -> MainsStatus.SINGLE
                MainsOutcome.None -> MainsStatus.NONE
                MainsOutcome.Conflict -> MainsStatus.CONFLICT
            }
        }

    /** 没有读数时的提示；有读数时为 null（那一行写用到了哪几条谱线）。 */
    val hint: MainsHint?
        get() {
            if (estimate != null) return null
            if (frame?.noSignal == true) return MainsHint.NO_SIGNAL
            return when (frame?.outcome) {
                null -> if (frame?.restarted == true) MainsHint.RESTARTED else MainsHint.COLLECTING
                MainsOutcome.Conflict -> MainsHint.CONFLICT
                MainsOutcome.Ambiguous -> MainsHint.AMBIGUOUS
                MainsOutcome.None, is MainsOutcome.Reading -> MainsHint.NONE
            }
        }
}

/**
 * 「分析结果 + 麦克风状态 + 标称频率」合成界面状态，单元测试覆盖。
 *
 * - 麦克风出错：只给原因。恢复后出错前那一份不再显示，等新的。
 * - 刚换了标称频率、旧的分析还没换下来时，旧标称的那一份不显示。
 *
 * 只在一个线程（主线程）上调用。
 */
internal class MainsStateReducer {
    private var staleView: MainsView? = null

    fun reduce(view: MainsView?, status: MicStatus, nominalHz: Int, available: Boolean = true): MainsUiState {
        val base = MainsUiState(available = available, nominalHz = nominalHz)
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            staleView = view
            return base.copy(failure = failure)
        }
        val v = view?.takeUnless { it === staleView || it.nominalHz != nominalHz } ?: return base
        return base.copy(frame = v.frame, history = v.history)
    }
}

/**
 * 电网频率表。拿到麦克风权限后（页面调用 [setPermitted]）一直在听，主按钮是录制；分析（[MainsAnalyzer]）在 Default 线程上做。
 * 换标称频率就换一个新的分析器、历史清空。
 *
 * 录制：每秒一行（[MainsRecording]），没有读数的秒频率留空。录制中不能换标称频率。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainsViewModel(
    private val microphone: MicrophoneSource?,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val nominal = MutableStateFlow(MainsMath.DEFAULT_NOMINAL_HZ)

    /**
     * 录制器。时间戳用麦克风帧自带的 `elapsedRealtimeNanos`，所以时钟也用它。
     * 离开页面（[onCleared]、页面的 `StopRecordingWhenHidden`）停止并保存。
     */
    val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    init {
        // 麦克风打不开或中途断了：再录下去只是空白，停止并保存已经录下的
        microphone?.let { mic ->
            viewModelScope.launch {
                mic.status.collect { if (it is MicStatus.Failed) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
    }

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 选标称频率（[MainsMath.NOMINALS] 的下标）。录制中忽略：同一条记录里的读数要按同一个标称算。 */
    fun selectNominal(index: Int) {
        if (recorder.state.value.isActive) return
        val hz = MainsMath.NOMINALS.getOrNull(index) ?: return
        nominal.value = hz
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.MAINS_FREQUENCY, toolName, MainsRecording.COLUMNS, sourceKey = MainsRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() {
        recorder.close()
    }

    private val views: Flow<MainsView?> = combine(permitted, nominal) { on, hz -> if (on) hz else null }
        .flatMapLatest { hz -> if (hz != null && microphone != null) analysis(microphone, hz) else flowOf(null) }
        // 分析、历史、录制要吃到每一帧；界面只要最新的一份
        .conflate()
        .flowOn(Dispatchers.Default)

    /**
     * 一次订阅：新的分析器、空的历史。每次（重新）开始先发一个 null。
     * 历史和录制在这里、合并到界面之前做：每秒的结论都经过（[conflate] 在它下游）。
     */
    private fun analysis(mic: MicrophoneSource, nominalHz: Int): Flow<MainsView?> = flow {
        emit(null)
        val analyzer = MainsAnalyzer(nominalHz)
        val history = MainsHistory()
        val row = DoubleArray(MainsRecording.COLUMNS.size)
        mic.readings.collect { reading ->
            val frame = analyzer.process(reading.samples, reading.sampleRateHz, reading.timestampNanos) ?: return@collect
            if (frame.fresh) {
                history.add(frame)
                if (recorder.isRecording) {
                    MainsRecording.fill(frame.estimate, nominalHz, row)
                    recorder.append(row, frame.timestampNanos)
                }
            }
            emit(MainsView(frame, history.snapshot(), nominalHz))
        }
    }

    private val reducer = MainsStateReducer()

    val state: StateFlow<MainsUiState> = combine(
        views.onStart { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        nominal,
    ) { view, status, hz ->
        reducer.reduce(view, status, hz, available = microphone != null)
    }.stateInScreen(viewModelScope, MainsUiState(available = microphone != null))
}
