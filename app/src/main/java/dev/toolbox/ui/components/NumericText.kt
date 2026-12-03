package dev.toolbox.ui.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 单行读数文字。用 Space Grotesk 的读数样式时，数字等宽，跳动时宽度不变。
 *
 * 放不下时自动缩小字号（最小到 [minFontSize]），而不是截断或换行：
 * 窄屏和大字体下，104 sp 的主读数、三格读数卡里的数字都可能放不下。
 * 需要缩小的情况只在位数变化时出现，平时字号不会跳。
 *
 * @param style 一般取 [ToolboxTheme.typography] 里的 reading* 样式。
 * @param color 不指定时用 style 的颜色，再没有就用 LocalContentColor。
 * @param autoShrink 设为 false 时固定字号，放不下就裁掉（只在确定放得下时用）。
 */
@Composable
fun NumericText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingCard,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
    minFontSize: TextUnit = 10.sp,
    autoShrink: Boolean = true,
) {
    val resolvedColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val merged = style.merge(color = resolvedColor, textAlign = textAlign)
    // 自动缩小后实际用的字号，在文字测量时写入，紧接着由 tightLine 读取（同一次测量内，不需要状态）
    val resolvedSize = remember { arrayOf(style.fontSize) }
    BasicText(
        text = text,
        modifier = modifier.tightLine(style.lineHeight, resolvedSize),
        style = merged,
        onTextLayout = { resolvedSize[0] = it.layoutInput.style.fontSize },
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        autoSize = if (autoShrink && style.fontSize.isSp) {
            TextAutoSize.StepBased(
                minFontSize = minOf(minFontSize, style.fontSize),
                maxFontSize = style.fontSize,
                stepSize = 1.sp,
            )
        } else {
            null
        },
    )
}

/**
 * 让单行读数的高度等于「字号 × 行高倍数」，多出来的字体行距上下各裁一半，对应 CSS 的 `line-height: 1`。
 *
 * 当前的 Compose / Android 组合下，比字体自带行距更小的 lineHeight 不生效
 * （Space Grotesk 自带约 1.27 em），所以在布局这一层收紧。基线跟着一起上移，基线对齐不受影响。
 * 字形超出的部分照常绘制，不裁切。
 *
 * 量文字时高度不设上限：自动缩小只该看宽度。如果把父布局的高度上限（例如 [ReadingCardRow] 给的固定高度，
 * 正好是收紧后的高度）交给文字，自动缩小会按字体自带行距判断「放不下」而缩小，缩小后高度更小，
 * 下一次布局给的上限也更小……一路缩到最小字号。
 */
private fun Modifier.tightLine(lineHeight: TextUnit, resolvedSize: Array<TextUnit>): Modifier {
    if (!lineHeight.isEm) return this
    val factor = lineHeight.value
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val size = resolvedSize[0]
        val target = if (size.isSp) (size.toPx() * factor).roundToInt() else placeable.height
        val height = min(target, placeable.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, height) { placeable.place(0, -(placeable.height - height) / 2) }
    }
}

private fun minOf(a: TextUnit, b: TextUnit): TextUnit = if (a.value <= b.value) a else b

@Preview(name = "读数文字 · 自动缩小", widthDp = 200)
@Composable
private fun NumericTextPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column {
            NumericText("318", style = ToolboxTheme.typography.readingHero)
            // 只有 120 dp 宽，自动缩小
            NumericText("12.3k", style = ToolboxTheme.typography.readingHero, modifier = Modifier.width(120.dp))
            NumericText("+12.3°", style = ToolboxTheme.typography.readingCardLarge, modifier = Modifier.width(72.dp))
        }
    }
}
