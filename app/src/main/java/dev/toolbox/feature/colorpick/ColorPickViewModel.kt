package dev.toolbox.feature.colorpick

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.camera.Hsl
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.YuvMean
import dev.toolbox.core.camera.YuvSampling
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 色彩侦测的界面状态（纯数据）。
 *
 * @property color 当前显示的颜色：冻结时是冻结那一刻（或从历史里点开）的颜色；还没取到时为 null。
 * @property luma 取样区的平均亮度 Y（0..255），判断太暗 / 过曝用。
 * @property history 这次进入页面后冻结过的颜色，最新的在前，最多 8 个，不保存。
 */
data class ColorPickUiState(
    val color: Rgb? = null,
    val luma: Double? = null,
    val frozen: Boolean = false,
    val history: List<Rgb> = emptyList(),
    val copied: Boolean = false,
) {
    val hsl: Hsl? get() = color?.let(ColorMath::rgbToHsl)

    /** WCAG 相对亮度（0..1）。 */
    val luminance: Double? get() = color?.let(ColorMath::relativeLuminance)

    /** 最接近的色名在 [ColorNames.COLORS] 里的位置。 */
    val nameIndex: Int? get() = color?.let(ColorNames::nearestIndex)

    val exposure: SampleExposure get() = ColorPickMath.exposure(luma)
}

/**
 * 色彩侦测。[analyzer] 在相机的分析线程上取画面中心一小块的平均 YUV（不做整帧 RGB 转换），
 * 平滑后最多每秒 8 次交给界面。
 */
class ColorPickViewModel : ViewModel() {

    private data class Controls(
        val frozen: Boolean = false,
        val frozenColor: Rgb? = null,
        val frozenLuma: Double? = null,
        val history: List<Rgb> = emptyList(),
        val copied: Boolean = false,
    )

    private val controls = MutableStateFlow(Controls())
    private val live = MutableStateFlow<YuvMean?>(null)

    // 只在分析线程上读写
    private var smoothed: YuvMean? = null
    private var lastPublish = Long.MIN_VALUE

    /** 交给相机会话的分析器（分析线程上调用）。冻结时不更新。 */
    val analyzer = FrameAnalyzer { frame ->
        if (controls.value.frozen) return@FrameAnalyzer
        val rect = YuvSampling.centerSquare(frame.width, frame.height, ColorPickMath.SAMPLE_FRACTION)
        val mean = YuvSampling.mean(frame, rect, step = 2)
        if (mean.count == 0) return@FrameAnalyzer
        val s = ColorPickMath.smooth(smoothed, mean)
        smoothed = s
        if (lastPublish == Long.MIN_VALUE || frame.timestampNanos - lastPublish >= ColorPickMath.PUBLISH_INTERVAL_NANOS) {
            lastPublish = frame.timestampNanos
            live.value = s
        }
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

    /** 冻结（记进历史）/ 继续。还没取到颜色时不冻结。 */
    fun toggleFreeze() {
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
    }

    /** 点开历史里的一个颜色：冻结在这个颜色上，方便看数值、复制。 */
    fun pickHistory(index: Int) = controls.update {
        val c = it.history.getOrNull(index) ?: return@update it
        it.copy(frozen = true, frozenColor = c, frozenLuma = null)
    }

    private var copiedJob: Job? = null

    fun onCopied() {
        controls.update { it.copy(copied = true) }
        copiedJob?.cancel()
        copiedJob = viewModelScope.launch {
            delay(COPIED_MILLIS)
            controls.update { it.copy(copied = false) }
        }
    }

    private companion object {
        const val COPIED_MILLIS = 2_000L
    }
}
