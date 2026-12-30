package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 「名称 … 值」的一行资料：名称在左，值在右，长了换行、不截断。行与行只靠间距分开，不画线。
 * 传感器详情、标签内容、描述符这些只看不改的资料都用它。
 *
 * @param inset 左右边距；放进自己带边距的卡片（[ControlCard]）时传 0。
 */
@Composable
fun FactLine(name: String, value: String, modifier: Modifier = Modifier, inset: Dp = RowInset) = FactLineBody(name, modifier, inset) { FactValue(value, it) }

/** 同上，值一直在变：一秒最多换几次字，只重组右边。 */
@Composable
fun FactLine(name: String, value: () -> String, modifier: Modifier = Modifier, inset: Dp = RowInset) = FactLineBody(name, modifier, inset) {
    val text = rememberPacedText(source = value)
    FactValue(text(), it)
}

@Composable
private fun FactLineBody(name: String, modifier: Modifier, inset: Dp, value: @Composable (Modifier) -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 38.dp)
            .padding(horizontal = inset, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            name,
            Modifier.widthIn(max = 200.dp).alignByBaseline(),
            style = ToolboxTheme.typography.segment,
            color = ToolboxTheme.colors.inkSecondary,
        )
        value(Modifier.weight(1f).alignByBaseline())
    }
}

@Composable
private fun FactValue(text: String, modifier: Modifier) =
    Text(text, modifier, style = ToolboxTheme.typography.segment, color = ToolboxTheme.colors.ink, textAlign = TextAlign.End)

/** 装 [FactLine] 的白卡片。[description] 说这张卡是什么，只念给读屏。 */
@Composable
fun FactCard(modifier: Modifier = Modifier, description: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
        .whiteTile()
        .padding(vertical = 8.dp),
    content = content,
)

/** 固定几项的资料卡；一项都没有时不画。 */
@Composable
fun FactCard(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    if (facts.isNotEmpty()) FactCard(modifier) { facts.forEach { (name, value) -> FactLine(name, value) } }
}

@Preview(name = "资料行", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun FactCardPreview() {
    ToolboxTheme(reducedMotion = true) {
        FactCard(listOf("型号" to "LSM6DSO", "上报方式" to "连续上报", "支持的技术" to "NfcA · MifareUltralight · Ndef · NdefFormatable"), Modifier.padding(20.dp))
    }
}
