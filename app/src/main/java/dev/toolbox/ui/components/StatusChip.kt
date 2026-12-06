package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.ceil

/** 状态标签的配色。 */
enum class ChipTone {
    /** 深底白字：分类色主读数区左上角的说明（「未校准 · 相对值」）。 */
    Ink,

    /** 红底白字：警示（「附近有磁干扰，方向不可信」「声音过大，读数偏低」）。 */
    Alert,

    /** 浅灰底深字、字号小一号：分类页分栏标题旁的说明（「需要麦克风权限」）。 */
    Track,
}

/**
 * 胶囊形的状态标签，只显示不可点。文字太长时换行，不截断；折行时各行长度平均（[headingLineBreak]），不会只剩一个字落到下一行，
 * 胶囊收到最宽那一行（[PillTextLayout]），右边不留空。
 */
@Composable
fun StatusChip(
    text: String,
    modifier: Modifier = Modifier,
    tone: ChipTone = ChipTone.Ink,
) {
    val colors = ToolboxTheme.colors
    when (tone) {
        ChipTone.Ink -> StatusChip(text, colors.inkFill, colors.onInk, modifier)
        ChipTone.Alert -> StatusChip(text, colors.alert, colors.onAlert, modifier)
        ChipTone.Track -> PillText(
            text = text,
            style = ToolboxTheme.typography.tag.headingLineBreak(),
            color = colors.ink,
            background = colors.track,
            horizontalPadding = 10.dp,
            verticalPadding = 4.dp,
            modifier = modifier,
        )
    }
}

/**
 * 自定颜色的状态标签。用于跟着状态反色的场合，例如水平仪调平后标签变成「分类色底 + 深字」。
 * 颜色变化用状态反馈动效过渡。调用方负责文字和底色的对比度。
 */
@Composable
fun StatusChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val motion = ToolboxTheme.motion
    val bg by animateColorAsState(containerColor, motion.stateChange(), label = "chip-bg")
    val fg by animateColorAsState(contentColor, motion.stateChange(), label = "chip-fg")
    PillText(
        text = text,
        style = ToolboxTheme.typography.chip.headingLineBreak(),
        color = fg,
        background = bg,
        horizontalPadding = 12.dp,
        verticalPadding = 6.dp,
        modifier = modifier,
    )
}

/**
 * 药丸本体：文字外面一层圆角底色。
 *
 * 文字折行时 Text 占满给它的整个宽度，而平均分行后每行只有一半左右，底色右边会空出一大块；所以折行时先按同样的
 * 文字和样式排一次，把药丸收到最宽那一行（[PillTextLayout.width]）。一行放得下时约束原样往下传，和不收时一个像素都不差。
 */
@Composable
private fun PillText(
    text: String,
    style: TextStyle,
    color: Color,
    background: Color,
    horizontalPadding: Dp,
    verticalPadding: Dp,
    modifier: Modifier,
) {
    val measurer = rememberTextMeasurer()
    Text(
        text = text,
        style = style,
        color = color,
        modifier = modifier
            // 放在 clip / background / padding 外面：收的是整个药丸，底色跟着变窄
            .layout { measurable, constraints ->
                val paddingPx = horizontalPadding.roundToPx() * 2
                val maxTextPx = constraints.maxWidth - paddingPx
                // 固有宽度就是排成一行的宽度，放得下时不用另外排
                val wraps = constraints.hasBoundedWidth && maxTextPx > 0 &&
                    measurable.maxIntrinsicWidth(Constraints.Infinity) > constraints.maxWidth
                val inner = if (wraps) {
                    val textPx = PillTextLayout.width(maxTextPx) { width ->
                        val lines = measurer.measure(
                            text = text,
                            style = style,
                            constraints = Constraints(maxWidth = width),
                            layoutDirection = layoutDirection,
                            density = this,
                        )
                        FloatArray(lines.lineCount) { lines.getLineRight(it) - lines.getLineLeft(it) }
                    }
                    constraints.copy(maxWidth = (textPx + paddingPx).coerceIn(constraints.minWidth, constraints.maxWidth))
                } else {
                    constraints
                }
                val placeable = measurable.measure(inner)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .clip(ToolboxTheme.shapes.pill)
            .background(background)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
    )
}

/** 药丸里折行的文字收到最宽那一行，纯函数，单元测试直接测。 */
internal object PillTextLayout {
    /** 收窄以后最多再排几次。 */
    private const val MAX_PASSES = 3

    /**
     * 文字最多 [maxWidthPx] 宽时，药丸给文字多宽。[lineWidths] 按给定宽度排一次，返回各行的宽度。
     *
     * 一行就放得下时是 [maxWidthPx]，照原样量。折行时收到最宽那一行（向上取整）。收窄以后平均分行可能换一种断法
     * （宽的时候断在两个字之间、窄了改断在空格处），最宽的一行更短，就按新宽度再排，直到最宽的一行等于给的宽度，
     * 最多 [MAX_PASSES] 次。返回的总是真排过的宽度，那次排出来的各行都放得下，中途停下文字也不会超出。
     */
    fun width(maxWidthPx: Int, lineWidths: (Int) -> FloatArray): Int {
        var lines = lineWidths(maxWidthPx)
        if (lines.size <= 1) return maxWidthPx
        var width = maxWidthPx
        var passes = 0
        while (passes < MAX_PASSES) {
            val widest = ceil(lines.maxOrNull() ?: break).toInt().coerceAtLeast(1)
            if (widest >= width) break
            width = widest
            lines = lineWidths(width)
            passes++
        }
        return width
    }
}

@Preview(name = "状态标签", backgroundColor = 0xFFEDBCAD, showBackground = true)
@Composable
private fun StatusChipPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip("未校准 · 相对值")
            StatusChip("声音过大，读数偏低", tone = ChipTone.Alert)
            StatusChip("需要麦克风权限", tone = ChipTone.Track)
            StatusChip("已水平", ToolboxTheme.categories.motion.container, ToolboxTheme.colors.ink)
        }
    }
}
