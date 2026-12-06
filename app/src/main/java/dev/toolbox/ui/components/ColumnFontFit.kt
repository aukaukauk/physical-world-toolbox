package dev.toolbox.ui.components

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

/**
 * 表格里同一列数字的统一字号。每个数字格放不下时照旧自己缩小，排完把缩到多小报上来（[report]），
 * 这一列取报上来的最小比例，下一帧整列按这个比例排：同一列不会一半原字号、一半缩小。
 *
 * 整列字号只缩不放，直到表格宽度或字体设置变化（[onWidth] 清空；字体设置变了由调用方换一个新的实例）：
 * 读数每秒都在变，缩了再放回去整列会来回跳。比例只降不升、每次至少降一档，新来一个更长的值时
 * 它先自己缩，最多多一帧整列跟上，不会来回跳。
 *
 * 比例是相对这一列的基准字号说的，不低于 [floor]（默认 10 / 14：numericLabel 14 sp，[NumericText] 最小缩到 10 sp）。
 * 只在主线程用。
 */
internal class ColumnFontFit(private val floor: Float = DefaultFloor) {
    private val scales = mutableStateMapOf<Int, Float>()
    private var width = -1

    /** 第 [column] 列现在的比例，没缩过是 1。在组合里读时，比例变了会重组。 */
    fun scale(column: Int): Float = scales[column] ?: 1f

    /** 第 [column] 列按现在的比例排时用的样式：没缩过就是 [base] 本身。在组合里读时，比例变了会重组。 */
    fun style(base: TextStyle, column: Int): TextStyle {
        val scale = scale(column)
        return if (scale < 1f && base.fontSize.isSp) base.scaledBy(scale) else base
    }

    /**
     * 第 [column] 列的一格按 [applied]（[style] 给的样式）排完，实际用的字号是 [resolved]。
     * 在这一格排版时调用，按 [density] 换算像素。
     *
     * 实际字号就是 [applied] 放得下时那一档的（差不到半档），不拉低这一列：样式可能已经是整列缩过的，
     * 放得下说明不了它本来要缩多小（宽度变了、刚清空时，按旧比例排的格子会这样报一次）。
     * 否则按实际字号 ÷ [base] 的字号（sp）拉低这一列。
     */
    fun report(column: Int, base: TextStyle, applied: TextStyle, resolved: TextUnit, density: Density) {
        if (!base.fontSize.isSp || !applied.fontSize.isSp || !resolved.isSp) return
        val spToPx = { sp: Float -> with(density) { sp.sp.toPx() } }
        val ratio = reportedRatio(
            resolvedPx = spToPx(resolved.value),
            topStepPx = numericFitFontPx(applied.fontSize.value, spToPx),
            halfStepPx = spToPx(NumericShrinkStep.value) / 2,
            resolvedSp = resolved.value,
            baseSp = base.fontSize.value,
        )
        report(column, ratio)
    }

    /** 第 [column] 列的一格要缩到基准字号的 [ratio]：比现在的比例小才拉低（[next]）。 */
    fun report(column: Int, ratio: Float) {
        // 在排版时调用：读的时候不登记，免得比例一变，报数的那一格和表格又被要求重新排一遍
        Snapshot.withoutReadObservation {
            val current = scales[column] ?: 1f
            val next = next(current, ratio, floor)
            if (next < current) scales[column] = next
        }
    }

    /** 表格宽度是 [width] 像素：和上次不一样时清空，各列从原字号重新来。 */
    fun onWidth(width: Int) {
        if (width == this.width) return
        this.width = width
        reset()
    }

    /** 清空，各列回到原字号。 */
    fun reset() {
        Snapshot.withoutReadObservation {
            if (scales.isNotEmpty()) scales.clear()
        }
    }

    companion object {
        /** numericLabel 14 sp 最小缩到 10 sp。 */
        const val DefaultFloor = 10f / 14f

        /** 报上来 [reported] 以后这一列的比例：只降不升，不低于 [floor]。报的不是正数（NaN、0）时不变。纯函数，单元测试覆盖。 */
        fun next(current: Float, reported: Float, floor: Float): Float =
            if (!(reported > 0f)) current else max(floor, min(current, reported))

        /**
         * 一格报给这一列的比例：实际字号 [resolvedPx] 和放得下时那一档 [topStepPx] 差不到半档（[halfStepPx]）时是 1，
         * 否则是 [resolvedSp] ÷ [baseSp]。纯函数，单元测试覆盖。
         */
        fun reportedRatio(resolvedPx: Float, topStepPx: Float, halfStepPx: Float, resolvedSp: Float, baseSp: Float): Float =
            if (resolvedPx > topStepPx - halfStepPx) 1f else resolvedSp / baseSp
    }
}

/**
 * 表格测量时把自己的宽度交给 [fit]：宽度变了先清空，再量各格，各格这一次报的比例都算在新宽度上。
 * 放在表格最外层、定宽之后。
 */
internal fun Modifier.columnFontFitWidth(fit: ColumnFontFit): Modifier = layout { measurable, constraints ->
    // 只问宽度不定的固有尺寸时不算
    if (constraints.hasBoundedWidth) fit.onWidth(constraints.maxWidth)
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** 所在表格的 [ColumnFontFit]；不在表格里时为 null，数字格各缩各的。 */
internal val LocalColumnFontFit = staticCompositionLocalOf<ColumnFontFit?> { null }

/** 单元格在第几列（从 0 起）；不在表格里时为 −1。 */
internal val LocalTableColumn = staticCompositionLocalOf { -1 }
