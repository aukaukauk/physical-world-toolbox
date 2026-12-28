package dev.toolbox.ui.components

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.text.MeasuredText
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutDirection
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * [NumericText] 的排版和绘制。排法、画法和 `BasicText`（单行、不折行、自动缩小）一样，差别在读数变了以后：
 *
 * - 文字由节点自己读（[source]），读到的状态变了只更新这个节点，不用重组；
 * - 数字等宽，位数不变时排出来的大小也不变：连排版都不用重做，换上新的数字照原来的位置画（[TextRun]），
 *   只重画自己这一块（[LivePicture]），上级不用重新布局，页面上别的东西不用跟着重画；
 * - 大小变了（多一位、缩了字号）才请上级重新布局。
 *
 * 从没变过的读数直接画在页面上，不占单独的一块；第一次变的时候才分出来。
 *
 * @property minFontSize 自动缩小的下限；[TextUnit.Unspecified] 表示字号固定。
 * @property keepLineHeight 见 [NumericText] 的同名参数。
 */
internal class NumericTextElement(
    private val source: () -> String,
    private val style: TextStyle,
    private val minFontSize: TextUnit,
    private val keepLineHeight: Boolean,
    private val onFontSizeResolved: ((TextUnit) -> Unit)?,
) : ModifierNodeElement<NumericTextNode>() {
    override fun create() = NumericTextNode(source, style, minFontSize, keepLineHeight, onFontSizeResolved)

    override fun update(node: NumericTextNode) = node.update(source, style, minFontSize, keepLineHeight, onFontSizeResolved)

    override fun InspectorInfo.inspectableProperties() {
        name = "numericText"
        properties["style"] = style
    }

    override fun equals(other: Any?) = other is NumericTextElement && other.source === source && other.style == style &&
        other.minFontSize == minFontSize && other.keepLineHeight == keepLineHeight && other.onFontSizeResolved === onFontSizeResolved

    override fun hashCode() = source.hashCode() * 31 + style.hashCode()
}

internal class NumericTextNode(
    private var source: () -> String,
    private var style: TextStyle,
    private var minFontSize: TextUnit,
    private var keepLineHeight: Boolean,
    private var onFontSizeResolved: ((TextUnit) -> Unit)?,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode, SemanticsModifierNode, CompositionLocalConsumerModifierNode, ObserverModifierNode {

    /** 现在写的字，从 [source] 读来。 */
    private var text = ""
    private val readBlock: () -> Unit = { text = source() }

    /** 当前的排版结果；null 表示要重排。只换过数字的话，它还是换之前那几个数字的，位置、大小照用。 */
    private var result: TextLayoutResult? = null

    /** [result] 里那一行字怎么画，换数字时用；还没取过时为 null，取不出来时是 [TextRun.None]。 */
    private var run: TextRun? = null

    /** [result] 是按什么条件排的。 */
    private var laidConstraints = Constraints()
    private var laidDensity = 0f
    private var laidFontScale = 0f

    /** 上次实际用的字号；还没排过时是样式字号。固有尺寸按它算，和 `BasicText` 一样。 */
    private var resolvedSize: TextUnit = style.fontSize

    private var measurer: TextMeasurer? = null

    /** 文字往下放多少像素（负数是往上），见 [tightLineBox]。 */
    private var top = 0

    private val picture = LivePicture(::paint)
    private val drawScope = CanvasDrawScope()

    /** 读数变过，已经分成单独的一块画。 */
    private var separate = false

    // 每种变化各自安排重排、重画，见 update
    override val shouldAutoInvalidate: Boolean get() = false

    override fun onAttach() {
        picture.attach(requireView(), this)
        observeReads(readBlock)
        // 重新挂上来的：离开的这段时间读数可能变了，上次排的不能用
        if (result != null && result?.layoutInput?.text?.text != text) {
            result = null
            run = null
            invalidateMeasurement()
        }
    }

    override fun onDetach() {
        picture.detach()
        separate = false
    }

    override fun onObservedReadsChanged() {
        val before = text
        observeReads(readBlock)
        if (text != before) onTextChanged()
    }

    fun update(
        source: () -> String,
        style: TextStyle,
        minFontSize: TextUnit,
        keepLineHeight: Boolean,
        onFontSizeResolved: ((TextUnit) -> Unit)?,
    ) {
        val rebuild = minFontSize != this.minFontSize || keepLineHeight != this.keepLineHeight ||
            (style !== this.style && !style.hasSameLayoutAffectingAttributes(this.style))
        val repaint = style !== this.style && !style.hasSameDrawAffectingAttributes(this.style)
        val before = text
        this.style = style
        this.minFontSize = minFontSize
        this.keepLineHeight = keepLineHeight
        this.onFontSizeResolved = onFontSizeResolved
        if (source !== this.source) {
            this.source = source
            observeReads(readBlock)
        }
        if (rebuild || repaint) run = null
        when {
            rebuild -> {
                result = null
                resolvedSize = style.fontSize
                if (text != before) invalidateSemantics()
                invalidateMeasurement()
            }
            text != before -> onTextChanged()
            repaint -> result?.let(::recolor)
        }
    }

    /** 只换了颜色。[laid] 里可能还是换过之前的数字，要按新颜色重新取一次笔才写得出现在的；取不出来就重新排。 */
    private fun recolor(laid: TextLayoutResult) {
        if (laid.layoutInput.text.text != text && !swapsInto(laid)) layOut(requireDensity(), requireLayoutDirection(), laidConstraints)
        redraw()
    }

    /** [text] 换过了：能照原来的位置直接写上新数字的，只重画；不能的重新排。 */
    private fun onTextChanged() {
        invalidateSemantics()
        val old = result
        when {
            old == null -> invalidateMeasurement()
            swapsInto(old) -> redraw()
            layOut(requireDensity(), requireLayoutDirection(), laidConstraints).takesSameSpaceAs(old) -> redraw()
            else -> {
                if (separate) picture.invalidate()
                invalidateDraw()
                invalidateMeasurement()
            }
        }
    }

    /**
     * 新的字和 [laid] 只差几个数字，而且排出来一样宽：不用重排，换上去就行。
     * 没放下的（裁掉了一截）照常重排。
     */
    private fun swapsInto(laid: TextLayoutResult): Boolean {
        if (laid.hasVisualOverflow || !sameButDigits(laid.layoutInput.text.text, text)) return false
        val run = run ?: TextRun.of(laid, requireDensity(), requireLayoutDirection(), style.color).also { run = it }
        return run.fits(text)
    }

    private fun TextLayoutResult.takesSameSpaceAs(other: TextLayoutResult): Boolean =
        size == other.size && layoutInput.style.fontSize == other.layoutInput.style.fontSize &&
            firstBaseline.roundToInt() == other.firstBaseline.roundToInt() && lastBaseline.roundToInt() == other.lastBaseline.roundToInt()

    /** 只重画自己。第一次变的时候让页面重画一次，把这一块分出来。 */
    private fun redraw() {
        if (separate) {
            picture.invalidate()
        } else {
            separate = true
            invalidateDraw()
        }
    }

    /** 按 [constraints] 排一次，记下结果和实际用的字号。 */
    private fun layOut(density: Density, direction: LayoutDirection, constraints: Constraints): TextLayoutResult {
        val measurer = measurer(density, direction)
        val string = AnnotatedString(text)
        var tried: TextLayoutResult? = null
        fun at(size: TextUnit): TextLayoutResult = measurer.measure(
            text = string,
            style = if (size == style.fontSize) style else style.copy(fontSize = size),
            overflow = TextOverflow.Clip,
            softWrap = false,
            maxLines = 1,
            constraints = constraints,
            layoutDirection = direction,
            density = density,
            skipCache = true,
        ).also { tried = it }

        val laid = if (minFontSize.isSp) {
            val px = with(density) {
                shrinkToFitFontSizePx(minFontSize.toPx(), style.fontSize.toPx(), NumericShrinkStep.toPx()) { size ->
                    val layout = at(size.toSp())
                    !layout.didOverflowWidth && !layout.didOverflowHeight
                }
            }
            val size = with(density) { px.toSp() }
            // 放得下时试排的那一次就是最后的字号，不用再排
            tried?.takeIf { it.layoutInput.style.fontSize == size } ?: at(size)
        } else {
            at(style.fontSize)
        }
        result = laid
        run = null
        laidConstraints = constraints
        laidDensity = density.density
        laidFontScale = density.fontScale
        resolvedSize = laid.layoutInput.style.fontSize
        onFontSizeResolved?.invoke(resolvedSize)
        return laid
    }

    private fun measurer(density: Density, direction: LayoutDirection): TextMeasurer =
        measurer ?: TextMeasurer(
            defaultFontFamilyResolver = currentValueOf(LocalFontFamilyResolver),
            defaultLocaleList = currentValueOf(LocalLocaleList),
            defaultDensity = density,
            defaultLayoutDirection = direction,
            cacheSize = 0,
        ).also { measurer = it }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val tight = style.lineHeight.isEm
        // 量文字时高度不设上限：自动缩小只该看宽度，见 tightLineBox
        val open = if (tight) constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity) else constraints
        val old = result
        val laid = old?.takeIf {
            it.layoutInput.text.text == text && laidConstraints == open && laidDensity == density && laidFontScale == fontScale &&
                it.layoutInput.layoutDirection == layoutDirection
        } ?: layOut(this, layoutDirection, open)
        val width = laid.size.width
        val height: Int
        val y: Int
        if (tight) {
            val box = tightBox(this, laid.size.height, constraints.minHeight, constraints.maxHeight)
            height = box.height
            y = box.y
        } else {
            height = laid.size.height
            y = 0
        }
        if (laid !== old || y != top) {
            top = y
            // 排版变了，画面也要重画；大小变了上级本来就会重画
            if (separate) picture.invalidate()
            invalidateDraw()
        }
        val placeable = measurable.measure(Constraints.fixed(width, height))
        return layout(width, height, baselines(laid, y)) { placeable.place(0, 0) }
    }

    private fun baselines(laid: TextLayoutResult, y: Int): Map<AlignmentLine, Int> =
        mapOf<AlignmentLine, Int>(FirstBaseline to laid.firstBaseline.roundToInt() + y, LastBaseline to laid.lastBaseline.roundToInt() + y)

    /**
     * 这一行多高、文字放在哪：高度等于「字号 × 行高倍数」，见 [tightLineBox]。
     * 当前的 Compose / Android 组合下，比字体自带行距更小的 lineHeight 不生效（Space Grotesk 自带约 1.27 em），所以自己收紧。
     */
    private fun tightBox(density: Density, natural: Int, minHeight: Int, maxHeight: Int): TightBox = with(density) {
        val factor = style.lineHeight.value
        val size = resolvedSize
        val keep = keepLineHeight && minFontSize.isSp
        val target = if (size.isSp) (size.toPx() * factor).roundToInt() else natural
        val fullTarget = if (keep && size.isSp) {
            // 放得下时交回的就是这一档（换成 sp），这里按同样的换算算出它的行高
            val fitPx = shrinkToFitFontSizePx(minFontSize.toPx(), style.fontSize.toPx(), NumericShrinkStep.toPx()) { true }
            (fitPx.toSp().toPx() * factor).roundToInt()
        } else {
            target
        }
        tightLineBox(natural, target, fullTarget, keep, minHeight, maxHeight)
    }

    // 固有尺寸：按上次实际用的字号算，和 BasicText 一样
    private fun natural(scope: IntrinsicMeasureScope): TextLayoutResult = measurer(scope, scope.layoutDirection).measure(
        text = AnnotatedString(text),
        style = if (resolvedSize == style.fontSize) style else style.copy(fontSize = resolvedSize),
        overflow = TextOverflow.Clip,
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(),
        layoutDirection = scope.layoutDirection,
        density = scope,
        skipCache = true,
    )

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        ceil(natural(this).multiParagraph.intrinsics.minIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        ceil(natural(this).multiParagraph.intrinsics.maxIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = naturalHeight(this)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = naturalHeight(this)

    private fun naturalHeight(scope: IntrinsicMeasureScope): Int {
        val height = ceil(natural(scope).multiParagraph.height).toInt()
        return if (style.lineHeight.isEm) tightBox(scope, height, 0, Constraints.Infinity).height else height
    }

    override fun ContentDrawScope.draw() {
        val laid = result
        if (laid != null) {
            val canvas = drawContext.canvas.nativeCanvas
            if (separate && canvas.isHardwareAccelerated) {
                val out = ceil(LiveBleed.toPx()).toInt()
                picture.setBounds(-out, top - out, laid.size.width + out, top + laid.size.height + out)
                picture.drawTo(canvas)
            } else {
                drawText(laid)
            }
        }
        drawContent()
    }

    private fun DrawScope.drawText(laid: TextLayoutResult) = translate(top = top.toFloat()) {
        val run = run
        if (run == null || laid.layoutInput.text.text == text) drawText(laid, color = style.color) else run.draw(drawContext.canvas.nativeCanvas, text)
    }

    private fun paint(canvas: Canvas) {
        val laid = result ?: return
        drawScope.draw(requireDensity(), requireLayoutDirection(), canvas, Size(laid.size.width.toFloat(), laid.size.height.toFloat())) {
            drawText(laid)
        }
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        text = AnnotatedString(this@NumericTextNode.text)
        getTextLayoutResult { list ->
            // 只换过数字的，这时才按现在的字排一次
            val laid = result?.let { if (it.layoutInput.text.text == this@NumericTextNode.text) it else layOut(requireDensity(), requireLayoutDirection(), laidConstraints) }
            laid?.let { list += it; true } ?: false
        }
    }
}

/** [b] 和 [a] 一样长，不同的地方都是数字换数字（「9.81」和「9.79」）。纯函数，单元测试覆盖。 */
internal fun sameButDigits(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    for (i in a.indices) {
        if (a[i] != b[i] && !(a[i] in '0'..'9' && b[i] in '0'..'9')) return false
    }
    return true
}

/**
 * 排好的一行字怎么画：用什么笔、起点在哪。数字换了、宽度没变时照着写新的，和重新排一遍画出来的一样，省掉整套排版。
 *
 * 排版系统不直接给出这些，所以让它往 [Catcher] 上画一次，记下它写字时用的参数。
 */
private class TextRun(private val paint: Paint?, private val x: Float, private val y: Float, private val advance: Float) {

    /** [text] 写出来和原来的一样宽。等宽数字总是一样；换成别的字体（系统字体的数字不等宽）时不一定。 */
    fun fits(text: String): Boolean = paint != null && abs(advanceOf(paint, text) - advance) < 1e-3f

    fun draw(canvas: android.graphics.Canvas, text: String) {
        canvas.drawText(text, x, y, paint ?: return)
    }

    /** 只记下写了什么字，什么都不画。 */
    private class Catcher : android.graphics.Canvas() {
        var paint: Paint? = null
        var x = 0f
        var y = 0f
        private var dx = 0f
        private var dy = 0f

        /** 写了几次字。不是正好一次、不是整行的，不能照着换。 */
        var calls = 0

        /** 写了几个字符。 */
        var length = 0

        private fun caught(paint: Paint, x: Float, y: Float, length: Int) {
            calls++
            this.length = length
            this.paint = Paint(paint)
            this.x = x + dx
            this.y = y + dy
        }

        // 排版前先问画布露出多少，全在外面就不画了
        override fun getClipBounds(bounds: Rect): Boolean {
            bounds.set(-FAR, -FAR, FAR, FAR)
            return true
        }

        override fun translate(dx: Float, dy: Float) {
            this.dx += dx
            this.dy += dy
        }

        // 除了平移，别的变换一律当作画不了
        override fun concat(matrix: Matrix?) {
            calls += 2
        }

        override fun scale(sx: Float, sy: Float) {
            calls += 2
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) = caught(paint, x, y, text.length)

        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) = caught(paint, x, y, end - start)

        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) = caught(paint, x, y, end - start)

        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) = caught(paint, x, y, count)

        override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
            caught(paint, x, y, if (isRtl) 0 else count)

        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
            caught(paint, x, y, if (isRtl) 0 else end - start)

        override fun drawTextRun(text: MeasuredText, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
            caught(paint, x, y, if (isRtl) 0 else end - start)
    }

    companion object {
        /** 取不出来，每次都重新排。 */
        val None = TextRun(null, 0f, 0f, 0f)

        private const val FAR = 1 shl 20

        fun of(laid: TextLayoutResult, density: Density, direction: LayoutDirection, color: Color): TextRun {
            val catcher = Catcher()
            CanvasDrawScope().draw(density, direction, Canvas(catcher), Size(laid.size.width.toFloat(), laid.size.height.toFloat())) {
                drawText(laid, color = color)
            }
            val paint = catcher.paint
            val text = laid.layoutInput.text.text
            if (paint == null || catcher.calls != 1 || catcher.length != text.length) return None
            return TextRun(paint, catcher.x, catcher.y, advanceOf(paint, text))
        }

        private fun advanceOf(paint: Paint, text: String): Float = paint.getRunAdvance(text, 0, text.length, 0, text.length, false, text.length)
    }
}
