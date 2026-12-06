package dev.toolbox.feature.tacho

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.sound.SoundMath
import dev.toolbox.feature.spectrum.FrequencyAxis
import dev.toolbox.feature.spectrum.SpectrumMath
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
import kotlinx.coroutines.flow.update

/** 用户点了一条谱线（[hz]，null 回到自动）。[id] 每次点都加一，同一个频率点两次也看得出是两次。 */
data class LineRequest(val id: Int, val hz: Double?)

/**
 * 用户的设置。
 *
 * @property held 「锁定读数」：保留锁定那一刻的谱线和候选表，新来的频谱不再改它们。种类和数值照样能改，换算跟着变。
 * @property request 最近一次点谱线；还没点过为 null。
 */
data class TachoSettings(
    val kind: TachoKind = TachoKind.BLADES,
    val count: Int = 1,
    val held: Boolean = false,
    val request: LineRequest? = null,
)

/** 主读数区的状态标签说哪一句。 */
enum class TachoStatus { NO_SIGNAL, FILLING, AUTO, MANUAL, NONE, LOST, HELD }

/** 没有读数时那一行提示说哪一句。 */
enum class TachoHint { NO_SIGNAL, FILLING, NONE, LOST, SEARCHING }

/**
 * 声学转速表的界面状态（纯数据）。
 *
 * @property frame 正在显示的那次分析；锁定时是锁定那一刻的。还没有、麦克风出错时为 null。
 * @property picked 读数跟的谱线；没有时为 null。
 * @property manual 读数跟的是用户点的谱线（不是自动选的）。
 * @property lost 用户点的谱线丢了。
 * @property failure 麦克风打不开或中途断了。
 * @property nyquistHz 频谱柱横轴的上限；还没有数据时按预计的采样率。
 */
data class TachoUiState(
    val available: Boolean = true,
    val kind: TachoKind = TachoKind.BLADES,
    val count: Int = 1,
    val held: Boolean = false,
    val frame: TachoFrame? = null,
    val picked: SpectralLine? = null,
    val manual: Boolean = false,
    val lost: Boolean = false,
    val failure: MicFailure? = null,
    val nyquistHz: Float = DEFAULT_NYQUIST_HZ,
) {
    val eventsPerRev: Double get() = TachoMath.eventsPerRev(kind, count)

    /** 读数（转每分）；没有谱线可跟时为 null。 */
    val rpm: Double? get() = picked?.let { TachoMath.rpm(it.frequencyHz, eventsPerRev) }

    /** 一个 bin 折成多少转每分；还没有频谱时为 null。 */
    val stepRpm: Double? get() = frame?.binHz?.takeIf { it > 0.0 }?.let { TachoMath.stepRpm(it, eventsPerRev) }

    val lines: List<SpectralLine> get() = frame?.lines.orEmpty()

    /** 读数跟的谱线落在柱状图的哪一根；没有为 −1。 */
    val pickedBand: Int
        get() {
            val p = picked ?: return -1
            val f = frame ?: return -1
            return SpectrumMath.bandOf(p.frequencyHz.toFloat(), SpectrumMath.bandEdges(FrequencyAxis.LOG, f.nyquistHz))
        }

    val status: TachoStatus
        get() = when {
            held -> TachoStatus.HELD
            manual && lost -> TachoStatus.LOST
            // 静音时分析器把缓冲清空了，并没有在攒，不能说「正在听」
            frame?.noSignal == true -> TachoStatus.NO_SIGNAL
            frame?.ready != true -> TachoStatus.FILLING
            manual -> TachoStatus.MANUAL
            picked != null -> TachoStatus.AUTO
            else -> TachoStatus.NONE
        }

    /** 没有读数时的提示；有读数时为 null。 */
    val hint: TachoHint?
        get() = when {
            picked != null -> null
            manual && lost -> TachoHint.LOST
            frame?.noSignal == true -> TachoHint.NO_SIGNAL
            frame?.ready != true -> TachoHint.FILLING
            manual -> TachoHint.SEARCHING
            else -> TachoHint.NONE
        }

    /** 「锁定读数」能不能点：已锁定时总能松开；没锁定时要有读数，否则锁住的只是一个空白。 */
    val canToggleHold: Boolean get() = held || picked != null

    /** 这一条是不是读数跟的那条。 */
    fun isPicked(line: SpectralLine): Boolean = picked == line

    /**
     * 点了 [line] 之后该跟哪条：点的正是手动选定的那条时回到自动（null），否则锁定它的频率。
     * 要用画出这一行的那份状态来判断：谱线的频率每次分析都会挪一点，换成更新的状态就认不出是同一条了。
     */
    fun selectionFor(line: SpectralLine): Double? = if (manual && isPicked(line)) null else line.frequencyHz

    companion object {
        const val DEFAULT_NYQUIST_HZ = 24_000f
    }
}

/**
 * 「最近一次分析 + 麦克风状态 + 设置」合成界面状态。跟线（[LineFollower]）和锁定都在这里，单元测试覆盖。
 *
 * - 每次来了新的分析（按对象判断，设置变了不算）且平均够了，交给跟线器选一条；没平均够时不选、也不算丢。
 *   没平均够（重新开始攒、静音）或者数据断了，都算分析断过（[LineFollower.interrupt]）。
 * - 用户点谱线（[TachoSettings.request] 换了）：马上在当前这批谱线上重选，不用等下一次分析。
 * - 锁定：记下锁定那一刻的分析和选中的线，之后的分析只记不用；松开后等下一次分析。锁定期间也算分析断过。
 * - 麦克风出错：只给原因。恢复后出错前那一次分析不再显示，等新的。
 *
 * 只在一个线程（主线程）上调用。
 */
internal class TachoStateReducer {
    private val follower = LineFollower()
    private var lastFrame: TachoFrame? = null
    private var staleFrame: TachoFrame? = null
    private var lastRequestId: Int? = null
    private var live = View.EMPTY
    private var frozen: View? = null

    private data class View(val frame: TachoFrame?, val picked: SpectralLine?, val manual: Boolean, val lost: Boolean) {
        companion object {
            val EMPTY = View(null, null, manual = false, lost = false)
        }
    }

    fun reduce(
        frame: TachoFrame?,
        status: MicStatus,
        settings: TachoSettings,
        available: Boolean = true,
        fallbackNyquistHz: Float = TachoUiState.DEFAULT_NYQUIST_HZ,
    ): TachoUiState {
        val request = settings.request
        val reselect = request != null && request.id != lastRequestId
        if (request != null && reselect) {
            lastRequestId = request.id
            follower.select(request.hz)
        }
        val base = TachoUiState(
            available = available,
            kind = settings.kind,
            count = settings.count,
            held = settings.held,
            nyquistHz = fallbackNyquistHz,
        )
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            staleFrame = frame
            return base.copy(failure = failure)
        }
        if (!settings.held) {
            frozen = null
        } else {
            if (frozen == null) frozen = live
            follower.interrupt()
        }
        val fresh = frame?.takeUnless { it === staleFrame }
        if (fresh !== lastFrame || reselect) {
            lastFrame = fresh
            if (!settings.held) live = observe(fresh)
        }
        val v = frozen ?: live
        return base.copy(
            frame = v.frame,
            picked = v.picked,
            manual = v.manual,
            lost = v.lost,
            nyquistHz = v.frame?.nyquistHz?.takeIf { it > 0f } ?: fallbackNyquistHz,
        )
    }

    private fun observe(frame: TachoFrame?): View {
        if (frame == null || !frame.ready) {
            follower.interrupt()
            return View(frame, null, follower.manual, follower.lost)
        }
        return View(frame, follower.pick(frame.lines), follower.manual, follower.lost)
    }
}

/**
 * 声学转速表。拿到麦克风权限后（页面调用 [setPermitted]）一直在听，没有开始 / 停止；每 0.2 秒做一次 32768 点的 FFT
 * （[TachoAnalyzer]），分析在 Default 线程上做。点谱线、改种类和数值、锁定读数都只改设置，由 [TachoStateReducer] 合成界面状态。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TachoViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val settings = MutableStateFlow(TachoSettings())

    /** 只在主线程上改。 */
    private var nextRequestId = 1

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    fun selectKind(index: Int) {
        val kind = TachoKind.entries.getOrNull(index) ?: return
        settings.update { it.copy(kind = kind, count = TachoMath.clampCount(kind, it.count)) }
    }

    fun increaseCount() = settings.update { it.copy(count = TachoMath.clampCount(it.kind, it.count + 1)) }

    fun decreaseCount() = settings.update { it.copy(count = TachoMath.clampCount(it.kind, it.count - 1)) }

    fun toggleHold() {
        if (!state.value.canToggleHold) return
        settings.update { it.copy(held = !it.held) }
    }

    /** 点了一条谱线（[hz]）：读数跟着它；null 回到自动。跟哪条由页面按它画出来的那份状态定（[TachoUiState.selectionFor]）。 */
    fun selectLine(hz: Double?) {
        val request = LineRequest(nextRequestId++, hz)
        settings.update { it.copy(request = request) }
    }

    private val frames: Flow<TachoFrame?> = permitted
        .flatMapLatest { on -> if (on && microphone != null) analysis(microphone) else flowOf(null) }
        // 分析要吃到每一帧；界面只要最新的一个
        .conflate()
        .flowOn(Dispatchers.Default)

    /** 一次订阅：新的分析器。每次（重新）开始先发一个 null。 */
    private fun analysis(mic: MicrophoneSource): Flow<TachoFrame?> = flow {
        emit(null)
        val analyzer = TachoAnalyzer()
        mic.readings.collect { frame ->
            val result = analyzer.process(
                frame.samples,
                frame.sampleRateHz,
                frame.timestampNanos,
                SoundMath.splOffset(frame.audioSource),
            )
            if (result != null) emit(result)
        }
    }

    private val reducer = TachoStateReducer()

    private val fallbackNyquist: Float =
        microphone?.info?.sampleRateHz?.takeIf { it > 0 }?.let { it / 2f } ?: TachoUiState.DEFAULT_NYQUIST_HZ

    val state: StateFlow<TachoUiState> = combine(
        frames.onStart { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        settings,
    ) { frame, status, s ->
        reducer.reduce(frame, status, s, available = microphone != null, fallbackNyquistHz = fallbackNyquist)
    }.stateInScreen(viewModelScope, TachoUiState(available = microphone != null, nyquistHz = fallbackNyquist))
}
