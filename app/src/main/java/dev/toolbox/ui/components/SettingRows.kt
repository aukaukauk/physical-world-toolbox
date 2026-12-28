package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/** 一组设置：一张白卡片，里面一行一项（[SwitchRow]、[LinkRow]、[ValueRow]）。 */
@Composable
fun SettingGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(vertical = 6.dp),
        content = content,
    )
}

/** 一组设置上面的小标题，和卡片里的字左对齐。 */
@Composable
fun SettingGroupLabel(text: String, modifier: Modifier = Modifier) =
    SectionLabel(text, modifier.padding(start = RowPadding, top = 4.dp))

/** 带开关的一行，整行可点。读屏念成「名称，说明，开关，已开启」。 */
@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    ToggleHaptic(checked, "SwitchRow")
    val interaction = remember { MutableInteractionSource() }
    SettingRow(
        title = title,
        note = note,
        modifier = modifier.toggleable(
            value = checked,
            interactionSource = interaction,
            indication = PressScaleIndication,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    ) { SwitchMark(checked) }
}

/** 点进另一页的一行，右边是现在的值 [value] 和箭头。[valueDescription] 是读屏念的值，不传就念 [value]。 */
@Composable
fun LinkRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    value: String? = null,
    valueDescription: String? = null,
    numeric: Boolean = false,
) = SettingRow(title, note, modifier.pressable(onClick = onClick)) {
    if (value != null) RowValue(value, numeric, valueDescription)
    RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
}

/** 只有名称和值的一行，不能点。 */
@Composable
fun ValueRow(title: String, value: String, modifier: Modifier = Modifier, note: String? = null, numeric: Boolean = false) =
    SettingRow(title, note, modifier.semantics(mergeDescendants = true) { }) { RowValue(value, numeric, null) }

@Composable
private fun RowValue(value: String, numeric: Boolean, description: String?) {
    val typography = ToolboxTheme.typography
    val semantics = if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier
    if (numeric) {
        NumericText(value, style = typography.readingInline, color = ToolboxTheme.colors.inkSecondary, modifier = semantics, autoShrink = false)
    } else {
        Text(
            value,
            style = typography.note.headingLineBreak(),
            color = ToolboxTheme.colors.inkSecondary,
            textAlign = TextAlign.End,
            modifier = semantics.widthIn(max = ValueMaxWidth),
        )
    }
}

/** 一行的骨架：左边名称和说明，右边 [trailing]。[modifier] 放交互，包住整行。右边先排、靠边，名称用剩下的宽度。 */
@Composable
internal fun SettingRow(title: String, note: String?, modifier: Modifier, trailing: @Composable () -> Unit) {
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .padding(horizontal = RowPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = typography.cardTitle.headingLineBreak(), color = colors.ink)
            if (note != null) Text(note, style = typography.note, color = colors.inkSecondary)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { trailing() }
    }
}

/** 开关的图形：圆钮在左是关、在右是开。只画，不处理点击。 */
@Composable
private fun SwitchMark(checked: Boolean) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val position = animateFloatAsState(if (checked) 1f else 0f, motion.control(), label = "switch-knob")
    val track by animateColorAsState(if (checked) colors.inkFill else colors.switchOff, motion.controlColor(), label = "switch-track")
    Canvas(Modifier.size(width = 56.dp, height = 34.dp)) {
        val radius = size.height / 2f
        drawRoundRect(track, cornerRadius = CornerRadius(radius))
        val knob = radius - 4.dp.toPx()
        drawCircle(colors.card, knob, Offset(radius + position.value * (size.width - 2 * radius), radius))
    }
}

private val RowPadding = 20.dp
private val RowMinHeight = 54.dp

/** 右边的值最宽多少，再长换行，不挤掉左边的名称。 */
private val ValueMaxWidth = 160.dp

@Preview(name = "设置行", widthDp = 373, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "设置行 · 窄屏大字", widthDp = 360, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SettingRowsPreview() {
    ToolboxTheme(reducedMotion = true) {
        var on by remember { mutableStateOf(true) }
        Column(Modifier.padding(ToolboxDimens.ScreenPadding), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap)) {
            SettingGroupLabel("通用")
            SettingGroup {
                SwitchRow("触感反馈", on, { on = it })
                SwitchRow("缺硬件的工具", false, {}, note = "这台手机用不了")
                LinkRow("首页读数", {}, value = "照度计、水平仪、电池温度")
                LinkRow("显示的工具", {}, value = "50 / 57", numeric = true)
                ValueRow("版本", "0.0.1", numeric = true)
            }
        }
    }
}
