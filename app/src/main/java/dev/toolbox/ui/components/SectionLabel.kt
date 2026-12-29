package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 小节标签：13 sp 粗体、次要文字色，例如首页「常用 · 实时读数」、数据源页的说明。
 *
 * @param live 前面加一个红点，表示下面是实时数据。
 */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    live: Boolean = false,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (live) LiveDot()
        Text(
            text = text,
            style = ToolboxTheme.typography.sectionLabel.headingLineBreak(),
            color = ToolboxTheme.colors.inkSecondary,
            modifier = Modifier.semantics { heading() },
        )
    }
}

/**
 * 分栏标题：15 sp 粗体，可在右边跟一个浅灰小标签。用于分类页的「测量 / 发出」。
 */
@Composable
fun SectionTitle(
    text: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
) {
    // 标签较长（「各自需要相机、麦克风或附近设备权限」）时换到下一行
    FlowRow(
        modifier = modifier.heightIn(min = 26.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = ToolboxTheme.typography.secondaryButton.headingLineBreak(),
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (tag != null) Tag(tag)
    }
}

/** 一个红点：正在录制，或者下面是实时数据。一直亮着不闪，录了多久看旁边在走的时间。 */
@Composable
fun LiveDot(modifier: Modifier = Modifier, color: Color = ToolboxTheme.colors.alert) {
    Spacer(modifier.size(8.dp).background(color, CircleShape))
}

@Preview(name = "小节标签", backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SectionLabelPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("常用 · 实时读数", live = true)
            SectionLabel("这台手机上的数据源，原始读数，不做解读")
            SectionTitle("测量", tag = "需要麦克风权限")
        }
    }
}
