package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/** 列表行末尾的勾。[SELECTED] 是正选着的那一项，[IN_USE] 是也在用、但不是现在要换的，画浅一档。 */
enum class TickState { NONE, IN_USE, SELECTED }

/** 固定占一格的勾，没有勾时留空，左边的内容不挪动。纯装饰，状态由整行的语义说。 */
@Composable
fun TickMark(state: TickState, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val color by animateColorAsState(
        when (state) {
            TickState.NONE -> colors.inkSecondary.copy(alpha = 0f)
            TickState.IN_USE -> colors.inkSecondary.copy(alpha = 0.4f)
            TickState.SELECTED -> colors.ink
        },
        ToolboxTheme.motion.controlColor(),
        label = "tick",
    )
    Canvas(modifier.size(20.dp)) {
        val tick = Path().apply {
            moveTo(size.width * 0.12f, size.height * 0.54f)
            lineTo(size.width * 0.4f, size.height * 0.8f)
            lineTo(size.width * 0.9f, size.height * 0.24f)
        }
        drawPath(tick, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
