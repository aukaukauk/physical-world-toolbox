package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/** 说明条的配色。 */
enum class NoteTone {
    /** 白底：参照、用法、公式、限制。开头的词用 ink 粗体，正文次要文字色。 */
    Plain,

    /** 深底白字：需要特别留意的「注意」。 */
    Caution,
}

/**
 * 说明条（v2 稿各工具页和数据源页的「参照 …」「注意 …」）：开头一个粗体词，后面接一段 13 sp、行高 1.5 的说明。
 * 白底、圆角 22、内边距 16 / 14。替代水平仪、指南针页里各自写的 NoteCard。
 *
 * - [label] 开头的词，从 strings.xml 取（`ui_note_reference` 参照、`ui_note_caution` 注意、`ui_note_usage` 用法、
 *   `ui_note_formula` 公式、`ui_note_limit` 限制）；为 null 时只有正文。
 * - [content] 不为 null 时放在文字下面，这时卡片换成圆角 28、
 *   内边距 16、块间距 8，和原型一致。
 */
@Composable
fun NoteBar(
    text: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    tone: NoteTone = NoteTone.Plain,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val caution = tone == NoteTone.Caution
    val annotated = buildAnnotatedString {
        if (label != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, color = if (caution) colors.onInk else colors.ink)) { append(label) }
            append(' ')
        }
        append(text)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (caution) colors.inkFill else colors.card, if (content != null) ToolboxTheme.shapes.tile else ToolboxTheme.shapes.card)
            .padding(horizontal = 16.dp, vertical = if (content != null) 16.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(annotated, style = ToolboxTheme.typography.note, color = if (caution) colors.onInk else colors.inkSecondary)
        content?.invoke(this)
    }
}

@Preview(name = "说明条", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun NoteBarPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NoteBar("按反射式测光常数 K = 12.5 换算，适合均匀的中灰场景。", label = "参照")
            NoteBar("快速闪光可能诱发光敏性癫痫。有相关病史的人不要使用。", label = "注意", tone = NoteTone.Caution)
        }
    }
}
