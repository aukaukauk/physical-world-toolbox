package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import dev.toolbox.ui.theme.pingPong
import dev.toolbox.ui.theme.rememberCoarseLoopProgress

/**
 * 小节标签：13 sp 粗体、次要文字色，例如首页「常用 · 实时读数」、数据源页的说明。
 *
 * @param live 前面加一个闪烁的红点，表示下面是实时数据（原型 `blink 1.4s`）。
 *   「减少动态效果」时红点常亮。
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

/**
 * 8 dp 的警示红圆点，透明度在 0.25 和 1 之间往返，周期 1.4 s。
 *
 * @param blinking 被别的东西整个盖住、看不见时传 false：停在那一刻，不为它重画；露出来以后接着闪。
 */
@Composable
fun LiveDot(modifier: Modifier = Modifier, color: Color = ToolboxTheme.colors.alert, blinking: Boolean = true) {
    val progress = rememberCoarseLoopProgress(1400, running = blinking)
    LiveCanvas(modifier.size(8.dp)) {
        val alpha = progress?.let { 0.25f + 0.75f * pingPong(it.value) } ?: 1f
        drawCircle(color, alpha = alpha)
    }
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
