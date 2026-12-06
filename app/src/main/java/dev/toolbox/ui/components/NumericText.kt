package dev.toolbox.ui.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.AnnotatedString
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
 * 需要缩小的情况只在位数变化时出现，平时字号不会跳。放得下时每次文字变化只试排一次（[ShrinkToFit]）。
 *
 * @param style 一般取 [ToolboxTheme.typography] 里的 reading* 样式。
 * @param color 不指定时用 style 的颜色，再没有就用 LocalContentColor。
 * @param autoShrink 设为 false 时固定字号，放不下就裁掉（只在确定放得下时用）。
 * @param onFontSizeResolved 每次重新排版后告诉调用方实际用的字号（自动缩小以后的）；[ReadingCardRow] 靠它让一排读数字号一致。
 * @param keepLineHeight 自动缩小以后仍占原字号的行高，缩小的字形贴底（见 [tightLineBox]）；[HeroReading] 用它让主读数区不随位数变矮。
 */
@Composable
fun NumericText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingCard,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Unspecified,
    minFontSize: TextUnit = NumericMinFontSize,
    autoShrink: Boolean = true,
    onFontSizeResolved: ((TextUnit) -> Unit)? = null,
    keepLineHeight: Boolean = false,
) {
    val resolvedColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val merged = style.merge(color = resolvedColor, textAlign = textAlign)
    // 自动缩小后实际用的字号，在文字测量时写入，紧接着由 tightLine 读取（同一次测量内，不需要状态）
    val resolvedSize = remember { arrayOf(style.fontSize) }
    val shrinks = autoShrink && style.fontSize.isSp
    BasicText(
        text = text,
        modifier = modifier.tightLine(
            lineHeight = style.lineHeight,
            resolvedSize = resolvedSize,
            // 不自动缩小时字号就是样式字号，没有「原字号」可保留
            keepFrom = if (keepLineHeight && shrinks) FitRange(minOf(minFontSize, style.fontSize), style.fontSize) else null,
        ),
        style = merged,
        onTextLayout = {
            resolvedSize[0] = it.layoutInput.style.fontSize
            onFontSizeResolved?.invoke(it.layoutInput.style.fontSize)
        },
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        autoSize = if (shrinks) {
            remember(minFontSize, style.fontSize) {
                ShrinkToFit(minFontSize = minOf(minFontSize, style.fontSize), maxFontSize = style.fontSize, stepSize = NumericShrinkStep)
            }
        } else {
            null
        },
    )
}

/** [NumericText] 自动缩小时默认最小缩到多大。 */
internal val NumericMinFontSize = 10.sp

/** [NumericText] 自动缩小一档缩多少。 */
internal val NumericShrinkStep = 1.sp

/**
 * 自动缩小字号。选出的字号和 `TextAutoSize.StepBased`（同样的最小、最大字号和 1 sp 步长）**完全一样**，
 * 只是平时少量几轮：读数每变一次，StepBased 都要在最小到最大字号之间二分试排七八次；
 * 这里先按最大字号排一次，放得下（绝大多数时候）就不再试排，直接按「每一档都放得下」走完同样的二分，得到同样的字号。
 * 放不下时照 StepBased 原样逐轮试排。见 [stepBasedFontSizePx]、[shrinkToFitFontSizePx]。
 *
 * 只适用于 [TextOverflow.Clip]（[NumericText] 固定用它）：「放不下」就是排出来超宽或超高。
 */
private class ShrinkToFit(
    private val minFontSize: TextUnit,
    private val maxFontSize: TextUnit,
    private val stepSize: TextUnit,
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val px = shrinkToFitFontSizePx(minFontSize.toPx(), maxFontSize.toPx(), stepSize.toPx()) { size ->
            val layout = performLayout(constraints, text, size.toSp())
            !layout.didOverflowWidth && !layout.didOverflowHeight
        }
        return px.toSp()
    }

    override fun equals(other: Any?): Boolean =
        other is ShrinkToFit && other.minFontSize == minFontSize && other.maxFontSize == maxFontSize && other.stepSize == stepSize

    override fun hashCode(): Int = (minFontSize.hashCode() * 31 + maxFontSize.hashCode()) * 31 + stepSize.hashCode()
}

/**
 * `TextAutoSize.StepBased` 选字号的算法，逐句照抄（Compose Foundation 1.13）：在 [minPx]..[maxPx] 之间二分，
 * 区间小于一个步长时停，向下取到整档，再试一下高一档放不放得下。单位是像素。纯函数，单元测试覆盖。
 *
 * @param fits 按这个字号排，放不放得下。
 */
internal inline fun stepBasedFontSizePx(minPx: Float, maxPx: Float, stepPx: Float, fits: (Float) -> Boolean): Float {
    var lo = minPx
    var hi = maxPx
    var mid = (lo + hi) / 2f
    while (hi - lo >= stepPx) {
        if (fits(mid)) lo = mid else hi = mid
        mid = (lo + hi) / 2f
    }
    var result = floor(((lo - minPx) / stepPx).toDouble()).toFloat() * stepPx + minPx
    if (result + stepPx <= maxPx && fits(result + stepPx)) result += stepPx
    return result
}

/**
 * 和 [stepBasedFontSizePx] 选出同样的字号，先只试排最大字号：放得下时，字号越小越放得下，
 * 二分里试的每一档（都不超过最大字号）也都放得下，所以不用真的去排，结果一样。
 */
internal inline fun shrinkToFitFontSizePx(minPx: Float, maxPx: Float, stepPx: Float, fits: (Float) -> Boolean): Float =
    if (fits(maxPx)) stepBasedFontSizePx(minPx, maxPx, stepPx) { true } else stepBasedFontSizePx(minPx, maxPx, stepPx, fits)

/**
 * 放得下时 [NumericText]（默认最小字号）实际用的字号，像素。
 *
 * 自动缩小的字号按「最小字号 + 整数个步长」分档，放得下时取不超过样式字号的最高一档（[shrinkToFitFontSizePx]），
 * 所以不一定正好是样式字号：字体倍数在 1.03 以上时 sp 换成像素不是线性的，字越大放大得越少，
 * 档距却按 1 sp 在小字号那一头换算，例如 24 sp 在 1.5 倍下落在约 22 sp 那一档。
 * 和 [ShrinkToFit] 用同样的最小字号、步长和算法，结果逐位相同。纯函数，单元测试覆盖。
 *
 * @param styleSp 样式字号（sp）。
 * @param spToPx 按当前的屏幕密度和字体倍数把 sp 换成像素，和排版用的换算相同。
 */
internal fun numericFitFontPx(styleSp: Float, spToPx: (Float) -> Float): Float =
    shrinkToFitFontSizePx(
        minPx = spToPx(min(NumericMinFontSize.value, styleSp)),
        maxPx = spToPx(styleSp),
        stepPx = spToPx(NumericShrinkStep.value),
    ) { true }

/** 自动缩小的字号范围：最小、最大（样式字号），都是 sp。 */
private class FitRange(val min: TextUnit, val max: TextUnit)

/**
 * 让单行读数的高度等于「字号 × 行高倍数」，多出来的字体行距上下各裁一半，对应 CSS 的 `line-height: 1`。
 *
 * 当前的 Compose / Android 组合下，比字体自带行距更小的 lineHeight 不生效
 * （Space Grotesk 自带约 1.27 em），所以在布局这一层收紧。基线跟着一起上移，基线对齐不受影响。
 * 字形超出的部分照常绘制，不裁切。
 *
 * 给了 [keepFrom]（`keepLineHeight`）时高度按原字号算：读数被自动缩小以后，这一行仍和放得下时一样高，
 * 缩小的字形贴底，基线基本停在原来的位置（只差下伸部分随字号变小的那一点）。原字号取放得下时实际用的那一档
 * （和 [ShrinkToFit] 同样的最小字号、步长和算法），所以没缩小时高度和不保留时一个像素都不差。
 *
 * 量文字时高度不设上限：自动缩小只该看宽度。如果把父布局的高度上限（例如 [ReadingCardRow] 给的固定高度，
 * 正好是收紧后的高度）交给文字，自动缩小会按字体自带行距判断「放不下」而缩小，缩小后高度更小，
 * 下一次布局给的上限也更小……一路缩到最小字号。
 */
private fun Modifier.tightLine(lineHeight: TextUnit, resolvedSize: Array<TextUnit>, keepFrom: FitRange?): Modifier {
    if (!lineHeight.isEm) return this
    val factor = lineHeight.value
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val size = resolvedSize[0]
        val target = if (size.isSp) (size.toPx() * factor).roundToInt() else placeable.height
        val fullTarget = if (keepFrom != null && size.isSp) {
            // 放得下时 ShrinkToFit 交回的就是这一档（换成 sp），这里按同样的换算算出它的行高
            val fitPx = shrinkToFitFontSizePx(keepFrom.min.toPx(), keepFrom.max.toPx(), NumericShrinkStep.toPx()) { true }
            (fitPx.toSp().toPx() * factor).roundToInt()
        } else {
            target
        }
        val box = tightLineBox(placeable.height, target, fullTarget, keepFrom != null, constraints.minHeight, constraints.maxHeight)
        layout(placeable.width, box.height) { placeable.place(0, box.y) }
    }
}

/** [tightLineBox] 的结果：这一行多高、文字往下放多少（负数是往上），像素。 */
internal data class TightBox(val height: Int, val y: Int)

/**
 * 收紧以后单行读数的高度和文字的位置，像素。纯函数，单元测试覆盖。
 *
 * 收紧的高度是 `tight = min(shrunkTargetPx, placeableHeight)`（实际字号 × 行高倍数，不超过字体自带的行高），
 * 文字上下各裁一半。[keep] 为 true 且读数被缩小了（[shrunkTargetPx] < [fullTargetPx]）时，高度补到原字号的
 * [fullTargetPx]，收紧后的字形放在这一行的底部；否则高度就是 `tight`，和不保留时一样。高度最后按 [minHeight]..[maxHeight] 夹住。
 *
 * @param placeableHeight 文字按字体自带行距排出来多高。
 * @param shrunkTargetPx 实际字号 × 行高倍数，四舍五入。
 * @param fullTargetPx 放得下时那一档字号 × 行高倍数，四舍五入；没缩小时和 [shrunkTargetPx] 相等。
 */
internal fun tightLineBox(
    placeableHeight: Int,
    shrunkTargetPx: Int,
    fullTargetPx: Int,
    keep: Boolean,
    minHeight: Int,
    maxHeight: Int,
): TightBox {
    val tight = min(shrunkTargetPx, placeableHeight)
    if (!keep || shrunkTargetPx >= fullTargetPx) {
        val height = tight.coerceIn(minHeight, maxHeight)
        return TightBox(height, -(placeableHeight - height) / 2)
    }
    val height = max(tight, fullTargetPx).coerceIn(minHeight, maxHeight)
    return TightBox(height, (height - tight) - (placeableHeight - tight) / 2)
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
