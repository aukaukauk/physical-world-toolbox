package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 分段切换：浅灰底槽里两到三个等宽的胶囊，选中的一格是深底白字。
 * 原型里用于首页「工具 / 数据源」和指南针「磁北 / 真北」。
 *
 * 每一格的可点击区域是整格（含底槽的 4 dp 内边距），高 48 dp；胶囊本身 40 dp 高。
 * 大字体下胶囊随文字长高，文字可以换行，不会被截断。
 *
 * @param labels 每一格的文字，从 strings.xml 取。
 * @param selectedIndex 当前选中的格。
 * @param onSelect 点了某一格；点已选中的格也会回调，由调用方决定是否忽略。
 * @param disabledIndices 不可点的格，文字变淡，没有按下反馈，读屏会念「已停用」。
 */
@Composable
fun SegmentedToggle(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    disabledIndices: Set<Int> = emptySet(),
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.track)
            .height(IntrinsicSize.Min)
            .selectableGroup(),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val enabled = index !in disabledIndices
            val interaction = remember { MutableInteractionSource() }
            val bg by animateColorAsState(
                targetValue = if (selected) colors.ink else Color.Transparent,
                animationSpec = motion.controlColor(),
                label = "segment-bg",
            )
            val fg by animateColorAsState(
                targetValue = when {
                    selected -> colors.onInk
                    enabled -> colors.ink
                    else -> colors.inkSecondary
                },
                animationSpec = motion.controlColor(),
                label = "segment-fg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        role = Role.Tab,
                        interactionSource = interaction,
                        indication = null,
                        onClick = { onSelect(index) },
                    )
                    // 底槽内边距 4 dp，相邻两格之间也是 4 dp（各让 2 dp）
                    .padding(
                        start = if (index == 0) 4.dp else 2.dp,
                        end = if (index == labels.lastIndex) 4.dp else 2.dp,
                        top = 4.dp,
                        bottom = 4.dp,
                    )
                    .pressScale(interaction)
                    .clip(ToolboxTheme.shapes.pill)
                    .background(bg)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = ToolboxTheme.typography.segment,
                    color = fg,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Preview(name = "分段切换", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun SegmentedTogglePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            var a by remember { mutableIntStateOf(0) }
            SegmentedToggle(listOf("工具", "数据源"), a, { a = it })
            SegmentedToggle(listOf("磁北", "真北"), 0, {}, disabledIndices = setOf(1))
        }
    }
}
