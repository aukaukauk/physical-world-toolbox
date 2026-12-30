package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/** 小节标签：13 sp 粗体、次要文字色，例如数据源页的说明。 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = ToolboxTheme.typography.sectionLabel.headingLineBreak(),
        color = ToolboxTheme.colors.inkSecondary,
        modifier = modifier.semantics { heading() },
    )
}

/** 分栏标题：15 sp 粗体。用于分类页的「测量 / 发出」。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = ToolboxTheme.typography.secondaryButton.headingLineBreak(),
        color = ToolboxTheme.colors.ink,
        modifier = modifier.heightIn(min = 26.dp).semantics { heading() },
    )
}

@Preview(name = "小节标签", backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SectionLabelPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("这台手机上的数据源，原始读数，不做解读")
            SectionTitle("测量")
        }
    }
}
