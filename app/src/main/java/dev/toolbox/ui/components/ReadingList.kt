package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 一张白卡片，里面一行一个读数：左边名称，右边数值。读数有主有次、一排卡片放不下时用它，比一格格小卡片好扫。
 * 里面放 [ReadingRow]、[ReadingListMore]。
 */
@Composable
fun ReadingList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.panel)
            .background(ToolboxTheme.colors.card)
            .padding(vertical = 6.dp),
        content = content,
    )
}

/**
 * [ReadingList] 的一行。[value] 从没有到有、换一种内容时淡入淡出（[valueKind] 变了才算），数字平时跳动直接换。
 *
 * @param value 空字符串表示还没有读数，先空着。
 * @param unit 跟在数值后面的单位，字小一号。
 * @param numeric 数值是数字；为 false 时是一句话（「信号丢失」），用普通标题字。
 * @param first 第一行上面没有分隔线。
 * @param onClick 不为 null 时整行可以点，右边多一个箭头。
 * @param trailing 放在数值右边的小按钮（「归零」），和 [onClick] 不同时用。
 */
@Composable
fun ReadingRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    numeric: Boolean = true,
    valueKind: Any? = value.isEmpty(),
    first: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val swap = rememberValueSwap(valueKind, RowValue(value, unit, numeric))
    ListLine(label, first, modifier.then(if (onClick != null) Modifier.pressable(enabled = enabled, onClick = onClick) else Modifier)) {
        val shown = swap.shown
        Row(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = swap.alpha() },
            horizontalArrangement = Arrangement.End,
        ) {
            if (shown.numeric) {
                NumericText(
                    shown.text,
                    style = typography.readingStat,
                    color = colors.ink,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .alignByBaseline(),
                )
                if (shown.unit != null && shown.text.isNotEmpty()) {
                    Spacer(Modifier.width(5.dp))
                    Text(shown.unit, style = typography.cardTitle, color = colors.ink, maxLines = 1, modifier = Modifier.alignByBaseline())
                }
            } else {
                Text(shown.text, style = typography.cardTitle, color = colors.ink, textAlign = TextAlign.End)
            }
        }
        if (onClick != null) {
            Spacer(Modifier.width(8.dp))
            RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

private data class RowValue(val text: String, val unit: String?, val numeric: Boolean)

/**
 * [ReadingList] 最后一行「更多」：点一下在下面展开次要的几行（[content]），再点收起。
 *
 * @param value 右边箭头前的一句话（「未校准」），换了内容时淡入淡出。
 * @param stateText 读屏念的现在是展开还是收起。
 */
@Composable
fun ReadingListMore(
    label: String,
    stateText: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    value: String = "",
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = ToolboxTheme.motion
    val turn = animateFloatAsState(if (expanded) -180f else 0f, motion.control(), label = "more-chevron")
    ListLine(
        label,
        first = false,
        Modifier
            .pressable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = stateText },
    ) {
        val swap = rememberValueSwap(value, value)
        Text(
            swap.shown,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = swap.alpha() },
        )
        Spacer(Modifier.width(8.dp))
        RowChevron(Modifier.graphicsLayer { rotationZ = turn.value })
    }
    AnimatedVisibility(visible = expanded, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        Column(content = content)
    }
}

@Composable
private fun ListLine(label: String, first: Boolean, modifier: Modifier, trailing: @Composable RowScope.() -> Unit) {
    val colors = ToolboxTheme.colors
    Row(
        modifier = modifier
            .semantics(mergeDescendants = true) { }
            .fillMaxWidth()
            .drawBehind {
                val inset = 20.dp.toPx()
                if (!first) drawLine(colors.track, Offset(inset, 0f), Offset(size.width - inset, 0f), 1.dp.toPx())
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = ToolboxTheme.typography.cardTitle, color = colors.inkSecondary)
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

/** 朝下的小箭头；要别的方向由调用方转。 */
@Composable
private fun RowChevron(modifier: Modifier) {
    val color = ToolboxTheme.colors.inkSecondary
    Canvas(modifier.size(14.dp)) {
        val path = Path().apply {
            moveTo(size.width * 0.14f, size.height * 0.32f)
            lineTo(size.width * 0.5f, size.height * 0.68f)
            lineTo(size.width * 0.86f, size.height * 0.32f)
        }
        drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Preview(name = "读数列表", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ReadingListPreview() {
    ToolboxTheme(reducedMotion = true) {
        var open by remember { mutableStateOf(true) }
        ReadingList(Modifier.padding(20.dp)) {
            ReadingRow("精度", "±3.2", unit = "m", first = true)
            ReadingRow("海拔", "")
            ReadingRow("速度", "信号丢失", numeric = false)
            ReadingRow("卫星", "18", unit = "颗", onClick = {})
            ReadingListMore("更多", "已展开", open, { open = !open }) {
                ReadingRow("椭球高", "52.4", unit = "m")
            }
        }
    }
}
