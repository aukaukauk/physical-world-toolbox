package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 白卡片里列表的一行：左边可以有图形，中间名称和一行说明，右边是读数或按钮。行与行只靠间距分开，不画线。
 * 全应用的列表共用这一种样子；装行的卡片用 [SignalList] 或 [SettingGroup]。
 *
 * @param description 读屏念的整句；为 null 时把行里的字连起来念。
 * @param captionLines 说明最多几行。
 * @param selected 几行里选一行时传，选中的行垫一层 [selectedColor]；不是选择列表时为 null。
 * @param onClick 不为 null 时整行可以点，[onClickLabel] 是读屏念的动作。
 */
@Composable
fun ListRow(
    title: String,
    caption: String?,
    modifier: Modifier = Modifier,
    description: String? = null,
    titleLines: Int = 1,
    captionLines: Int = 1,
    enabled: Boolean = true,
    selected: Boolean? = null,
    selectedColor: Color = ToolboxTheme.colors.track,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val press = if (onClick == null) {
        Modifier
    } else {
        Modifier.pressable(enabled = enabled, role = if (selected == null) Role.Button else Role.RadioButton, onClickLabel = onClickLabel, onClick = onClick)
    }
    val spoken = if (description == null) {
        Modifier.semantics(mergeDescendants = true) { selected?.let { this.selected = it } }
    } else {
        Modifier.semantics {
            contentDescription = description
            selected?.let { this.selected = it }
        }
    }
    val fill = if (selected == null) {
        Modifier.padding(horizontal = RowInset)
    } else {
        val color by animateColorAsState(
            if (selected) selectedColor else selectedColor.copy(alpha = 0f),
            ToolboxTheme.motion.controlColor(),
            label = "list-row",
        )
        Modifier.padding(horizontal = FillInset).filled(ToolboxTheme.shapes.row) { color }.padding(horizontal = RowInset - FillInset)
    }
    ListRowBody(title, caption, modifier.then(press).then(spoken).then(fill), silent = description != null, titleLines, captionLines, enabled, leading, trailing)
}

/** 行里的排版。[modifier] 放交互、读屏和左右边距；[silent] 时行里的字不单独念。 */
@Composable
internal fun ListRowBody(
    title: String,
    caption: String?,
    modifier: Modifier,
    silent: Boolean,
    titleLines: Int = 1,
    captionLines: Int = 1,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(
            Modifier.weight(1f).then(if (silent) Modifier.clearAndSetSemantics { } else Modifier),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                title,
                style = typography.cardTitle,
                color = if (enabled) colors.ink else colors.inkSecondary,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (!caption.isNullOrEmpty()) {
                Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = captionLines, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke(this)
    }
}

/** 行右边的读数，[unit] 小一号跟在后面；整行有自己的读屏句子时传 [silent]。 */
@Composable
fun RowReading(value: String, unit: String? = null, silent: Boolean = true) {
    val colors = ToolboxTheme.colors
    Row(
        if (silent) Modifier.clearAndSetSemantics { } else Modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        NumericText(value, Modifier.alignByBaseline(), style = ToolboxTheme.typography.readingStat, color = colors.ink, autoShrink = false)
        if (!unit.isNullOrEmpty()) Text(unit, Modifier.alignByBaseline(), style = ToolboxTheme.typography.label, color = colors.ink)
    }
}

internal val RowInset = 18.dp
private val FillInset = 6.dp

@Preview(name = "列表行", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ListRowPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SignalList {
                ListRow("GPS 12 · L1 + L5", "仰角 42° · 3 分 20 秒", trailing = { RowReading("+1.24", "TECU") })
                ListRow("客厅空调", "12 个按键 · 原始码", onClick = {})
            }
            SignalList {
                ListRow("Home-5G", "5 GHz · 信道 149", selected = true, onClick = {}, trailing = { RowReading("3.42", "m") })
                ListRow("Office", "5 GHz · 信道 36", selected = false, onClick = {}, trailing = { RowReading("8.10", "m") })
            }
        }
    }
}
