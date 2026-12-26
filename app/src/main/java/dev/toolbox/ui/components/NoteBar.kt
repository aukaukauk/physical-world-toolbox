package dev.toolbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.drawSmoothRoundRect
import kotlin.math.roundToInt

/** 说明条的配色。 */
enum class NoteTone {
    /** 白底：参照、用法、公式、限制。开头的词用 ink 粗体，正文次要文字色。 */
    Plain,

    /** 深底白字：需要特别留意的「注意」（频闪灯的光敏性癫痫提示）。 */
    Caution,
}

/**
 * 说明条（v2 稿各工具页和数据源页的「参照 …」「注意 …」）：开头一个粗体词，后面接一段 13 sp、行高 1.5 的说明。
 * 白底、圆角 22、内边距 16 / 14。替代水平仪、指南针页里各自写的 NoteCard。
 *
 * - [label] 开头的词，从 strings.xml 取（`ui_note_reference` 参照、`ui_note_caution` 注意、`ui_note_usage` 用法、
 *   `ui_note_formula` 公式、`ui_note_limit` 限制）；为 null 时只有正文。
 * - [content] 不为 null 时放在文字下面（数据源页「参照」下面的刻度条 [ReferenceScale]），这时卡片换成圆角 28、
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
            .clip(if (content != null) ToolboxTheme.shapes.tile else ToolboxTheme.shapes.card)
            .background(if (caution) colors.inkFill else colors.card)
            .padding(horizontal = 16.dp, vertical = if (content != null) 16.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(annotated, style = ToolboxTheme.typography.note, color = if (caution) colors.onInk else colors.inkSecondary)
        content?.invoke(this)
    }
}

/** 刻度条下面的一个刻度文字：[at] 是 0..1 的位置。 */
@Immutable
data class ScaleMark(val at: Float, val text: String)

/**
 * 参照刻度条（v2 数据源页「参照」下面）：12 高的浅灰底轨，上面一段 [referenceBand] 色的「正常范围」，
 * 一个 20 dp 的深色圆点表示当前值，下面一排刻度文字（11 / 700 次要文字，等宽数字）。
 *
 * [position] 是 0..1 的当前位置，**在绘制阶段读**（传 lambda），读数每秒几十次也只重绘这一条。
 * 圆点只在 2%–98% 之间移动，贴边时不会被裁一半。装饰图形，读屏跳过（读数在上面的主读数区）。
 *
 * @param band 正常范围，0..1，例如 9.81 附近 `0.465f..0.515f`；为 null 时不画。
 */
@Composable
fun ReferenceScale(
    position: () -> Float?,
    modifier: Modifier = Modifier,
    band: ClosedFloatingPointRange<Float>? = null,
    marks: List<ScaleMark> = emptyList(),
) {
    val colors = ToolboxTheme.colors
    // 底轨是平滑胶囊，和主题里的胶囊一样；路径只在宽度变了时重建，圆点每秒动几十次也不重算
    val trackPath = remember { SmoothRoundRectPath() }
    // 有了读数时圆点在当时的位置淡入，没有了停在最后的位置淡出；读数变化直接画，不重组
    val current by rememberUpdatedState(position)
    val known by remember { derivedStateOf { current()?.isFinite() == true } }
    val presence = rememberPresence(known)
    val last = remember { floatArrayOf(0f) }
    Column(modifier.fillMaxWidth().clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(20.dp),
        ) {
            val trackH = 12.dp.toPx()
            val top = (size.height - trackH) / 2f
            drawSmoothRoundRect(trackPath, colors.track, Offset(0f, top), Size(size.width, trackH), cornerRadius = trackH / 2f)
            if (band != null) {
                val s = band.start.coerceIn(0f, 1f) * size.width
                val e = band.endInclusive.coerceIn(0f, 1f) * size.width
                drawRect(colors.referenceBand, Offset(s, top), Size(e - s, trackH))
            }
            val p = position()
            if (p != null && p.isFinite()) last[0] = p
            val alpha = presence.value
            if (alpha > 0f) {
                val x = last[0].coerceIn(0.02f, 0.98f) * size.width
                drawCircle(colors.ink, radius = size.height / 2f, center = Offset(x, size.height / 2f), alpha = alpha)
            }
        }
        if (marks.isNotEmpty()) ScaleMarks(marks)
    }
}

/** 刻度文字：按位置摆，第一个左对齐、最后一个右对齐、中间的居中，都不出界。 */
@Composable
private fun ScaleMarks(marks: List<ScaleMark>) {
    val style = ToolboxTheme.typography.numericAxis.copy(fontWeight = FontWeight.Bold)
    Layout(
        content = { marks.forEach { Text(it.text, style = style, color = ToolboxTheme.colors.inkSecondary) } },
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val placeables = measurables.map { it.measure(Constraints()) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            placeables.forEachIndexed { i, p ->
                val center = (marks[i].at.coerceIn(0f, 1f) * width).roundToInt()
                val x = (center - p.width / 2).coerceIn(0, (width - p.width).coerceAtLeast(0))
                p.placeRelative(x, 0)
            }
        }
    }
}

@Preview(name = "说明条", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun NoteBarPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            NoteBar("按反射式测光常数 K = 12.5 换算，适合均匀的中灰场景。", label = "参照")
            NoteBar("快速闪光可能诱发光敏性癫痫。有相关病史的人不要使用。", label = "注意", tone = NoteTone.Caution)
            NoteBar("手机静止时，合成值约等于重力加速度 9.81 m/s²。", label = "参照") {
                ReferenceScale(
                    position = { 9.83f / 20f },
                    band = 0.465f..0.515f,
                    marks = listOf(ScaleMark(0f, "0"), ScaleMark(0.49f, "9.81"), ScaleMark(1f, "20")),
                )
            }
        }
    }
}
