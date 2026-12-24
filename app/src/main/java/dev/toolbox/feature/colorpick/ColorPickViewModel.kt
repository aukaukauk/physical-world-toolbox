package dev.toolbox.feature.colorpick

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.camera.Hsl
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.YuvMean
import dev.toolbox.core.camera.YuvSampling
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 取色的界面状态（纯数据）。
 *
 * @property color 当前显示的颜色：冻结时是冻结那一刻（或从历史里点开）的颜色；还没取到时为 null。
 * @property luma 取样区的平均亮度 Y（0..255），判断太暗 / 过曝用。
 * @property history 冻结过的颜色，最新的在前，最多 8 个；存在本机，离开页面、退出应用后还在。
 * @property copied 刚复制过的写法，两秒后回到 null；点的那一格（HEX 是底部按钮）在这期间显示「已复制」。
 */
data class ColorPickUiState(
    val color: Rgb? = null,
    val luma: Double? = null,
    val frozen: Boolean = false,
    val history: List<Rgb> = emptyList(),
    val copied: ColorFormat? = null,
) {
    val hsl: Hsl? get() = color?.let(ColorMath::rgbToHsl)

    /** WCAG 相对亮度（0..1）。 */
    val luminance: Double? get() = color?.let(ColorMath::relativeLuminance)

    /** 最接近的色名在 [ColorNames.COLORS] 里的位置。 */
    val nameIndex: Int? get() = color?.let(ColorNames::nearestIndex)

    val exposure: SampleExposure get() = ColorPickMath.exposure(luma)
}

/**
 * 取色。[analyzer] 在相机的分析线程上取画面中心一小块的平均 YUV（不做整帧 RGB 转换），
 * 平滑后最多每秒 8 次交给界面。
 */
class ColorPickViewModel(
    private val historyStore: ColorHistoryStore,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private data class Controls(
        val frozen: Boolean = false,
        val frozenColor: Rgb? = null,
        val frozenLuma: Double? = null,
        val history: List<Rgb> = emptyList(),
        val copied: ColorFormat? = null,
    )

    private val controls = MutableStateFlow(Controls())
    private val live = MutableStateFlow<YuvMean?>(null)

    private val sampler = LiveColorSampler()

    init {
        // 存下的历史在后台读；读完之前已经冻结过的颜色排在前面
        viewModelScope.launch(ioDispatcher) {
            val saved = historyStore.load()
            if (saved.isNotEmpty()) controls.update { it.copy(history = (it.history + saved).take(ColorPickMath.HISTORY_MAX)) }
        }
    }

    /** 交给相机会话的分析器（分析线程上调用）。冻结时不更新。 */
    val analyzer = FrameAnalyzer { frame ->
        if (controls.value.frozen) return@FrameAnalyzer
        val gen = sampler.beginFrame()
        val rect = YuvSampling.centerSquare(frame.width, frame.height, ColorPickMath.SAMPLE_FRACTION)
        val mean = YuvSampling.mean(frame, rect, step = 2)
        if (mean.count == 0) return@FrameAnalyzer
        val s = sampler.add(mean, frame.timestampNanos) ?: return@FrameAnalyzer
        // 算的时候取消过冻结或相机关过：这一份是旧的，不发
        if (sampler.generation == gen) live.value = s
    }

    /**
     * 相机状态变了（页面调用，每次变化都要调，包括退后台时的 Idle）。离开 Open 时清掉当前颜色，
     * 回到前台、重新打开相机时不先显示旧场景的颜色。冻结的颜色不受影响。
     */
    fun onCamera(status: CameraStatus) {
        if (status is CameraStatus.Open) return
        clearLive()
    }

    private fun clearLive() {
        sampler.reset()
        live.value = null
    }

    val state: StateFlow<ColorPickUiState> = combine(live, controls) { m, c ->
        ColorPickUiState(
            color = if (c.frozen) c.frozenColor else m?.toRgb(),
            luma = if (c.frozen) c.frozenLuma else m?.y,
            frozen = c.frozen,
            history = c.history,
            copied = c.copied,
        )
    }.stateInScreen(viewModelScope, ColorPickUiState())

    /**
     * 冻结（记进历史）/ 继续。还没取到颜色时不冻结。继续时清掉冻结以前的颜色，
     * 等新的一帧（约 0.1 秒）再显示，免得马上再冻结时记进历史的是旧颜色。
     */
    fun toggleFreeze() {
        if (controls.value.frozen) clearLive()
        val m = live.value
        controls.update {
            when {
                it.frozen -> it.copy(frozen = false, frozenColor = null, frozenLuma = null)
                m != null -> {
                    val c = m.toRgb()
                    it.copy(frozen = true, frozenColor = c, frozenLuma = m.y, history = ColorPickMath.pushHistory(it.history, c))
                }
                else -> it
            }
        }
        saveHistory()
    }

    /** 清空取色历史（存下的一起清）。正冻结着的颜色不受影响。 */
    fun clearHistory() {
        controls.update { it.copy(history = emptyList()) }
        saveHistory()
    }

    private var savedHistory: List<Rgb>? = null

    private fun saveHistory() {
        val history = controls.value.history
        if (history == savedHistory) return
        savedHistory = history
        historyStore.save(history)
    }

    /** 贴屏测出的颜色也记进同一份历史。 */
    fun record(color: Rgb) {
        controls.update { it.copy(history = ColorPickMath.pushHistory(it.history, color)) }
        saveHistory()
    }

    /** 点开历史里的一个颜色：冻结在这个颜色上，方便看数值、复制。 */
    fun pickHistory(index: Int) = controls.update {
        val c = it.history.getOrNull(index) ?: return@update it
        it.copy(frozen = true, frozenColor = c, frozenLuma = null)
    }

    private var copiedJob: Job? = null

    /** 页面把颜色按 [format] 的写法放进了剪贴板。 */
    fun onCopied(format: ColorFormat) {
        controls.update { it.copy(copied = format) }
        copiedJob?.cancel()
        copiedJob = viewModelScope.launch {
            delay(COPIED_MILLIS)
            controls.update { it.copy(copied = null) }
        }
    }

    private companion object {
        const val COPIED_MILLIS = 2_000L
    }
}
