package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.abs
import kotlin.math.sin

/**
 * 手指按在图表上时停在哪一刻。按住期间页面不要再往缓冲里写，
 * 图表就停在那一屏，页面上的数字换成 [index] 那个采样的值；松手后接着走。
 */
@Stable
class ChartHold {
    /** 停在缓冲里的第几个采样；没按着时是 −1。 */
    var index: Int by mutableIntStateOf(NONE)
        internal set

    val active: Boolean get() = index != NONE

    internal companion object {
        const val NONE = -1
    }
}

/**
 * 横轴的写法。[labels] 从左到右等距排开，最左一个是窗口的开头，最右一个是现在；[ago] 把「多少毫秒前」写成一句话。
 */
@Immutable
class ChartTime(val windowMillis: Long, val labels: List<String>, val ago: (Long) -> String)

/** 线的末端写的名字和当前值（横屏大图用）。[value] 在绘制阶段读。 */
@Immutable
class ChartEnds(val names: List<String>, val value: (line: Int) -> String)

/**
 * 通用的读数图表：左边是数值刻度，左上角是单位，底下是时间，几条线画在同一个坐标里。大小由外面定，竖着的卡片、横屏全屏都用它。
 *
 * - 刻度取好读的整数（[AxisTicks]），0 那一根深一点；纵轴范围按 [range]，数据超出立即放开，变小了慢慢收回，刻度跟着走。
 * - **按住**（或者横着划）停在那一刻：画一条竖线、每条线上一个点，上面写「3.8 秒前」，见 [ChartHold]。竖着划照常滚动页面。
 * - **点一下**调 [onClick]（打开横屏大图）；为 null 时手指一放上去就停住，不等。
 * - [ends] 不为 null 时在右边留一栏，写每条线的名字和当前值，靠得太近时上下错开。
 * - 数据在绘制阶段读，来一条只重画这一块；刻度的字量过的留着用。
 *
 * 读屏把整张图当一个元素，念 [contentDescription]。
 */
@Composable
fun ReadingChart(
    data: TimeSeriesBuffer,
    lines: List<ChartLine>,
    time: ChartTime,
    range: ChartRange,
    contentDescription: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    hold: ChartHold? = null,
    ends: ChartEnds? = null,
    emptyText: String? = stringResource(R.string.ui_chart_no_data),
    onClick: (() -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val axisStyle = typography.numericAxis.copy(color = colors.inkSecondary)
    val textStyle = typography.labelSmall.copy(color = colors.inkSecondary)
    val valueStyle = typography.readingInline.copy(color = colors.ink)
    val nameStyle = typography.segment
    val axis = remember(data, range, time.windowMillis) { AxisState() }
    val series = remember { SeriesPainter() }
    val still = remember { StillPicture() }
    val texts = remember(measurer, axisStyle, textStyle, valueStyle, nameStyle) { MeasuredTexts(measurer) }
    val endCache = remember(measurer, valueStyle) { EndValueCache(measurer, valueStyle) }
    val smooth = !ToolboxTheme.motion.reduced
    val plot = remember { PlotBounds() }
    val click by rememberUpdatedState(onClick)
    val tappable = onClick != null
    Box(
        modifier = modifier
            .clearAndSetSemantics {
                this.contentDescription = contentDescription
                if (tappable) onClick { click?.invoke(); true }
            }
            .pointerInput(data, hold, tappable) {
                val target = hold ?: ChartHold()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun moveTo(x: Float) {
                        if (hold != null) target.index = plot.nearest(data, x)
                    }
                    if (tappable) {
                        when (awaitPressKind(down.id, down.position)) {
                            PressKind.TAP -> { click?.invoke(); return@awaitEachGesture }
                            PressKind.LEFT -> return@awaitEachGesture
                            PressKind.HOLD -> Unit
                        }
                    }
                    try {
                        moveTo(currentEvent.changes.firstOrNull { it.id == down.id }?.position?.x ?: down.position.x)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.changedToUp()) break
                            if (change.positionChanged()) moveTo(change.position.x)
                            change.consume()
                        }
                    } finally {
                        target.index = ChartHold.NONE
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier
                .matchParentSize()
                .liveDrawWithCache {
                    val hair = 1.dp.toPx()
                    val gap = 8.dp.toPx()
                    val endsWidth = if (ends != null) 104.dp.toPx() else 0f
                    val endInset = if (ends != null) 6.dp.toPx() else hair
                    val label = texts.get("0", textStyle)
                    val top = label.size.height + gap
                    val bottom = size.height - label.size.height - gap
                    val scale = AxisLabels { v, step -> texts.get(tickText(v, step), axisStyle) }
                    val grid = colors.ink.copy(alpha = GRID_ALPHA)
                    val zeroLine = colors.ink.copy(alpha = ZERO_ALPHA)
                    val unitText = unit?.let { texts.get(it, textStyle) }
                    onDrawBehind {
                        data.version
                        val latest = data.latestTime
                        val first = if (latest == null) 0 else firstVisibleIndex(data, latest - time.windowMillis)
                        val ready = axis.update(data, first, lines.size, range, emptyList(), latest ?: 0L, smooth)
                        // 刻度的字最宽多少，左边就留多少；只增不减，数字变短时图不往左跳
                        if (ready) {
                            scale.update(axis.lo, axis.hi)
                            plot.gutter = maxOf(plot.gutter, scale.width)
                        }
                        val left = maxOf(plot.gutter, 20.dp.toPx()) + gap
                        val right = size.width - endsWidth - endInset
                        plot.left = left
                        plot.right = right
                        plot.windowMillis = time.windowMillis
                        fun x(t: Long) = right - ((latest ?: 0L) - t).toFloat() / time.windowMillis * (right - left)
                        fun y(v: Float) = bottom - (v.coerceIn(axis.lo, axis.hi) - axis.lo) / (axis.hi - axis.lo) * (bottom - top)

                        val held = hold?.index?.takeIf { it in 0 until data.size && latest != null }
                        // 坐标：没有数据时也画，数据来了图不跳
                        still.draw(this, GridKey(ready, axis.lo, axis.hi, left, if (held == null) unit else null, time.labels, colors.ink.value)) {
                            if (ready) {
                                scale.forEach { v, zero, t ->
                                    drawLine(if (zero) zeroLine else grid, Offset(left, y(v)), Offset(right, y(v)), hair)
                                    drawText(t, topLeft = Offset(left - gap - t.size.width, y(v) - t.size.height / 2f))
                                }
                            }
                            val n = time.labels.lastIndex.coerceAtLeast(1)
                            time.labels.forEachIndexed { i, s ->
                                val gx = left + (right - left) * i / n
                                if (i in 1 until n) drawLine(grid, Offset(gx, top), Offset(gx, bottom), hair)
                                val t = texts.get(s, textStyle)
                                val tx = when (i) {
                                    0 -> gx
                                    n -> gx - t.size.width
                                    else -> gx - t.size.width / 2f
                                }
                                drawText(t, topLeft = Offset(tx, size.height - t.size.height))
                            }
                            // 按住时上面要写「几秒前」，单位在下面另外写
                            if (unitText != null && held == null) drawText(unitText, topLeft = Offset(left, 0f))
                        }
                        if (!ready || latest == null) return@onDrawBehind

                        val mapping = PlotMapping(latest - time.windowMillis, time.windowMillis, left, right - left, axis.lo, axis.hi, top, bottom)
                        for (line in lines.indices) {
                            if (line >= data.lineCount) continue
                            series.draw(this, data, line, first, mapping, lines[line], left, right + 1f)
                        }

                        val at = held ?: (data.size - 1)
                        val atX = x(data.timeAt(at)).coerceIn(left, right)
                        if (held != null) {
                            drawLine(colors.ink, Offset(atX, top), Offset(atX, bottom), 1.5.dp.toPx())
                            val t = texts.get(time.ago(latest - data.timeAt(at)), textStyle.copy(color = colors.ink))
                            val textX = (atX - t.size.width / 2f).coerceIn(left, (right - t.size.width).coerceAtLeast(left))
                            drawText(t, topLeft = Offset(textX, 0f))
                            // 左上角的单位和它挤在一起时让开
                            if (unitText != null && textX > left + unitText.size.width + gap) drawText(unitText, topLeft = Offset(left, 0f))
                        }
                        if (held != null || ends != null) {
                            for (line in lines.indices) {
                                val v = if (line < data.lineCount) data.valueAt(line, at) else Float.NaN
                                if (!v.isFinite()) continue
                                drawCircle(colors.card, 6.dp.toPx(), Offset(atX, y(v)))
                                drawCircle(lines[line].color, 4.dp.toPx(), Offset(atX, y(v)))
                            }
                        }
                        if (ends != null) {
                            val wanted = FloatArray(lines.size) { line ->
                                val v = if (line < data.lineCount) data.valueAt(line, data.size - 1) else Float.NaN
                                if (v.isFinite()) y(v) else bottom
                            }
                            val placed = spreadLabels(wanted, 24.dp.toPx(), top, bottom)
                            for (line in lines.indices) {
                                val name = texts.get(ends.names.getOrElse(line) { "" }, nameStyle.copy(color = lines[line].color))
                                drawText(name, topLeft = Offset(right + 14.dp.toPx(), placed[line] - name.size.height / 2f))
                                val value = endCache.get(line, ends.value(line))
                                drawText(value, topLeft = Offset(size.width - value.size.width, placed[line] - value.size.height / 2f))
                            }
                        }
                    }
                },
        )
        if (data.isEmpty && emptyText != null) {
            // 垫一块底色，网格线不从字中间穿过去
            Text(
                emptyText,
                Modifier
                    .background(colors.card)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                style = typography.label.headingLineBreak(),
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 坐标网格画成什么样由这几样决定（画布大小、字体变了会整个重新备料）。 */
private data class GridKey(
    val ready: Boolean,
    val lo: Float,
    val hi: Float,
    val left: Float,
    val unit: String?,
    val labels: List<String>,
    val ink: ULong,
)

private const val GRID_ALPHA = 0.1f
private const val ZERO_ALPHA = 0.32f

/** 按多久算「按住」。比系统的长按短：看某一刻是常用的动作，不该等。 */
private const val HOLD_MILLIS = 160L

private enum class PressKind { TAP, HOLD, LEFT }

/** 手指放上来以后是点一下、按住（或横着划），还是要滚动页面。 */
private suspend fun AwaitPointerEventScope.awaitPressKind(id: PointerId, start: Offset): PressKind =
    withTimeoutOrNull(HOLD_MILLIS) {
        var kind: PressKind? = null
        while (kind == null) {
            val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == id }
            val moved = change?.let { it.position - start } ?: Offset.Zero
            kind = when {
                change == null || change.isConsumed -> PressKind.LEFT
                change.changedToUp() -> PressKind.TAP.also { change.consume() }
                abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y) -> PressKind.HOLD.also { change.consume() }
                abs(moved.y) > viewConfiguration.touchSlop -> PressKind.LEFT
                else -> null
            }
        }
        kind
    } ?: PressKind.HOLD

/** 上一次画出来的图在哪里，按住时用它把手指的位置换成时间。只在绘制时写、手势里读，不是状态。 */
private class PlotBounds {
    var left = 0f
    var right = 1f
    var windowMillis = 1L
    var gutter = 0f

    /** 离 [x] 最近的采样；断开处（全是 NaN）跳到旁边有数的那个。 */
    fun nearest(data: TimeSeriesBuffer, x: Float): Int {
        val latest = data.latestTime ?: return ChartHold.NONE
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val t = latest - ((1f - fraction) * windowMillis).toLong()
        return nearestIndex(data, t)
    }
}

/** 时间上离 [t] 最近、至少有一条线有数的采样；一个都没有时是 −1。 */
internal fun nearestIndex(data: TimeSeriesBuffer, t: Long): Int {
    if (data.size == 0) return ChartHold.NONE
    var lo = 0
    var hi = data.size - 1
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (data.timeAt(mid) < t) lo = mid + 1 else hi = mid
    }
    if (lo > 0 && t - data.timeAt(lo - 1) <= data.timeAt(lo) - t) lo--
    fun ok(i: Int) = (0 until data.lineCount).any { data.valueAt(it, i).isFinite() }
    for (d in 0 until data.size) {
        if (lo - d >= 0 && ok(lo - d)) return lo - d
        if (lo + d < data.size && ok(lo + d)) return lo + d
    }
    return ChartHold.NONE
}

/**
 * 只有走势、没有坐标的一条小曲线：画 [data] 第 [line] 条线最近 [windowMillis]，纵向按自己的最小、最大值铺满，
 * 至少 [minSpan] 宽（不把噪声放大成满屏锯齿），全相等时是正中一条横线。在绘制阶段调。
 *
 * @return 末端的纵坐标；没有数据时为 null。
 */
internal fun DrawScope.drawLane(
    series: SeriesPainter,
    data: TimeSeriesBuffer,
    line: Int,
    style: ChartLine,
    windowMillis: Long,
    right: Float,
    top: Float,
    bottom: Float,
    minSpan: Float = 0f,
): Float? {
    data.version
    val latest = data.latestTime ?: return null
    if (line >= data.lineCount) return null
    val first = firstVisibleIndex(data, latest - windowMillis)
    var lo = Float.POSITIVE_INFINITY
    var hi = Float.NEGATIVE_INFINITY
    for (i in first until data.size) {
        val v = data.valueAt(line, i)
        if (!v.isFinite()) continue
        if (v < lo) lo = v
        if (v > hi) hi = v
    }
    val (from, to) = resolveRange(ChartRange.Auto(minSpan, padding = 0f), lo, hi) ?: return null
    val plot = PlotMapping(latest - windowMillis, windowMillis, 0f, right, from, to, top, bottom)
    val radius = style.width.toPx() / 2f
    series.draw(this, data, line, first, plot, style, -radius, right + radius)
    return data.valueAt(line, data.size - 1).takeIf { it.isFinite() }?.let(plot::y)
}

/** 纵轴的几个刻度和它们的字。范围没变时沿用上次算好、量好的，不在每一帧都拼字符串、查缓存。 */
private class AxisLabels(private val text: (value: Float, step: Float) -> TextLayoutResult) {
    private var lo = Float.NaN
    private var hi = Float.NaN
    private var ticks: AxisTicks? = null
    private var layouts: List<TextLayoutResult> = emptyList()

    /** 最宽的那个字（像素）。 */
    var width = 0f
        private set

    fun update(lo: Float, hi: Float) {
        if (lo == this.lo && hi == this.hi) return
        this.lo = lo
        this.hi = hi
        val now = AxisTicks.of(lo, hi)
        ticks = now
        layouts = now.values.map { text(it, now.step) }
        width = layouts.maxOfOrNull { it.size.width }?.toFloat() ?: 0f
    }

    inline fun forEach(block: (value: Float, isZero: Boolean, text: TextLayoutResult) -> Unit) {
        val now = ticks ?: return
        for (i in now.values.indices) block(now.values[i], abs(now.values[i]) < now.step * 1e-3f, layouts[i])
    }
}

/** 量过的字留着用。读数一直在变，攒多了就整个清掉重来。 */
private class MeasuredTexts(private val measurer: TextMeasurer) {
    private val cache = HashMap<Pair<String, TextStyle>, TextLayoutResult>()

    fun get(text: String, style: TextStyle): TextLayoutResult {
        if (cache.size > 160) cache.clear()
        return cache.getOrPut(text to style) { measurer.measure(text, style, maxLines = 1, softWrap = false) }
    }
}

/** 末端实时读数按线单独缓存最近一次：避免高频变化的读数挤爆静态刻度缓存。 */
private class EndValueCache(private val measurer: TextMeasurer, private val style: TextStyle) {
    private var texts = arrayOfNulls<String>(4)
    private var layouts = arrayOfNulls<TextLayoutResult>(4)

    fun get(line: Int, text: String): TextLayoutResult {
        if (line >= texts.size) {
            val next = maxOf(texts.size * 2, line + 1)
            texts = texts.copyOf(next)
            layouts = layouts.copyOf(next)
        }
        val cached = layouts[line]
        if (cached != null && texts[line] == text) return cached
        return measurer.measure(text, style, maxLines = 1, softWrap = false).also {
            texts[line] = text
            layouts[line] = it
        }
    }
}

@Preview(name = "读数图表", widthDp = 390, heightDp = 560)
@Composable
private fun ReadingChartPreview() {
    ToolboxTheme(reducedMotion = true) {
        val wave = { a: Float, b: Float -> List(200) { b + a * sin(it * 0.06f) } }
        val buffer = remember { TimeSeriesBuffer.of(10_000, wave(2f, 1f), wave(1f, 9.6f), wave(1.5f, -1f)) }
        val hold = remember { ChartHold().apply { index = 120 } }
        val lines = listOf(ChartLines.x, ChartLines.y, ChartLines.z)
        val time = ChartTime(10_000, listOf("10 秒前", "5", "现在")) { "3.8 秒前" }
        Column {
            ReadingChart(buffer, lines, time, ChartRange.AtLeast(-5f, 15f), "", Modifier.weight(1f), unit = "m/s²", hold = hold)
            ReadingChart(
                buffer, lines, time, ChartRange.AtLeast(-5f, 15f), "", Modifier.weight(1f), unit = "m/s²",
                ends = ChartEnds(listOf("X", "Y", "Z")) { "+9.72" },
            )
        }
    }
}
