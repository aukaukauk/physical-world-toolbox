package dev.toolbox.feature.textboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.toolbox.ui.components.stepBasedFontSizePx

/** 字最大、最小多大。按 dp 算，不跟系统字体大小走：这里的字本来就是撑满屏幕的。 */
private val MaxSize = 200.dp
private val MinSize = 30.dp
private val SizeStep = 2.dp

/** 排好的大字：[size] 是字号，[lines] 是一共几行，[fits] 为 false 时最小字号也放不下，要滚动。 */
internal data class BigTextFit(val size: TextUnit, val lines: Int, val fits: Boolean)

/**
 * 在 [width] × [height] 里排得下 [text] 的最大字号。英文单词不从中间断开；最小字号还放不下时就用最小字号。
 * 打字和展示用同一种算法，所以收起键盘以后只会变大，不会变样。
 */
@Composable
internal fun rememberBigTextFit(text: String, style: TextStyle, width: Dp, height: Dp): BigTextFit {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, style, width, height, measurer, density) {
        with(density) {
            val maxWidth = width.roundToPx().coerceAtLeast(1)
            val maxHeight = height.toPx()
            fun layout(px: Float) = measurer.measure(
                text = text,
                style = style.copy(fontSize = px.toSp(), lineHeight = LINE_HEIGHT.em),
                constraints = Constraints(maxWidth = maxWidth),
            )
            fun fits(px: Float): Boolean {
                val result = layout(px)
                return result.size.height <= maxHeight && result.multiParagraph.intrinsics.minIntrinsicWidth <= maxWidth
            }
            val px = stepBasedFontSizePx(MinSize.toPx(), MaxSize.toPx(), SizeStep.toPx(), ::fits)
            val result = layout(px)
            BigTextFit(px.toSp(), result.lineCount, result.size.height <= maxHeight)
        }
    }
}

/** 行高是字号的几倍。 */
internal const val LINE_HEIGHT = 1.2f
