package dev.toolbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.floor
import kotlin.math.sin

/**
 * 曲线上一条线的样子。[dotted] 是点线（原型的 `stroke-dasharray: 1 5`，圆头），
 * 给和主线对照着看的那条线用（[ChartLines.comparison]），用线型而不只用颜色区分，色弱的人也分得清。
 */
@Immutable
data class ChartLine(
    val color: Color,
    val width: Dp = 2.dp,
    val dotted: Boolean = false,
)

/** 原型里用到的几种线。 */
object ChartLines {
    /** 主线 / 合成值：ink，线宽 3.5。 */
    val primary: ChartLine
        @Composable @ReadOnlyComposable get() = ChartLine(ToolboxTheme.colors.ink, 3.5.dp)

    /** X 分量：橙红实线，线宽 2。 */
    val x: ChartLine
        @Composable @ReadOnlyComposable get() = ChartLine(ToolboxTheme.colors.seriesX)

    /** Y 分量：蓝色实线，线宽 2。 */
    val y: ChartLine
        @Composable @ReadOnlyComposable get() = ChartLine(ToolboxTheme.colors.seriesY)

    /** Z 分量：绿色实线，线宽 2。 */
    val z: ChartLine
        @Composable @ReadOnlyComposable get() = ChartLine(ToolboxTheme.colors.seriesZ)

    /** 对照线：次要文字灰的点线，线宽 2。和主线比着看的另一种算法（例如双频的伪距），不靠颜色也分得开。 */
    val comparison: ChartLine
        @Composable @ReadOnlyComposable get() = ChartLine(ToolboxTheme.colors.inkSecondary, dotted = true)

    /** 三轴加合成值，对应缓冲里的四条线 X、Y、Z、合成值。 */
    val threeAxisWithMagnitude: List<ChartLine>
        @Composable @ReadOnlyComposable get() = listOf(x, y, z, primary)
}

/**
 * 「最近 10 秒」曲线（v2 数据源详情页）：一到四条线画在同一个纵轴上，横轴是最近 [windowMillis] 毫秒，最新的在最右边。
 *
 * - 线的样子按 [lines] 的顺序对应缓冲里的线；粗线最后画，压在细线上面（合成值在最上层）。
 * - 纵轴 [range]：固定（[ChartRange.Fixed]）或按窗口里的数据自适应（[ChartRange.Auto]）。自适应时数据超出就立即放大；
 *   需要的范围明显变小（空出四分之一以上）时在一两秒里慢慢收回，不跟着窗口里的最大最小值每帧抖（[settleAutoRange]）。
 *   刻度数字和曲线按同一个范围画，任何时候都对得上；「减少动态效果」时直接收到位。
 * - [referenceLines]：浅灰的水平参考线（原型在 0 处画了一条；也可以画 9.81）。
 * - [yLabels] 不为 null 时在左边画上、中、下三个刻度数字（原型没有，用文字「纵轴 −4 到 12」代替；页面自己选）。
 * - [fill] 不为 null 时把第一条线下面填到底边，断开的地方不填；用在铺满整宽、贴着面板底边的曲线上。
 * - 缓冲为空时空着，不写提示。
 * - 数据在 **绘制阶段** 读，每来一条数据只重绘这一块（[liveDrawWithCache]），线用 [LineMesh] 画。
 *   刻度数字只在纵轴范围变了时重新格式化、重新量。
 *
 * 读屏把整张图当一个元素，念 [contentDescription]（例如「加速度计最近十秒的曲线」）；具体数值由旁边的读数提供。
 */
@Composable
fun TimeSeriesChart(
    data: TimeSeriesBuffer,
    lines: List<ChartLine>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    windowMillis: Long = 10_000L,
    range: ChartRange = ChartRange.Auto(),
    referenceLines: List<Float> = emptyList(),
    yLabels: ((Float) -> String)? = null,
    height: Dp = 110.dp,
    fill: Color? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val measurer = rememberTextMeasurer()
    val series = remember { SeriesPainter() }
    val order = remember(lines) { lines.indices.sortedBy { lines[it].width.value } }
    val labelStyle = typography.numericAxis.copy(color = colors.inkSecondary)
    // 自适应纵轴上一帧画到哪（见 settleAutoRange）。换了缓冲、范围规则或参考线就从头来
    val axis = remember(data, range, referenceLines) { AxisState() }
    val smoothAxis = !ToolboxTheme.motion.reduced
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clearAndSetSemantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier
                .matchParentSize()
                .liveDrawWithCache {
                    // 只在尺寸、线样、标签样式变了时重建；每来一条数据只走下面的 onDrawBehind
                    // 上下留出半个最粗线宽，线不会被裁掉
                    val inset = (lines.maxOfOrNull { it.width } ?: 2.dp).toPx() / 2f
                    val labelGap = 6.dp.toPx()
                    val referenceWidth = 2.dp.toPx()
                    val bleed = LiveBleed.toPx()
                    val labels = yLabels?.let { YAxisLabels(measurer, labelStyle, it) }
                    // 刻度和参考线只在纵轴范围变了时重画
                    val still = StillPicture()
                    onDrawBehind {
                        data.version // 订阅：数据变化时只重绘
                        val latest = data.latestTime ?: return@onDrawBehind
                        val from = latest - windowMillis
                        val first = firstVisibleIndex(data, from)
                        if (!axis.update(data, first, lines.size, range, referenceLines, latest, smoothAxis)) return@onDrawBehind
                        val lo = axis.lo
                        val hi = axis.hi

                        var left = 0f
                        if (labels != null) {
                            // 三个刻度数字只在纵轴范围变了时重新格式化、重新量
                            labels.update(lo, hi)
                            left = labels.width + labelGap
                        }
                        val plot = PlotMapping(
                            from = from,
                            windowMillis = windowMillis,
                            left = left,
                            width = size.width - left,
                            lo = lo,
                            hi = hi,
                            top = inset,
                            bottom = size.height - inset,
                        )

                        if (labels != null || referenceLines.isNotEmpty()) {
                            still.draw(this, lo to hi) {
                                labels?.draw(this, left - labelGap)
                                referenceLines.forEach { r ->
                                    if (r.isFinite() && r in lo..hi) {
                                        drawLine(colors.track, Offset(left, plot.y(r)), Offset(size.width, plot.y(r)), strokeWidth = referenceWidth)
                                    }
                                }
                            }
                        }
                        for (line in order) {
                            if (line >= data.lineCount) continue
                            if (fill != null && line == 0) series.fill(this, data, line, first, plot, fill, size.height)
                            series.draw(this, data, line, first, plot, lines[line], -bleed, size.width + bleed)
                        }
                    }
                },
        )
    }
}

/** 原型的点线：1 px 长的点、间隔 5，圆头，所以看起来是一串圆点。 */
internal fun Density.lineStroke(line: ChartLine): Stroke {
    val w = line.width.toPx()
    return Stroke(
        width = w,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
        // 原型线宽 2 时是「1 实 5 空」，圆点中心距 = 3 倍线宽；实段取极短，圆头把它画成圆点
        pathEffect = if (line.dotted) PathEffect.dashPathEffect(floatArrayOf(0.01f, w * 3f)) else null,
    )
}

/**
 * 曲线这一帧的纵轴范围。固定范围照用；自适应范围交给 [settleAutoRange]：放大立即、缩小慢慢收，
 * 曲线不再随窗口里的最大最小值每帧整体上下抖。只在绘制阶段读写，不是状态。
 */
internal class AxisState {
    private var window: AxisWindow? = null
    private val visible = VisibleRange()
    var lo = 0f
        private set
    var hi = 0f
        private set

    /** 算出这一帧的 [lo]、[hi]；没有可画的数据时返回 false。 */
    fun update(
        data: TimeSeriesBuffer,
        first: Int,
        lineCount: Int,
        range: ChartRange,
        references: List<Float>,
        latest: Long,
        smooth: Boolean,
    ): Boolean {
        if (range !is ChartRange.Fixed) visible.update(data, first, lineCount)
        val (needLo, needHi) = resolveRange(range, visible.lo, visible.hi, references) ?: return false
        if (range !is ChartRange.Fixed) {
            val next = settleAutoRange(window, needLo, needHi, latest, smooth)
            window = next
            lo = next.lo
            hi = next.hi
        } else {
            lo = needLo
            hi = needHi
        }
        return true
    }
}

/**
 * 纵轴左边上、中、下三个刻度数字。范围（[lo]、[hi]）没变时沿用上次格式化、量好的结果，
 * 不在每一帧都拼字符串、量文字。画出来的位置和以前逐帧量的完全一样。
 */
private class YAxisLabels(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
    private val format: (Float) -> String,
) {
    private var lo = Float.NaN
    private var hi = Float.NaN
    private var layouts: List<TextLayoutResult> = emptyList()

    /** 三个数字里最宽的那个（像素）。 */
    var width = 0
        private set

    fun update(lo: Float, hi: Float) {
        if (lo == this.lo && hi == this.hi) return
        this.lo = lo
        this.hi = hi
        layouts = listOf(hi, (hi + lo) / 2f, lo).map { measurer.measure(format(it), style) }
        width = layouts.maxOfOrNull { it.size.width } ?: 0
    }

    /** 右对齐到 [right]，上、中、下三个分别贴顶、居中、贴底。 */
    fun draw(scope: DrawScope, right: Float) = with(scope) {
        layouts.forEachIndexed { i, layout ->
            val yCenter = when (i) {
                0 -> layout.size.height / 2f
                1 -> size.height / 2f
                else -> size.height - layout.size.height / 2f
            }
            drawText(layout, topLeft = Offset(right - layout.size.width, yCenter - layout.size.height / 2f))
        }
    }
}

/** 窗口里第一个要画的点：窗口开始前的最后一个点也画上，曲线从左边缘接进来。 */
internal fun firstVisibleIndex(data: TimeSeriesBuffer, from: Long): Int {
    var lo = 0
    var hi = data.size - 1
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (data.timeAt(mid) < from) lo = mid + 1 else hi = mid
    }
    return (lo - 1).coerceAtLeast(0)
}

/**
 * 只复用原始极值，不缓存纵轴的收缩动画。手指按住时数据没有变，不用每次移动都查完整的窗。
 * 窗口往前走，两个极值所在的点还在已知未改动的交集里，就只需要看新尾巴。掉帧、改线、极值
 * 被移出或者包络回写到了极值时全扫一次，不按时间或少数探针猜测内容相同。
 */
private class VisibleRange {
    private var source: TimeSeriesBuffer? = null
    private var version = 0
    private var begin = 0
    private var lines = 0
    private var lowAt = -1
    private var highAt = -1
    private var lowLine = -1
    private var highLine = -1
    var lo = Float.POSITIVE_INFINITY
        private set
    var hi = Float.NEGATIVE_INFINITY
        private set

    fun update(data: TimeSeriesBuffer, first: Int, lineCount: Int) {
        val revision = data.version
        val count = minOf(lineCount, data.lineCount)
        val same = source === data && lines == count
        if (same && version == revision && first == begin) return
        val drop = data.discarded
        val end = data.retained
        val keep = same && revision == version + 1 && first + drop >= begin &&
            lowAt - drop in first until end && highAt - drop in first until end
        val scan = if (keep) {
            lowAt -= drop
            highAt -= drop
            end
        } else {
            lo = Float.POSITIVE_INFINITY
            hi = Float.NEGATIVE_INFINITY
            lowAt = -1
            highAt = -1
            first
        }
        for (l in 0 until count) {
            for (i in scan until data.size) {
                val v = data.valueAt(l, i)
                if (!v.isFinite()) continue
                // 相同的值按原来「先线后时间」的次序取，连正负零也不改变。
                if (v < lo || (v == lo && l < lowLine)) {
                    lo = v
                    lowAt = i
                    lowLine = l
                }
                if (v > hi || (v == hi && l < highLine)) {
                    hi = v
                    highAt = i
                    highLine = l
                }
            }
        }
        source = data
        version = revision
        begin = first
        lines = count
    }
}

/**
 * 时间、数值到像素的换算。用一个类而不是两个 lambda：曲线每帧重画，每条线上千个点，
 * 函数类型的参数和返回值会逐个装箱。
 */
internal class PlotMapping(
    val from: Long,
    private val windowMillis: Long,
    private val left: Float,
    val width: Float,
    private val lo: Float,
    private val hi: Float,
    private val top: Float,
    private val bottom: Float,
) {
    fun x(t: Long): Float = left + (t - from).toFloat() / windowMillis * width

    /** 一段时间有多少像素宽。 */
    fun pixels(millis: Long): Float = millis.toFloat() / windowMillis * width

    fun y(v: Float): Float = bottom - (v.coerceIn(lo, hi) - lo) / (hi - lo) * (bottom - top)

    /** 只是窗口往后走了：同样的时间长短、同样的数值，画出来的样子也一样。 */
    fun hasSameScale(other: PlotMapping): Boolean =
        windowMillis == other.windowMillis && width == other.width && lo == other.lo && hi == other.hi && top == other.top && bottom == other.bottom
}

/** 把缓冲里的线画出来：实线铺成三角形、每帧只算新来的几个点（[TapeLine]），点线照旧描路径。遇到非有限值断开。一张图一份，重复用。 */
internal class SeriesPainter {
    private val tapes = arrayOfNulls<TapeLine>(TimeSeriesBuffer.MAX_LINES)
    private val area = AreaMesh()
    private val path = Path()

    /** 从第 [first] 个采样画到最后一个；只画横坐标 [left]..[right] 之间的。 */
    fun draw(scope: DrawScope, data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, style: ChartLine, left: Float, right: Float) {
        if (style.dotted) {
            thinned(data, line, first, plot)
            scope.clipRect(left, Float.NEGATIVE_INFINITY, right, Float.POSITIVE_INFINITY) { drawPath(path, style.color, style = lineStroke(style)) }
        } else {
            val tape = tapes[line] ?: TapeLine().also { tapes[line] = it }
            tape.draw(scope, data, line, first, plot, style.color, with(scope) { style.width.toPx() }, left, right)
        }
    }

    /** 把线下面到 [bottom] 的一块填上，断开的地方不填。 */
    fun fill(scope: DrawScope, data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, color: Color, bottom: Float) {
        area.draw(scope, color, bottom) {
            walk(data, line, first, plot, { x, y -> moveTo(x, y) }, { x, y -> lineTo(x, y) })
        }
    }

    /**
     * 点线的路径，按像素列抽稀：同一列里的点只连最低、最高和离开值，点数和宽度同级。
     * 圆点是沿着路径一个个排的，路径上挤着很多点时会糊成一片，所以要先抽稀。
     */
    private fun thinned(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping) {
        path.rewind()
        var column = Int.MIN_VALUE
        var low = 0f
        var high = 0f
        var x = 0f
        var last = 0f
        fun flush() {
            if (column == Int.MIN_VALUE) return
            if (low != high) {
                path.lineTo(x, plot.y(low))
                path.lineTo(x, plot.y(high))
            }
            path.lineTo(x, plot.y(last))
        }
        for (i in first until data.size) {
            val v = data.valueAt(line, i)
            if (!v.isFinite()) {
                flush()
                column = Int.MIN_VALUE
                continue
            }
            val px = plot.x(data.timeAt(i))
            val c = floor(px).toInt()
            if (column == Int.MIN_VALUE) {
                path.moveTo(px, plot.y(v))
            }
            if (c != column) {
                flush()
                column = c
                low = v
                high = v
            } else {
                if (v < low) low = v
                if (v > high) high = v
            }
            x = px
            last = v
        }
        flush()
    }

    private inline fun walk(
        data: TimeSeriesBuffer,
        line: Int,
        first: Int,
        plot: PlotMapping,
        moveTo: (Float, Float) -> Unit,
        lineTo: (Float, Float) -> Unit,
    ) {
        var penDown = false
        for (i in first until data.size) {
            val v = data.valueAt(line, i)
            if (!v.isFinite()) {
                penDown = false
                continue
            }
            val x = plot.x(data.timeAt(i))
            val y = plot.y(v)
            if (penDown) lineTo(x, y) else moveTo(x, y)
            penDown = true
        }
    }
}

/**
 * 迷你曲线（v2 数据源列表行右侧）：64 × 24，ink 线宽 2，按自己的最小 / 最大值铺满（上下各留 3），
 * 数据全相等时是正中一条横线。不画坐标、不画参考线，只看趋势。装饰图形，读屏跳过（数值在旁边）。
 *
 * 数据在绘制阶段读，[data] 写入时只重绘这一小块。横轴按采样的顺序均匀铺开，不看时间戳。
 *
 * @param line 画缓冲里的第几条线（多轴数据源画合成值那条）。
 * @param maxPoints 只画最近这么多个点（原型是 16 个）。
 */
@Composable
fun Sparkline(
    data: TimeSeriesBuffer,
    modifier: Modifier = Modifier,
    line: Int = 0,
    maxPoints: Int = 16,
    color: Color = ToolboxTheme.colors.ink,
) {
    val mesh = remember { LineMesh() }
    LiveCanvas(modifier.size(64.dp, 24.dp), bleed = 2.dp) {
        data.version
        val n = minOf(maxPoints, data.size)
        if (n == 0 || line >= data.lineCount) return@LiveCanvas
        val start = data.size - n
        drawSpark(mesh, n, color) { data.valueAt(line, start + it) }
    }
}

/** 静态数据的迷你曲线，预览或一次性的数据用。 */
@Composable
fun Sparkline(
    values: List<Float>,
    modifier: Modifier = Modifier,
    color: Color = ToolboxTheme.colors.ink,
) {
    val mesh = remember { LineMesh() }
    Canvas(modifier.size(64.dp, 24.dp)) {
        if (values.isEmpty()) return@Canvas
        drawSpark(mesh, values.size, color) { values[it] }
    }
}

private inline fun DrawScope.drawSpark(mesh: LineMesh, n: Int, color: Color, value: (Int) -> Float) {
    var lo = Float.POSITIVE_INFINITY
    var hi = Float.NEGATIVE_INFINITY
    for (i in 0 until n) {
        val v = value(i)
        if (v.isFinite()) {
            if (v < lo) lo = v
            if (v > hi) hi = v
        }
    }
    if (!lo.isFinite()) return
    val u = size.height / 24f
    val top = 3f * u
    val bottom = 21f * u
    // 线宽 2，圆头比画布左右各宽出半个线宽
    val width = 2.dp.toPx()
    mesh.draw(this, color, width, -width, size.width + width) {
        var penDown = false
        for (i in 0 until n) {
            val yv = sparkY(value(i), lo, hi, top, bottom)
            if (yv.isNaN()) {
                penDown = false
                continue
            }
            val xv = if (n == 1) size.width else i * size.width / (n - 1)
            if (penDown) lineTo(xv, yv) else moveTo(xv, yv)
            penDown = true
        }
    }
}

/** 图例上的线样：14 × 4 的短条（点线是三个圆点），和曲线里的线一个样子。装饰，读屏跳过。 */
@Composable
fun ChartLineSwatch(line: ChartLine, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 14.dp, height = maxOf(line.width, 4.dp))) {
        val w = minOf(line.width.toPx(), size.height)
        val cy = size.height / 2f
        if (line.dotted) {
            val r = w / 2f
            for (k in 0 until 3) drawCircle(line.color, r, Offset(r + k * (size.width - 2 * r) / 2f, cy))
        } else {
            drawLine(line.color, Offset(w / 2f, cy), Offset(size.width - w / 2f, cy), strokeWidth = w, cap = StrokeCap.Round)
        }
    }
}

/** 一条图例：线样 + 11 sp 粗体次要文字，例如「粗线是合成值 · 纵轴 −4 到 12 m/s²」。 */
@Composable
fun ChartLegend(text: String, modifier: Modifier = Modifier, line: ChartLine? = null) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (line != null) ChartLineSwatch(line)
        Text(text, style = ToolboxTheme.typography.tag, color = ToolboxTheme.colors.inkSecondary)
    }
}

private fun demoSeries(n: Int, f: (Int) -> Float): List<Float> = List(n) { f(it) }

@Preview(name = "曲线", widthDp = 360, backgroundColor = 0xFFFFFFFF, showBackground = true)
@Composable
private fun ChartsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val n = 81
        val x = demoSeries(n) { 0.21f + 0.3f * sin(it * 0.3f) }
        val yv = demoSeries(n) { 0.08f + 0.2f * sin(it * 0.17f + 1f) }
        val z = demoSeries(n) { 9.8f + 0.2f * sin(it * 0.5f) }
        val m = demoSeries(n) { kotlin.math.sqrt(x[it] * x[it] + yv[it] * yv[it] + z[it] * z[it]) }
        val buffer = remember { TimeSeriesBuffer.of(10_000, x, yv, z, m) }
        val single = remember { TimeSeriesBuffer.of(10_000, demoSeries(n) { 318f + 9f * sin(it * 0.2f) - if (it > 60) 180f else 0f }) }
        val empty = remember { TimeSeriesBuffer(10) }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChartLegend("粗线是合成值 · 纵轴 −4 到 12 m/s²", line = ChartLines.primary)
            TimeSeriesChart(buffer, ChartLines.threeAxisWithMagnitude, "加速度计最近十秒的曲线", range = ChartRange.Fixed(-4f, 12f), referenceLines = listOf(0f))
            TimeSeriesChart(single, listOf(ChartLines.primary), "光线最近十秒的曲线", yLabels = { "%.0f".format(it) })
            TimeSeriesChart(empty, listOf(ChartLines.primary), "空", height = 60.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Sparkline(x)
                Sparkline(List(16) { 3f })
                ChartLineSwatch(ChartLines.x)
                ChartLineSwatch(ChartLines.z)
                ChartLineSwatch(ChartLines.comparison)
            }
        }
    }
}
