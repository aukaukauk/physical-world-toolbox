package dev.toolbox.feature.torch

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.TorchController
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.camera.TorchResult
import dev.toolbox.core.camera.runLightEdges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 手电的模式。 */
enum class TorchMode { STEADY, SOS, MORSE }

/**
 * 手电的界面状态（纯数据）。
 *
 * @property hasFlash 本机有没有闪光灯；没有时整页只显示一句说明。
 * @property maxLevel 亮度档数；1 表示不能调亮度（Android 13 以下，或闪光灯不支持）。
 * @property segment 亮度条上选的段（从 1 数，共 [segments] 段），对应的设备档见 [TorchLevels]。
 * @property lit 系统报告的闪光灯实际状态。
 * @property available 系统说现在能不能点（别的应用占着相机时为 false）。
 * @property active 用户打开了（常亮，或正在发 SOS / 摩尔斯码）。
 * @property failure 上一次点灯失败的原因。
 * @property sendingIndex 正在发的字在 [symbols] 里的下标；没在发时为 −1。
 */
data class TorchUiState(
    val hasFlash: Boolean = true,
    val maxLevel: Int = 1,
    val segment: Int = 1,
    val mode: TorchMode = TorchMode.STEADY,
    val lit: Boolean = false,
    val available: Boolean = true,
    val active: Boolean = false,
    val failure: TorchFailure? = null,
    val preempted: Boolean = false,
    val morseText: String = "",
    val speedIndex: Int = 1,
    val sendingIndex: Int = -1,
) {
    val supportsLevels: Boolean get() = maxLevel > 1
    val segments: Int get() = TorchLevels.segmentCount(maxLevel)
    val wpm: Int get() = SPEEDS_WPM[speedIndex]
    val symbols: List<MorseSymbol>
        get() = when (mode) {
            TorchMode.SOS -> Morse.SOS
            TorchMode.MORSE -> Morse.encode(morseText)
            TorchMode.STEADY -> emptyList()
        }
    val sending: MorseSymbol? get() = symbols.getOrNull(sendingIndex)
    val canStart: Boolean get() = hasFlash && (mode != TorchMode.MORSE || symbols.any { !it.isSpace })

    companion object {
        /** 摩尔斯码速度：慢 / 中 / 快，单位词每分钟（PARIS）。 */
        val SPEEDS_WPM = listOf(5, 8, 12)
    }
}

/**
 * 手电。点灯走 [TorchController]（CameraManager 的手电筒模式），不需要相机权限。
 * 页面离开、退到后台时页面调用 [stopAll]；ViewModel 销毁时关灯并注销回调。
 */
class TorchViewModel(context: Context) : ViewModel() {

    private val torch = TorchController(context.applicationContext).also { it.start() }

    private data class Controls(
        val segment: Int,
        val mode: TorchMode = TorchMode.STEADY,
        val active: Boolean = false,
        val failure: TorchFailure? = null,
        val morseText: String = "SOS",
        val speedIndex: Int = 1,
        val sendingIndex: Int = -1,
    )

    private val controls = MutableStateFlow(Controls(segment = TorchLevels.segmentFor(torch.defaultStrengthLevel, torch.maxStrengthLevel)))

    /** 选的那一段对应的设备亮度档。 */
    private fun levelOf(c: Controls): Int = TorchLevels.levelOf(c.segment, torch.maxStrengthLevel)

    val state: StateFlow<TorchUiState> =
        combine(controls, torch.lit, torch.available, torch.preempted) { c, lit, available, preempted ->
            TorchUiState(
                hasFlash = torch.hasFlash,
                maxLevel = torch.maxStrengthLevel,
                segment = c.segment,
                mode = c.mode,
                lit = lit,
                available = available,
                active = c.active,
                failure = c.failure,
                preempted = preempted,
                morseText = c.morseText,
                speedIndex = c.speedIndex,
                sendingIndex = c.sendingIndex,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            TorchUiState(hasFlash = torch.hasFlash, maxLevel = torch.maxStrengthLevel, segment = controls.value.segment),
        )

    private var job: Job? = null

    /** 常亮模式的点灯请求：按点击的先后一个一个执行，最后生效的是最新选的一段（见 [SteadyTorchRequests]）。 */
    private val steady = SteadyTorchRequests(
        scope = viewModelScope,
        context = Dispatchers.IO.limitedParallelism(1, "torch-steady"),
        level = { levelOf(controls.value) },
        turnOn = { level, claim -> torch.setOn(true, level, claim) },
    )

    init {
        // 别的应用开了相机（或本 app 的相机工具抢走了闪光灯）：系统已经把灯关了，这边跟着停
        viewModelScope.launch {
            combine(torch.available, torch.preempted) { available, preempted -> !available || preempted }
                .collect { lost ->
                    if (lost && controls.value.active) {
                        job?.cancel()
                        job = null
                        controls.update { it.copy(active = false, sendingIndex = -1, failure = TorchFailure.IN_USE) }
                    }
                }
        }
    }

    /** 主按钮：常亮模式开 / 关；SOS、摩尔斯码模式开始 / 停止发送。 */
    fun toggle() {
        if (controls.value.active) stopAll() else start()
    }

    fun selectMode(mode: TorchMode) {
        if (mode == controls.value.mode) return
        stopAll()
        controls.update { it.copy(mode = mode) }
    }

    fun setMorseText(text: String) {
        val clean = Morse.sanitize(text)
        if (clean == controls.value.morseText) return
        // 正在发时改内容：停下，免得发一半的旧内容
        if (controls.value.active && controls.value.mode == TorchMode.MORSE) stopAll()
        controls.update { it.copy(morseText = clean) }
    }

    fun selectSpeed(index: Int) {
        val restart = controls.value.active && controls.value.mode != TorchMode.STEADY
        controls.update { it.copy(speedIndex = index.coerceIn(0, TorchUiState.SPEEDS_WPM.lastIndex)) }
        if (restart) {
            stopAll()
            start()
        }
    }

    /** 点亮度条的第 [segment] 段（从 1 数）。常亮时立即换亮度。 */
    fun selectSegment(segment: Int) {
        val next = segment.coerceIn(1, TorchLevels.segmentCount(torch.maxStrengthLevel))
        if (next == controls.value.segment) return
        controls.update { it.copy(segment = next) }
        val c = controls.value
        if (c.active && c.mode == TorchMode.STEADY) steady.submit(torch.claim(), ::report)
    }

    private fun start() {
        val c = controls.value
        if (!torch.hasFlash) return
        controls.update { it.copy(active = true, failure = null) }
        job?.cancel()
        // 凭证在主线程拿：之后页面一关灯（stopAll），后台线程里晚到的开灯请求全部作废
        val claim = torch.claim()
        job = when (c.mode) {
            TorchMode.STEADY -> steady.submit(claim) { r ->
                report(r)
                if (r is TorchResult.Failed) controls.update { it.copy(active = false) }
            }
            TorchMode.SOS, TorchMode.MORSE -> sendPattern(c, claim)
        }
    }

    private fun sendPattern(c: Controls, claim: Long): Job {
        val symbols = if (c.mode == TorchMode.SOS) Morse.SOS else Morse.encode(c.morseText)
        val unit = Morse.unitNanos(TorchUiState.SPEEDS_WPM[c.speedIndex])
        val level = levelOf(c)
        val edges = Morse.edges(symbols, unit, repeat = true).iterator()
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                runLightEdges(edges, nowNanos = System::nanoTime) { e ->
                    if (e.on) controls.update { it.copy(sendingIndex = e.index) }
                    when (val r = torch.setOn(e.on, level, claim)) {
                        is TorchResult.Failed -> {
                            report(r)
                            throw CancellationException("点灯失败")
                        }
                        TorchResult.Revoked -> throw CancellationException("已停止")
                        is TorchResult.Done -> Unit
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    // 已经被 stopAll() / 换模式收回时，灯由那边管，这里不能再去关（可能关掉新一轮刚点亮的灯）
                    if (torch.claim() == claim) {
                        torch.setOn(false)
                        controls.update { it.copy(active = false, sendingIndex = -1) }
                    }
                }
            }
        }
    }

    private fun report(r: TorchResult) {
        if (r is TorchResult.Failed) controls.update { it.copy(failure = r.reason) }
    }

    /** 关灯、停止发送。离开页面、退到后台时调用；阻塞到真正关掉（一般几毫秒）。 */
    fun stopAll() {
        job?.cancel()
        job = null
        torch.off()
        controls.update { it.copy(active = false, sendingIndex = -1) }
    }

    override fun onCleared() {
        job?.cancel()
        torch.close()
    }
}
