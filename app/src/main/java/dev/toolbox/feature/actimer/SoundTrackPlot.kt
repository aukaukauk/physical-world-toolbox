package dev.toolbox.feature.actimer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 最近几秒的声音（[SoundTrack]）：一排往左走的竖条，高度是比环境声高多少，两声之间的画深色。
 * 虚线是触发线，越过它就算一声。竖条是原始电平，不做平滑。
 *
 * 平时触发线就是设的阈值；环境非常安静时实际的触发线更高，这时虚线移过去，停了再移回来。
 */
@Composable
internal fun SoundTrackPlot(state: State<AcousticTimerUiState>, modifier: Modifier, dash: Dp = 5.dp) {
    val ink = ToolboxTheme.colors.ink
    val resources = LocalResources.current
    val hearing = rememberPresence(rememberStructure(state) { state.value.triggerAboveAmbientDb != null }.value)
    val last = remember { LastTrigger() }
    LiveCanvas(
        modifier.spoken { resources.getString(R.string.actimer_track_description, state.value.thresholdDb) },
        bleed = 0.dp,
    ) {
        val s = state.value
        val track = s.track
        val pitch = size.width / (SoundTrackRecorder.BARS - 1)
        val width = pitch * BAR_SHARE
        val corner = CornerRadius(width / 2)
        clipRect {
            for (i in track.levels.indices) {
                // 最后一条从右边一点点露出来，露全了正好开始下一条
                val x = size.width - (track.levels.size - 1 - i + track.filled) * pitch + (pitch - width) / 2
                val level = track.levels[i]
                val share = if (level.isNaN()) 0f else (level / RANGE_DB).coerceIn(0f, 1f)
                val height = width + (size.height - width) * share
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(x, size.height - height),
                    size = Size(width, height),
                    cornerRadius = corner,
                    alpha = if (track.timed[i]) 1f else IDLE_ALPHA,
                )
            }
        }
        val set = s.thresholdDb.toFloat()
        s.triggerAboveAmbientDb?.let { last.db = it }
        val trigger = set + ((last.db ?: set) - set) * hearing.value
        val y = size.height * (1f - (trigger / RANGE_DB).coerceIn(0f, 1f))
        val gap = dash.toPx()
        drawLine(
            color = ink,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = gap * 0.3f,
            pathEffect = last.dash(gap),
            alpha = LINE_ALPHA,
        )
    }
}

/** 最后一次的触发线，停下以后移回去时用；还有虚线的画法。只在绘制时读写，不是状态。 */
private class LastTrigger {
    var db: Float? = null
    private var effect: PathEffect? = null
    private var effectGap = 0f

    fun dash(gap: Float): PathEffect {
        effect?.takeIf { effectGap == gap }?.let { return it }
        effectGap = gap
        return PathEffect.dashPathEffect(floatArrayOf(gap, gap)).also { effect = it }
    }
}

/** 顶上是比环境声高多少（dB）；阈值最高能调到 40，再留一点。 */
private const val RANGE_DB = 50f

/** 竖条占间距的多少。 */
private const val BAR_SHARE = 0.56f
private const val IDLE_ALPHA = 0.28f
private const val LINE_ALPHA = 0.55f
