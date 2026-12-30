package dev.toolbox.feature.readerprobe

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.nfc.hce.ObservePort
import dev.toolbox.core.source.TimerFrameClock
import dev.toolbox.core.source.frameTicks
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 读卡器探测页的逻辑（不依赖 Android 框架，便于单元测试）。全部方法在主线程上调用，帧也在主线程上归纳。
 *
 * 「点了开始」（[ReaderProbeUiState.listening]）和「真的在观察模式里」分开：后者要页面在前台、NFC 已开，由页面在合适的
 * 时机调 [engage]、[release]。进入时先设首选，再反复试着开观察模式（首选登记要一点时间才生效）；
 * 退出一律走 [ObservePort.leaveObserve]，顺序写死在那里。
 *
 * @param ticks 每秒一次左右的节拍：没有新帧时也要更新「附近没有读卡器」。只在监听时收，没在听时没有这句话。
 * @param nanos 和帧到达时刻同一基准的单调时钟。
 */
class ReaderProbeController(
    private val hub: HceHub,
    private val scope: CoroutineScope,
    ticks: Flow<Any?>,
    private val nanos: () -> Long,
) {
    private data class Control(val listening: Boolean = false, val phase: ProbePhase = ProbePhase.IDLE)

    private val control = MutableStateFlow(Control())
    private val tracker = PollingTracker()

    /** 正在用的端口；没进观察模式（也没在进）时为 null。 */
    private var engaged: ObservePort? = null
    private var engagedSinceNanos = 0L

    /** 正在反复试着开观察模式的协程。 */
    private var entering: Job? = null

    /** 只在监听时走的节拍。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val listeningTicks: Flow<Any?> = control
        .map { it.listening }
        .distinctUntilChanged()
        .flatMapLatest { listening -> if (listening) ticks else emptyFlow() }

    /** 界面状态：控制量变了、来了一批帧、节拍到了，都重新归纳一次。 */
    val state: Flow<ReaderProbeUiState> = combine(
        control,
        merge(
            hub.frames.map { batch ->
                // 服务发出的上一批可能还排在队列里。按服务收帧的单调时钟隔离两轮，芯片时间起点不固定。
                if (engaged != null && batch.arrivalNanos >= engagedSinceNanos) {
                    tracker.add(batch.frames, batch.arrivalNanos)
                }
            },
            listeningTicks.map { },
        ).onStart { emit(Unit) },
    ) { c, _ -> ReaderProbeUiState(listening = c.listening, phase = c.phase, summary = tracker.snapshot(nanos())) }

    /** 现在是否占着首选（在进或已在观察模式里）。 */
    val isEngaged: Boolean get() = engaged != null

    /** 主按钮：开始或停止监听。 */
    fun toggle() {
        if (control.value.listening) stop() else start()
    }

    /** 开始监听（「重试」也走这里）：清掉上次的帧，等页面调 [engage]。 */
    fun start() {
        if (control.value.listening) return
        tracker.clear()
        control.value = Control(listening = true, phase = ProbePhase.ENTERING)
    }

    /** 停止监听，马上退出观察模式。收到的帧留着给人看，下次开始时清掉。 */
    fun stop() {
        release()
        control.value = Control(listening = false, phase = ProbePhase.IDLE)
    }

    /** NFC 被关掉、本机不再支持：当作停止，免得 NFC 重新打开时自己又进观察模式（那时钱包会刷不了）。 */
    fun onUnavailable() {
        if (control.value.listening || isEngaged) stop()
    }

    /**
     * 页面在前台、转场走完、NFC 已开、点了开始时调：设首选，然后最多试 [ENTER_ATTEMPTS] 次开观察模式，
     * 成功后让本机只听不轮询；都失败就撤掉首选、停下，状态标成失败。已经在进或已在里面时什么也不做。
     */
    fun engage(port: ObservePort) {
        if (engaged != null || !control.value.listening) return
        engagedSinceNanos = nanos()
        engaged = port
        control.update { it.copy(phase = ProbePhase.ENTERING) }
        port.prefer()
        entering = scope.launch {
            repeat(ENTER_ATTEMPTS) { attempt ->
                if (port.setObserveMode(true)) {
                    port.setListenOnly(true)
                    control.update { it.copy(phase = ProbePhase.LISTENING) }
                    return@launch
                }
                if (attempt < ENTER_ATTEMPTS - 1) delay(ENTER_RETRY_MILLIS)
            }
            entering = null
            engaged = null
            port.leaveObserve()
            control.value = Control(listening = false, phase = ProbePhase.FAILED)
        }
    }

    /**
     * 页面暂停、离开、NFC 关掉、停止监听时调：退出观察模式、恢复轮询、撤掉首选。没占着时什么也不做。
     * 只是暂停时 [ReaderProbeUiState.listening] 不变，回到前台由页面再调 [engage]。
     */
    fun release() {
        entering?.cancel()
        entering = null
        val port = engaged ?: return
        engaged = null
        port.leaveObserve()
        control.update { if (it.listening) it.copy(phase = ProbePhase.ENTERING) else it }
    }

    /** ViewModel 清掉时。 */
    fun close() {
        release()
        tracker.clear()
    }

    companion object {
        /** 开观察模式最多试几次。 */
        const val ENTER_ATTEMPTS = 10

        /** 每次之间隔多久。 */
        const val ENTER_RETRY_MILLIS = 100L
    }
}

/** 读卡器探测页的 ViewModel：把 [ReaderProbeController] 放进 viewModelScope。收到的帧随 ViewModel 一起清掉，不保存。 */
class ReaderProbeViewModel(
    hub: HceHub,
    ticks: Flow<Any?> = frameTicks(TimerFrameClock, maxHz = 1),
    nanos: () -> Long = SystemClock::elapsedRealtimeNanos,
) : ViewModel() {
    private val controller = ReaderProbeController(hub, viewModelScope, ticks, nanos)
    val state: StateFlow<ReaderProbeUiState> = controller.state.stateInScreen(viewModelScope, ReaderProbeUiState())

    fun toggle() = controller.toggle()
    fun retry() = controller.start()
    fun onUnavailable() = controller.onUnavailable()
    fun engage(port: ObservePort) = controller.engage(port)
    fun release() = controller.release()

    override fun onCleared() {
        controller.close()
    }
}
