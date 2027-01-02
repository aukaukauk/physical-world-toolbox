package dev.toolbox.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme

/** 确认卡上的「不再提醒」勾选框：整行可点（≥ 48 dp），读屏念成复选框。 */
@Composable
fun DontRemindRow(checked: Boolean, accent: Color, onCheckedChange: (Boolean) -> Unit) {
    val colors = ToolboxTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .pressable(role = Role.Checkbox) { onCheckedChange(!checked) }
            .semantics { toggleableState = ToggleableState(checked) },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tickIn = animateFloatAsState(if (checked) 1f else 0f, ToolboxTheme.motion.controlColor(), label = "flash-tick")
        Canvas(Modifier.size(22.dp)) {
            val corner = CornerRadius(6.dp.toPx())
            val shown = tickIn.value
            if (shown > 0f) {
                drawRoundRect(accent, cornerRadius = corner, alpha = shown)
                val tick = Path().apply {
                    moveTo(size.width * 0.26f, size.height * 0.52f)
                    lineTo(size.width * 0.43f, size.height * 0.69f)
                    lineTo(size.width * 0.75f, size.height * 0.34f)
                }
                drawPath(tick, colors.ink, alpha = shown, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            if (shown < 1f) {
                val w = 2.dp.toPx()
                drawRoundRect(
                    colors.onInk,
                    topLeft = Offset(w / 2, w / 2),
                    size = Size(size.width - w, size.height - w),
                    cornerRadius = corner,
                    alpha = 1f - shown,
                    style = Stroke(w),
                )
            }
        }
        Text(stringResource(R.string.ui_dont_remind), style = ToolboxTheme.typography.body, color = colors.onInk)
    }
}
