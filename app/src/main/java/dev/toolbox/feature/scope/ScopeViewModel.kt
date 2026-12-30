package dev.toolbox.feature.scope

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.startingWithLast
import dev.toolbox.core.stateInScreenWhenChanged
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

/**
 * 示波器的界面状态（纯数据）。
 *
 * @property trace 要画的波形；还没有、没有信号、刚换了时基还没跟上时为 null。
 * @property triggered 波形是从上升沿开始画的；为 false 是自由运行。
 * @property scale 纵向量程（每格 FS），[trace] 不为 null 时才有意义。
 * @property measurements 峰峰值、RMS；还没有时为 null。
 * @property noSignal 麦克风送来的是数字静音。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」。
 * @property frozen 冻结了：麦克风已经关掉，显示的是冻结那一刻留下的采样。
 */
data class ScopeUiState(
    val timebase: Timebase = Timebase.MS_5,
    val trace: ScopeTrace? = null,
    val triggered: Boolean = false,
    val scale: Float = ScopeMath.SCALE_STEPS.first(),
    val measurements: ScopeMeasurements? = null,
    val noSignal: Boolean = false,
    val failure: MicFailure? = null,
    val frozen: Boolean = false,
) {
    /** 冻结了可以继续；没冻结时要有波形才能冻结。 */
    val canFreeze: Boolean get() = frozen || trace != null
}

/** 冻结时留下的东西：原始采样（换时基时重新取波形）和当前显示的那一帧。 */
class ScopeFreeze(val capture: ScopeCapture, val frame: ScopeFrame)

/**
 * 点「锁定」时留下什么；没有波形、还没有采样时为 null。[resumed] 是上一次锁定留下的，[capture] 拷一份现在的采样。
 *
 * 点了「继续」以后，新的波形和读数来之前屏幕上还是上一次锁定的（[ScopeStateReducer]），这时马上又锁定：
 * - 波形还是上次的：原样锁回去，采样、波形、读数还是同一段声音。
 * - 波形是新的、读数还是上次的：读数从现在的采样里算，不把两段声音放在一起。
 */
internal fun freezeOf(shown: ScopeUiState, resumed: ScopeFreeze?, capture: () -> ScopeCapture?): ScopeFreeze? {
    val trace = shown.trace ?: return null
    if (resumed != null && trace === resumed.frame.trace) return resumed
    val samples = capture() ?: return null
    val outdated = resumed != null && shown.measurements === resumed.frame.measurements
    val measurements = if (outdated) ScopeAnalyzer.render(samples, shown.timebase)?.measurements else shown.measurements
    return ScopeFreeze(samples, ScopeFrame(trace, shown.triggered, shown.scale, shown.timebase, measurements, false))
}

/**
 * 示波器。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每来一帧（20 ms）找一次触发点、取一段波形
 * （[ScopeAnalyzer]）。分析和拼界面状态都在麦克风收帧的那一条上做（[MicrophoneSource.frameDispatcher]），不占主线程。
 *
 * 冻结时不再订阅麦克风（麦克风随之关闭：重新打开不到 0.1 秒，感觉不到等），留下最近 0.2 秒的采样；冻结中换时基，
 * 从这些采样重新取波形。继续时重新打开，用新的分析器从头开始；攒够一屏之前画面留在冻结的那一帧（[ScopeStateReducer]）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScopeViewModel(
    private val microphone: MicrophoneSource?,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val timebase = MutableStateFlow(options.choice(OptionKey.TIMEBASE, Timebase.MS_5))
    private val freeze = MutableStateFlow<ScopeFreeze?>(null)

    /** 离开一会儿、冻结以后再继续都接着用，读数和量程不清空；中间断了多久它自己看时间戳处理。 */
    private val analyzer = ScopeAnalyzer()

    /** 上一次锁定留下的，刚继续就又锁定时要用（[freezeOf]）。只在主线程上读写。 */
    private var resumed: ScopeFreeze? = null

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 选时基。冻结中就从留下的采样重新取波形。 */
    fun selectTimebase(index: Int) {
        val tb = Timebase.entries.getOrNull(index) ?: return
        timebase.value = tb
        options.put(OptionKey.TIMEBASE, tb)
        val frozen = freeze.value ?: return
        val frame = ScopeAnalyzer.render(frozen.capture, tb)
            ?: ScopeFrame(null, false, frozen.frame.scale, tb, null, false)
        freeze.value = ScopeFreeze(frozen.capture, frame)
    }

    /** 冻结 / 继续。没有波形时不能冻结。 */
    fun toggleFreeze() {
        val frozen = freeze.value
        if (frozen != null) {
            resumed = frozen
            freeze.value = null
            return
        }
        freeze.value = freezeOf(state.value, resumed) { analyzer.capture() } ?: return
        resumed = null
    }

    private val listening = combine(active, freeze) { on, frozen -> on && frozen == null }.distinctUntilChanged()

    /** 每帧一个结果。 */
    private val frames: Flow<ScopeFrame> = listening
        .flatMapLatest { on -> if (on && microphone != null) analysis(microphone) else emptyFlow() }

    private fun analysis(mic: MicrophoneSource): Flow<ScopeFrame> = flow {
        mic.readings.collect { frame ->
            analyzer.timebase = timebase.value
            val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.timestampNanos) ?: return@collect
            // 刚开始还没攒够一屏：先不发，页面上接着是上一份
            if (result.trace != null || result.noSignal) emit(result)
        }
    }

    private val reducer = ScopeStateReducer()

    /** 每一帧都要进分析的缓冲，所以一路算到这里都不等主线程；界面自己来取最新的一份，取得慢也不会让麦克风丢帧。 */
    val state: StateFlow<ScopeUiState> = combine(
        frames.startingWithLast(),
        microphone?.status ?: flowOf(MicStatus.Idle),
        timebase,
        freeze,
    ) { frame, status, tb, frozen -> reducer.reduce(frame, status, tb, frozen) }
        .stateInScreenWhenChanged(viewModelScope, ScopeUiState(timebase = timebase.value), microphone?.frameDispatcher ?: Dispatchers.Default)
}

/**
 * 「最近一帧 + 麦克风状态 + 时基 + 冻结」合成界面状态。有状态（记着出错时的那一帧），单元测试覆盖。
 *
 * - 冻结：显示留下的那一帧，不看麦克风状态。
 * - 麦克风出错：只给原因，不给波形和读数。恢复后出错前那一帧不再显示，等新的。
 * - 刚换了时基、分析还没跟上：旧时基的波形不画（横轴对不上），读数先留着。
 * - 刚点了「继续」：麦克风重新打开、攒够一屏之前还是冻结的那一帧，波形、读数和按钮不空一下；读数要多攒几帧，跟着多留一会儿。
 *   没有信号、出错、换了时基就不留了。
 */
internal class ScopeStateReducer {
    private var staleFrame: ScopeFrame? = null

    /** 冻结的那一帧，继续以后留到新的来为止：新波形先到，之后只剩读数（trace 为 null）。 */
    private var held: ScopeFrame? = null

    fun reduce(frame: ScopeFrame?, status: MicStatus, timebase: Timebase, freeze: ScopeFreeze?): ScopeUiState {
        if (freeze != null) {
            val f = freeze.frame
            held = f
            // 冻结前收到的最后一帧，继续时手里还是它，不算新的
            staleFrame = frame
            return ScopeUiState(
                timebase = f.timebase,
                trace = f.trace,
                triggered = f.triggered,
                scale = f.scale,
                measurements = f.measurements,
                frozen = true,
            )
        }
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            staleFrame = frame
            held = null
            return ScopeUiState(timebase = timebase, failure = failure)
        }
        val fresh = frame?.takeUnless { it === staleFrame }
        val before = held?.takeIf { it.timebase == timebase }?.let { remaining(it, fresh) }
        held = before
        if (before?.trace != null) return ScopeUiState(timebase, before.trace, before.triggered, before.scale, before.measurements)
        if (fresh == null) return ScopeUiState(timebase = timebase)
        val current = fresh.timebase == timebase
        return ScopeUiState(
            timebase = timebase,
            trace = fresh.trace.takeIf { current },
            triggered = current && fresh.triggered,
            scale = fresh.scale,
            measurements = fresh.measurements ?: before?.measurements,
            noSignal = fresh.noSignal,
        )
    }

    /** 收到 [fresh] 以后 [frozen] 里还要接着显示的。新波形来过一次，旧波形就不再出现；读数也来了、没有信号、波形又断了，就都不留。 */
    private fun remaining(frozen: ScopeFrame, fresh: ScopeFrame?): ScopeFrame? = when {
        fresh != null && (fresh.noSignal || fresh.measurements != null) -> null
        fresh?.trace != null -> frozen.copy(trace = null)
        else -> frozen.takeIf { it.trace != null }
    }
}
