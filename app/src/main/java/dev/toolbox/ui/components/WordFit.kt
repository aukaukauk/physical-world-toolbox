package dev.toolbox.ui.components

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.math.min

/**
 * 整词放不下才缩小的自动字号，给可以换行的短文字用（读数卡的标签和说明这类）。
 *
 * 平时按 [maxFontSize] 排，照常在词之间换行，字号不变。只有最长的一段不可断文字（「(dBFS)」「UTC+08:00」「22.0 kHz」）
 * 比可用宽度还宽、Android 只能在字母之间硬断时，才按 [stepSize] 一档一档缩小，直到这一段放得下；
 * 缩到 [minFontSize] 还放不下就照旧硬断，不裁字。
 *
 * 「放不放得下」看排版结果的 minIntrinsicWidth，也就是最长不可断段的宽度；不能像 [NumericText] 的自动缩小那样看
 * didOverflowWidth：开着换行时，硬断也能放进宽度里，不算溢出。按断行规则切出来的段包括段尾的空格，
 * 所以这个宽度只会偏宽一个空格，边界上可能提早缩一档，不会该缩不缩。
 *
 * 固有尺寸：带 autoSize 的文字第一次被问固有高度时按 [maxFontSize] 算，缩小以后实际只会比它矮，
 * 父布局按固有高度留的位置只会偏多，不会裁字。
 *
 * 两个字号都要用 sp；不是 sp 时不缩小。
 */
internal class WordFit(
    private val minFontSize: TextUnit,
    private val maxFontSize: TextUnit,
    private val stepSize: TextUnit = 1.sp,
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        if (!constraints.hasBoundedWidth || !minFontSize.isSp || !maxFontSize.isSp || !stepSize.isSp) return maxFontSize
        val maxPx = maxFontSize.toPx()
        val px = wordFitFontSizePx(
            minPx = min(minFontSize.toPx(), maxPx),
            maxPx = maxPx,
            stepPx = stepSize.toPx(),
            longestRunPx = { size -> performLayout(constraints, text, size.toSp()).multiParagraph.intrinsics.minIntrinsicWidth },
            maxWidthPx = constraints.maxWidth.toFloat(),
        )
        // 放得下时原样交回最大字号，不经过像素和 sp 的来回换算，排出来和不加自动缩小时一模一样
        return if (px >= maxPx) maxFontSize else px.toSp()
    }

    override fun equals(other: Any?): Boolean =
        other is WordFit && other.minFontSize == minFontSize && other.maxFontSize == maxFontSize && other.stepSize == stepSize

    override fun hashCode(): Int = (minFontSize.hashCode() * 31 + maxFontSize.hashCode()) * 31 + stepSize.hashCode()
}

/**
 * [WordFit] 选字号：按 [maxPx] 最长段放得下就是 [maxPx]（绝大多数时候，只量一次）；
 * 放不下时和 [stepBasedFontSizePx] 一样在 [minPx]..[maxPx] 之间二分，取放得下的最大一档，一档也放不下时是 [minPx]。
 * 单位是像素。纯函数，单元测试覆盖。
 *
 * 放得下时直接给 [maxPx]，不像 [shrinkToFitFontSizePx] 那样再落到整档上：最大字号不一定正好在
 * 「最小字号 + 整数个步长」上，落到整档会把平时就放得下的文字也缩小一点。
 *
 * @param longestRunPx 按这个字号排，最长的不可断段有多宽。
 */
internal inline fun wordFitFontSizePx(
    minPx: Float,
    maxPx: Float,
    stepPx: Float,
    longestRunPx: (Float) -> Float,
    maxWidthPx: Float,
): Float =
    if (longestRunPx(maxPx) <= maxWidthPx) maxPx else stepBasedFontSizePx(minPx, maxPx, stepPx) { longestRunPx(it) <= maxWidthPx }
