package dev.toolbox.feature.strobe

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.TorchController
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.camera.TorchResult
import dev.toolbox.core.camera.periodicEdges
import dev.toolbox.core.camera.runLightEdges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * 频闪仪的界面状态（纯数据）。
 *
 * @property flashCapHz 闪光灯实测能跟上的频率；还没测到时为 null（显示典型值约 15 Hz）。
 * @property autoLimited 闪光灯跟不上设定的频率，已自动降到上限。
 * @property confirmed 这次进入页面后，用户已经确认过光敏性癫痫提示。
 * @property skipConfirm 用户在确认卡上勾过「不再提醒」，开始前不再弹确认。
 * @property askingConfirm 正在显示确认提示。
 */
data class StrobeUiState(
    val hasFlash: Boolean = true,
    val source: StrobeSource = StrobeSource.FLASH,
    val hz: Double = StrobeMath.DEFAULT_HZ,
    val dutyIndex: Int = 0,
    val running: Boolean = false,
    val refreshHz: Double = 60.0,
    val flashCapHz: Double? = null,
    val autoLimited: Boolean = false,
    val failure: TorchFailure? = null,
    val confirmed: Boolean = false,
    val skipConfirm: Boolean = false,
    val askingConfirm: Boolean = false,
    val askingRpm: Boolean = false,
) {
    val duty: Double get() = StrobeMath.DUTY_OPTIONS[dutyIndex]

    /** 当前光源的上限。 */
    val capHz: Double
        get() = when (source) {
            StrobeSource.FLASH -> flashCapHz ?: StrobeMath.FLASH_HARD_CAP_HZ
            StrobeSource.SCREEN -> StrobeMath.screenCap(refreshHz)
        }

    /** 实际的占空比：屏幕模式按整帧取整。 */
    val effectiveDuty: Double
        get() = when (source) {
            StrobeSource.FLASH -> duty
            StrobeSource.SCREEN -> StrobeMath.screenDuty(hz, duty, refreshHz)
        }

    /** 屏幕模式超过刷新率一半：闪光间隔会不均匀。 */
    val screenUneven: Boolean get() = source == StrobeSource.SCREEN && hz > StrobeMath.screenCap(refreshHz)

    val canIncrease: Boolean
        get() = hz < if (source == StrobeSource.FLASH) min(capHz, StrobeMath.MAX_HZ) else StrobeMath.MAX_HZ
    val canDecrease: Boolean get() = hz > StrobeMath.MIN_HZ
}

/**
 * 频闪仪。闪光灯模式在后台线程按单调时钟打开 / 关闭手电（[runLightEdges]，不漂移，晚了的亮灯边沿跳过）；
 * 屏幕模式由页面按垂直同步逐帧画黑白（[ScreenStrobeClock]）。
 *
 * 光敏性癫痫：每次进入页面（含从后台回来）后第一次开始闪烁前都要用户确认，勾了「不再提醒」以后不再弹；
 * 退到后台、离开页面立即停止。
 */
class StrobeViewModel(
    context: Context,
    private val confirmStore: StrobeConfirmStore = PreferencesStrobeConfirmStore(context),
) : ViewModel() {

    private val torch = TorchController(context.applicationContext).also { it.start() }

    private val _state = MutableStateFlow(
        StrobeUiState(
            hasFlash = torch.hasFlash,
            source = if (torch.hasFlash) StrobeSource.FLASH else StrobeSource.SCREEN,
        ),
    )
    val state: StateFlow<StrobeUiState> = _state.asStateFlow()

    private val _lampOn = MutableStateFlow(false)

    /** 闪光灯此刻是亮还是灭（我们发出的命令），每个边沿都变；页面在绘制阶段读。 */
    val lampOn: StateFlow<Boolean> = _lampOn.asStateFlow()

    private val latencies = ArrayDeque<Long>()
    private var job: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            if (confirmStore.skipConfirm()) _state.update { it.copy(skipConfirm = true) }
        }
    }

    fun setRefreshRate(hz: Float) {
        if (hz > 1f) _state.update { it.copy(refreshHz = hz.toDouble()) }
    }

    fun selectSource(source: StrobeSource) {
        if (source == StrobeSource.FLASH && !torch.hasFlash) return
        if (source == _state.value.source) return
        val wasRunning = _state.value.running
        stop()
        _state.update { it.copy(source = source, autoLimited = false).withHz(it.hz) }
        if (wasRunning) begin()
    }

    fun step(up: Boolean) = setHz(StrobeMath.step(_state.value.hz, up))

    fun setRpm(rpm: Double) {
        _state.update { it.copy(askingRpm = false) }
        StrobeMath.fromRpm(rpm)?.let(::setHz)
    }

    fun askRpm(show: Boolean) = _state.update { it.copy(askingRpm = show) }

    /** 换占空比：闪光灯的上限跟着占空比变（[StrobeMath.flashCap]），设定频率超过新上限时降下来。 */
    fun selectDuty(index: Int) {
        if (index == _state.value.dutyIndex || index !in StrobeMath.DUTY_OPTIONS.indices) return
        _state.update {
            val next = it.copy(dutyIndex = index)
            val cap = synchronized(latencies) { StrobeMath.flashCap(latencies.toList(), next.duty) }
            next.copy(flashCapHz = cap ?: next.flashCapHz).withHz(next.hz)
        }
        restartIfRunning()
    }

    private fun setHz(hz: Double) {
        _state.update { it.copy(autoLimited = false).withHz(hz) }
        restartIfRunning()
    }

    /** 闪光灯模式下频率不超过上限。 */
    private fun StrobeUiState.withHz(hz: Double): StrobeUiState {
        val clamped = StrobeMath.clamp(hz)
        return if (source == StrobeSource.FLASH && clamped > capHz) copy(hz = capHz, autoLimited = true) else copy(hz = clamped)
    }

    /** 主按钮。第一次开始前先要确认（勾过「不再提醒」就直接开始）。 */
    fun toggle() {
        val s = _state.value
        when {
            s.running -> stop()
            !s.confirmed && !s.skipConfirm -> _state.update { it.copy(askingConfirm = true) }
            else -> begin()
        }
    }

    /** 确认开始；[dontRemind] 为 true 时记下来，以后开始前不再弹确认。 */
    fun confirm(dontRemind: Boolean) {
        if (dontRemind) viewModelScope.launch(Dispatchers.IO) { confirmStore.setSkipConfirm(true) }
        _state.update { it.copy(confirmed = true, askingConfirm = false, skipConfirm = it.skipConfirm || dontRemind) }
        begin()
    }

    fun cancelConfirm() = _state.update { it.copy(askingConfirm = false) }

    /** 退到后台：停止，并且回来后要重新确认。 */
    fun onBackground() {
        stop()
        _state.update { it.copy(confirmed = false, askingConfirm = false) }
    }

    private fun restartIfRunning() {
        if (!_state.value.running) return
        stop()
        begin()
    }

    private fun begin() {
        val s = _state.value
        _state.update { it.copy(running = true, failure = null) }
        if (s.source == StrobeSource.FLASH) job = flash(s)
    }

    private fun flash(s: StrobeUiState): Job {
        val period = 1e9 / s.hz
        val on = period * s.duty
        // 晚了超过亮、灭两段里较短那段的一半就不补闪了
        val tolerance = (min(on, period - on) / 2).toLong()
        val claim = torch.claim()
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                runLightEdges(periodicEdges(period, on).iterator(), System::nanoTime, lateToleranceNanos = tolerance) { e ->
                    when (val r = torch.setOn(e.on, claim = claim)) {
                        is TorchResult.Done -> {
                            _lampOn.value = e.on
                            measured(r.elapsedNanos)
                        }
                        is TorchResult.Failed -> {
                            _state.update { it.copy(failure = r.reason) }
                            throw CancellationException("点灯失败")
                        }
                        TorchResult.Revoked -> throw CancellationException("已停止")
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    // 已经被 stop() / 重新开始收回时，灯由那边管，这里不能再去关（可能关掉新一轮刚点亮的灯）
                    if (torch.claim() == claim) {
                        torch.setOn(false)
                        _lampOn.value = false
                        _state.update { it.copy(running = false) }
                    }
                }
            }
        }
    }

    /** 记下一次开关的耗时；样本够了以后更新上限，设定频率超过上限时自动降下来。 */
    private fun measured(nanos: Long) {
        val s = _state.value
        val cap = synchronized(latencies) {
            latencies.addLast(nanos)
            if (latencies.size > LATENCY_WINDOW) latencies.removeFirst()
            StrobeMath.flashCap(latencies.toList(), s.duty)
        } ?: return
        // 这期间换了占空比时，上限已经由 selectDuty 按新的占空比算过了
        if (s.flashCapHz != cap) _state.update { if (it.dutyIndex == s.dutyIndex) it.copy(flashCapHz = cap) else it }
        if (s.source == StrobeSource.FLASH && s.hz > cap + 1e-9) {
            viewModelScope.launch {
                // 回到主线程再判断一次：前面排队的那次可能已经降过了
                val now = _state.value
                if (now.source != StrobeSource.FLASH || !now.running || now.hz <= cap + 1e-9) return@launch
                _state.update { it.copy(hz = cap, autoLimited = true) }
                restartIfRunning()
            }
        }
    }

    /** 立即停止（闪光灯关掉、屏幕闪烁停下）。 */
    fun stop() {
        job?.cancel()
        job = null
        torch.off()
        _lampOn.value = false
        _state.update { it.copy(running = false) }
    }

    override fun onCleared() {
        job?.cancel()
        torch.close()
    }

    private companion object {
        const val LATENCY_WINDOW = 32
    }
}
