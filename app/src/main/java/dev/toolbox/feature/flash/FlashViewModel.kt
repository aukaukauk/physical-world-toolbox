package dev.toolbox.feature.flash

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.LightEdge
import dev.toolbox.core.camera.TorchController
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.camera.TorchResult
import dev.toolbox.core.camera.periodicEdges
import dev.toolbox.core.camera.runLightEdges
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.doubleOrNull
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 灯按什么节奏亮灭。 */
enum class FlashMode { STROBE, MORSE }

/** 用什么发光。 */
enum class FlashSource { LAMP, SCREEN }

/**
 * 「频闪灯」的界面状态（纯数据）。发到哪一个点划、此刻亮不亮变得太勤，不在这里，见 [FlashViewModel.mark]、[FlashViewModel.lit]。
 *
 * @property hasFlash 本机有没有闪光灯；没有时只能用屏幕。
 * @property available 系统说闪光灯现在能不能点（别的应用占着摄像头时为 false）。
 * @property refreshHz 屏幕最高的刷新率。
 * @property flashCapHz 闪光灯实测能跟上的频率；还没测到时为 null（按典型值 15 Hz）。
 * @property failure 上一次点灯失败的原因。
 * @property confirmed 这次进入页面后，用户已经确认过光敏提示。
 * @property skipConfirm 用户在确认卡上勾过「不再提醒」。
 * @property askingConfirm 正在显示确认卡。
 * @property speed 摩斯电码的速度，[SPEEDS_WPM] 的下标。
 */
data class FlashUiState(
    val hasFlash: Boolean = true,
    val available: Boolean = true,
    val mode: FlashMode = FlashMode.STROBE,
    val source: FlashSource = FlashSource.LAMP,
    val hz: Double = StrobeMath.DEFAULT_HZ,
    val refreshHz: Double = 60.0,
    val flashCapHz: Double? = null,
    val text: String = "SOS",
    val speed: Int = 1,
    val running: Boolean = false,
    val failure: TorchFailure? = null,
    val confirmed: Boolean = false,
    val skipConfirm: Boolean = false,
    val askingConfirm: Boolean = false,
) {
    /** 现在的光源最快能闪多少次。 */
    val maxHz: Double
        get() = when (source) {
            FlashSource.LAMP -> flashCapHz ?: StrobeMath.FLASH_HARD_CAP_HZ
            FlashSource.SCREEN -> StrobeMath.screenCap(refreshHz)
        }

    val canStart: Boolean get() = mode == FlashMode.STROBE || text.isNotBlank()

    /**
     * 开始前要不要先弹光敏提示：频闪，和整屏闪的摩斯电码（一秒三次以上的整屏闪光同样有风险）。
     * 用闪光灯发摩斯电码时灯朝外，不提示。
     */
    val needsConfirm: Boolean
        get() = !confirmed && !skipConfirm && (mode == FlashMode.STROBE || source == FlashSource.SCREEN)

    /** 主读数区要说的一句话：用闪光灯、而闪光灯点不了时才有。 */
    val trouble: TorchFailure?
        get() = when {
            source != FlashSource.LAMP -> null
            !available -> TorchFailure.IN_USE
            else -> failure
        }

    /** 改频率，夹到现在的光源做得到的范围里。 */
    fun withHz(hz: Double): FlashUiState = copy(hz = hz.coerceIn(StrobeMath.MIN_HZ, maxHz))

    companion object {
        /** 摩斯电码的速度：慢 / 中 / 快，单位词每分钟（PARIS）。 */
        val SPEEDS_WPM = listOf(5, 8, 12)
    }
}

/**
 * 「频闪灯」：闪光灯或整块屏幕按固定频率闪，或者循环发一段摩斯电码。
 *
 * - 闪光灯走 [TorchController]（手电筒模式，不需要相机权限），在后台线程按单调时钟开关（[runLightEdges]，不漂移）。
 *   频闪时晚了的亮灯边沿跳过，摩斯电码不跳（不能丢点划）。
 * - 屏幕频闪由页面按垂直同步逐帧画（[ScreenStrobeClock]），这里只管开始和停止；屏幕发摩斯电码时页面跟着 [lit] 画。
 * - 退到后台、离开页面立即停止，回来以后重新确认光敏提示。
 */
class FlashViewModel(
    context: Context,
    private val confirmStore: StrobeConfirmStore = PreferencesStrobeConfirmStore(context),
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val torch = TorchController(context.applicationContext).also { it.start() }

    private val _state = MutableStateFlow(
        FlashUiState(
            hasFlash = torch.hasFlash,
            source = if (torch.hasFlash) options.choice(OptionKey.SOURCE, FlashSource.LAMP) else FlashSource.SCREEN,
            mode = options.choice(OptionKey.MODE, FlashMode.STROBE),
            speed = options.int(OptionKey.SPEED, default = 1, range = FlashUiState.SPEEDS_WPM.indices),
        ).let { it.withHz(options.doubleOrNull(OptionKey.HZ) ?: it.hz) },
    )

    /** 上次的频率。屏幕能闪多快要等刷新率报上来才知道，那时再按它夹一次；用过或用户改过就清掉。 */
    private var savedHz: Double? = options.doubleOrNull(OptionKey.HZ)
    val state: StateFlow<FlashUiState> = _state.asStateFlow()

    private val _lit = MutableStateFlow(false)

    /** 屏幕发摩斯电码时，此刻该亮还是该暗；页面在绘制阶段读。 */
    val lit: StateFlow<Boolean> = _lit.asStateFlow()

    private val _mark = MutableStateFlow(-1)

    /** 正在发第几个点划（[MorseMessage.marks] 的下标）；没在发时为 −1。 */
    val mark: StateFlow<Int> = _mark.asStateFlow()

    private val latencies = ArrayDeque<Long>()
    private var job: Job? = null
    private var restart: Job? = null

    /** 第几轮：停一次加一。后台线程只有还是自己那一轮时才改 [lit]、[mark]，停下以后晚到的一下不会把它们改回去。 */
    private val gate = Any()
    private var round = 0

    init {
        viewModelScope.launch(Dispatchers.IO) {
            if (confirmStore.skipConfirm()) _state.update { it.copy(skipConfirm = true) }
        }
        // 别的应用开了相机，或本 app 的相机工具抢走了闪光灯：系统已经把灯关了，这边跟着停
        viewModelScope.launch {
            combine(torch.available, torch.preempted) { available, preempted -> available to preempted }.collect { (available, preempted) ->
                // 摄像头空出来了，上次「被占用」那句话就不用再留着
                _state.update { it.copy(available = available, failure = it.failure.takeUnless { f -> available && !it.available && f == TorchFailure.IN_USE }) }
                val s = _state.value
                if ((!available || preempted) && s.running && s.source == FlashSource.LAMP) {
                    stop()
                    _state.update { it.copy(failure = TorchFailure.IN_USE) }
                }
            }
        }
    }

    fun setRefreshRate(hz: Float) {
        if (hz <= 1f) return
        val wanted = savedHz
        savedHz = null
        _state.update { it.copy(refreshHz = hz.toDouble()).withHz(wanted ?: it.hz) }
    }

    fun selectMode(mode: FlashMode) {
        if (mode == _state.value.mode) return
        stop()
        _state.update { it.copy(mode = mode, failure = null) }
        options.put(OptionKey.MODE, mode)
    }

    fun selectSource(source: FlashSource) {
        if (source == _state.value.source || source == FlashSource.LAMP && !torch.hasFlash) return
        stop()
        _state.update { it.copy(source = source, failure = null).withHz(it.hz) }
        options.put(OptionKey.SOURCE, source)
    }

    fun setHz(hz: Double) {
        val before = _state.value.hz
        savedHz = null
        _state.update { it.withHz(hz) }
        options.put(OptionKey.HZ, _state.value.hz)
        if (_state.value.hz != before) restartSoon()
    }

    fun selectSpeed(index: Int) {
        if (index == _state.value.speed || index !in FlashUiState.SPEEDS_WPM.indices) return
        _state.update { it.copy(speed = index) }
        options.put(OptionKey.SPEED, index)
        restartSoon()
    }

    /** 改要发的内容。正在发时停下，免得接着发旧的。 */
    fun setText(text: String) {
        val clean = Morse.sanitize(text).trim()
        if (clean == _state.value.text) return
        stop()
        _state.update { it.copy(text = clean) }
    }

    /** 主按钮。第一次开始前先要确认光敏提示（[FlashUiState.needsConfirm]）。 */
    fun toggle() {
        val s = _state.value
        when {
            s.running -> stop()
            !s.canStart -> Unit
            s.needsConfirm -> _state.update { it.copy(askingConfirm = true) }
            else -> begin()
        }
    }

    /** 确认开始；[dontRemind] 为 true 时记下来，以后不再弹。 */
    fun confirm(dontRemind: Boolean) {
        if (dontRemind) viewModelScope.launch(Dispatchers.IO) { confirmStore.setSkipConfirm(true) }
        _state.update { it.copy(confirmed = true, askingConfirm = false, skipConfirm = it.skipConfirm || dontRemind) }
        begin()
    }

    fun cancelConfirm() = _state.update { it.copy(askingConfirm = false) }

    /** 退到后台、离开页面：停止，回来后重新确认。 */
    fun onBackground() {
        stop()
        _state.update { it.copy(confirmed = false, askingConfirm = false) }
    }

    /** 立即停止。阻塞到灯真正关掉（一般几毫秒）。 */
    fun stop() {
        restart?.cancel()
        halt()
        _state.update { it.copy(running = false) }
    }

    private fun halt() {
        job?.cancel()
        job = null
        torch.off()
        synchronized(gate) {
            round++
            _lit.value = false
            _mark.value = -1
        }
    }

    /** 闪着的时候改了频率或速度：等手停下来再按新的闪，拖刻度时不会每一小格都关一次灯。 */
    private fun restartSoon() {
        restart?.cancel()
        if (!_state.value.running) return
        restart = viewModelScope.launch {
            delay(RESTART_DELAY_MILLIS)
            if (!_state.value.running) return@launch
            halt()
            begin()
        }
    }

    private fun begin() {
        _state.update { it.copy(running = true, failure = null) }
        val s = _state.value
        job = when (s.mode) {
            FlashMode.MORSE -> {
                val message = Morse.compose(s.text)
                val unit = Morse.unitNanos(FlashUiState.SPEEDS_WPM[s.speed])
                play(s, Morse.edges(message, unit), lateToleranceNanos = Long.MAX_VALUE)
            }
            FlashMode.STROBE -> if (s.source == FlashSource.LAMP) {
                val period = 1e9 / s.hz
                // 晚了超过亮的那一段的一半就不补闪了
                play(s, periodicEdges(period, period * StrobeMath.DUTY), lateToleranceNanos = (period * StrobeMath.DUTY / 2).toLong())
            } else {
                null
            }
        }
    }

    /** 在后台线程上一个边沿一个边沿地走：用闪光灯时开关灯，用屏幕时改 [lit]；发摩斯电码时顺带报发到哪了。 */
    private fun play(s: FlashUiState, edges: Sequence<LightEdge>, lateToleranceNanos: Long): Job {
        // 凭证在主线程拿：之后一停（halt），后台线程里晚到的开灯请求全部作废
        val claim = if (s.source == FlashSource.LAMP) torch.claim() else null
        val mine = synchronized(gate) { round }
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                // 等页面铺满全屏再发，不然开头的点划看不到
                if (s.source == FlashSource.SCREEN) delay(SCREEN_LEAD_MILLIS)
                runLightEdges(edges.iterator(), System::nanoTime, lateToleranceNanos = lateToleranceNanos) { e ->
                    if (claim != null) light(e.on, claim, mine, measure = s.mode == FlashMode.STROBE)
                    if (s.mode == FlashMode.MORSE) {
                        synchronized(gate) {
                            if (round == mine) {
                                _lit.value = e.on
                                if (e.on) _mark.value = e.index
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    // 关灯可能等锁。控制器用凭证保护硬件，返回后再在同一把锁下检查并发布页面状态。
                    if (claim != null) torch.setOn(false, claim)
                    synchronized(gate) {
                        if (round == mine) {
                            _lit.value = false
                            _mark.value = -1
                            _state.update { it.copy(running = false) }
                        }
                    }
                }
            }
        }
    }

    private suspend fun light(on: Boolean, claim: Long, mine: Int, measure: Boolean) {
        when (val r = torch.setOn(on, claim = claim)) {
            is TorchResult.Done -> if (measure && r.elapsedNanos > 0L) measured(r.elapsedNanos)
            is TorchResult.Failed -> {
                synchronized(gate) {
                    if (round == mine) _state.update { it.copy(failure = r.reason) }
                }
                throw CancellationException("点灯失败")
            }
            TorchResult.Revoked -> throw CancellationException("已停止")
        }
    }

    /** 记下一次开关的耗时；样本够了以后更新上限，设定的频率超过上限时降下来。 */
    private fun measured(nanos: Long) {
        val cap = synchronized(latencies) {
            latencies.addLast(nanos)
            if (latencies.size > LATENCY_WINDOW) latencies.removeFirst()
            StrobeMath.flashCap(latencies.toList())
        } ?: return
        if (_state.value.flashCapHz == cap) return
        viewModelScope.launch {
            // 回到主线程再改：这期间可能已经停了，或换成了屏幕
            val before = _state.value.hz
            _state.update { it.copy(flashCapHz = cap).withHz(it.hz) }
            if (_state.value.hz != before) restartSoon()
        }
    }

    override fun onCleared() {
        job?.cancel()
        torch.close()
    }

    private companion object {
        const val LATENCY_WINDOW = 32
        const val RESTART_DELAY_MILLIS = 150L
        const val SCREEN_LEAD_MILLIS = 600L
    }
}
