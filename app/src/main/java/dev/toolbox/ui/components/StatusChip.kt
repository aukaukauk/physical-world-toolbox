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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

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
 * 胶囊形的状态标签，只显示不可点。文字太长时换行，不截断；折行时各行长度平均（[headingLineBreak]），不会只剩一个字落到下一行。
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
        ChipTone.Track -> {
            Text(
                text = text,
                style = ToolboxTheme.typography.tag.headingLineBreak(),
                color = colors.ink,
                modifier = modifier
                    .clip(ToolboxTheme.shapes.pill)
                    .background(colors.track)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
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
    Text(
        text = text,
        style = ToolboxTheme.typography.chip.headingLineBreak(),
        color = fg,
        modifier = modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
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
