package dev.toolbox.ui.components

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.withClip
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * 时间曲线、频谱、波形这类「从左往右走」的粗线，铺成三角形来画。
 *
 * 用 drawPath 描一条几百上千个点的圆头粗线，渲染线程每一帧都要先把它展开成轮廓、再切成三角形、再开多重采样画出来，
 * 一条线就要好几毫秒。曲线只往右走，每一列像素里线占的都是连着的一段，从哪到哪可以直接算：离折线不到半个线宽的点就是线的范围，
 * 圆头、圆角自然在里面。边上一个像素宽的地方从不透明过渡到透明，就是抗锯齿。画出来和描路径一样，画的时候只是一次 drawVertices。
 */

/**
 * 一支圆头粗笔走过的地方，在每一列像素里占多高。纯几何，不碰 Android，单元测试里直接跑。
 *
 * 每一列要四个纵坐标：离折线正好「半个线宽 ± 0.5 px」的上下两对边界。外面那对是全透明，里面那对是不透明，中间按距离过渡。
 * 折线上能碰到这些边界的点只有两类：线段中间和边界相切的那一点，以及拐点（两侧方向之间的那一小段圆弧）。
 * 只算这些点，每个采样只碰三五列，和线多粗关系不大。
 *
 * 列号从 0 开始，第 c 列的中心在 `origin + c + 0.5`。没碰到的列里是无穷大（上边界）、负无穷大（下边界）。
 */
internal abstract class PenTrace {
    protected var origin = 0
    protected var columns = 0
    protected var outer = 0f
        private set
    protected var inner = 0f
        private set

    protected var outerTop = FloatArray(0)
        private set
    protected var innerTop = FloatArray(0)
        private set
    protected var innerBottom = FloatArray(0)
        private set
    protected var outerBottom = FloatArray(0)
        private set

    protected var startX = 0f
    protected var startY = 0f
    protected var x = 0f
    protected var y = 0f

    /** 上一段线的方向（往下为正的正弦）；刚起笔时分别是「朝左」的那半个圆头的起点。 */
    protected var sinTop = -1f
    protected var sinBottom = 1f

    /** 这一笔碰到的列，左右都含。 */
    protected var from = Int.MAX_VALUE
    protected var to = -1

    /** 线宽，至少 1 px。 */
    protected fun setPen(width: Float) {
        val radius = maxOf(width, 1f) / 2f
        outer = radius + 0.5f
        inner = radius - 0.5f
    }

    /** 至少能放 [count] 列。不够大时换新的，原来的内容不留。 */
    protected fun reserve(count: Int) {
        if (outerTop.size >= count) return
        outerTop = FloatArray(count)
        innerTop = FloatArray(count)
        innerBottom = FloatArray(count)
        outerBottom = FloatArray(count)
        clear(0, count - 1)
    }

    protected fun penDown(x: Float, y: Float) {
        startX = x
        startY = y
        this.x = x
        this.y = y
        sinTop = -1f
        sinBottom = 1f
        from = Int.MAX_VALUE
        to = -1
    }

    /** 画到下一点。[x] 比上一点小时（时间戳偶尔乱序）当作和上一点在同一列。 */
    protected fun penTo(x: Float, y: Float) {
        val dx = (x - this.x).coerceAtLeast(0f)
        val dy = y - this.y
        if (dx == 0f && dy == 0f) return
        val length = sqrt(dx * dx + dy * dy)
        val sin = dy / length
        turn(sin, sin)
        if (dx > 0f) {
            val cos = dx / length
            tangents(outerTop, outerBottom, outer, dx, dy, sin, cos)
            if (inner > 0f) tangents(innerTop, innerBottom, inner, dx, dy, sin, cos)
        }
        this.x += dx
        this.y = y
        sinTop = sin
        sinBottom = sin
    }

    /** 补上末端的圆头。 */
    protected fun cap() = turn(1f, -1f)

    /** 拐点：上边界只露出两侧方向之间的那段圆弧，下边界反过来。方向没变时这段圆弧没有宽度。 */
    private fun turn(nextTop: Float, nextBottom: Float) {
        if (nextTop > sinTop) {
            arcTop(outerTop, outer, sinTop, nextTop)
            if (inner > 0f) arcTop(innerTop, inner, sinTop, nextTop)
        }
        if (nextBottom < sinBottom) {
            arcBottom(outerBottom, outer, sinBottom, nextBottom)
            if (inner > 0f) arcBottom(innerBottom, inner, sinBottom, nextBottom)
        }
    }

    private fun arcTop(edge: FloatArray, radius: Float, sinFrom: Float, sinTo: Float) {
        val a = firstColumn(x + radius * sinFrom)
        val b = lastColumn(x + radius * sinTo)
        for (c in a..b) {
            val u = origin + c + 0.5f - x
            val top = y - sqrt((radius * radius - u * u).coerceAtLeast(0f))
            if (top < edge[c]) edge[c] = top
        }
        if (edge === outerTop) touch(a, b)
    }

    private fun arcBottom(edge: FloatArray, radius: Float, sinFrom: Float, sinTo: Float) {
        val a = firstColumn(x - radius * sinFrom)
        val b = lastColumn(x - radius * sinTo)
        for (c in a..b) {
            val u = origin + c + 0.5f - x
            val bottom = y + sqrt((radius * radius - u * u).coerceAtLeast(0f))
            if (bottom > edge[c]) edge[c] = bottom
        }
        if (edge === outerBottom) touch(a, b)
    }

    /** 线段中间：离线段正好 [radius] 的两条平行线，各自只在切点落在线段上的那几列有效。 */
    private fun tangents(top: FloatArray, bottom: FloatArray, radius: Float, dx: Float, dy: Float, sin: Float, cos: Float) {
        val shift = radius * sin
        val lift = radius * cos
        val perPixel = 1f / dx
        var a = firstColumn(x + shift)
        var b = lastColumn(x + dx + shift)
        for (c in a..b) {
            val t = ((origin + c + 0.5f - x - shift) * perPixel).coerceIn(0f, 1f)
            val v = y + t * dy - lift
            if (v < top[c]) top[c] = v
        }
        if (top === outerTop) touch(a, b)
        a = firstColumn(x - shift)
        b = lastColumn(x + dx - shift)
        for (c in a..b) {
            val t = ((origin + c + 0.5f - x + shift) * perPixel).coerceIn(0f, 1f)
            val v = y + t * dy + lift
            if (v > bottom[c]) bottom[c] = v
        }
        if (bottom === outerBottom) touch(a, b)
    }

    /** 像素中心不小于 [x] 的第一列、不大于 [x] 的最后一列，都夹在要画的范围里。 */
    protected fun firstColumn(x: Float): Int = (ceil(x - 0.5f).toInt() - origin).coerceAtLeast(0)

    protected fun lastColumn(x: Float): Int = (floor(x - 0.5f).toInt() - origin).coerceAtMost(columns - 1)

    private fun touch(a: Int, b: Int) {
        if (b < a) return
        if (a < from) from = a
        if (b > to) to = b
    }

    protected fun clear(a: Int, b: Int) {
        if (b < a) return
        outerTop.fill(Float.POSITIVE_INFINITY, a, b + 1)
        innerTop.fill(Float.POSITIVE_INFINITY, a, b + 1)
        innerBottom.fill(Float.NEGATIVE_INFINITY, a, b + 1)
        outerBottom.fill(Float.NEGATIVE_INFINITY, a, b + 1)
    }

    /**
     * 第 [c] 列的四个顶点写进 [positions] 的第 [n] 组，横坐标是 [atX]，返回中间两个点的不透明度。
     * 圆头最外面不到一个像素：没有完全不透明的地方，最深的一点在端点的高度上。
     */
    protected fun column(positions: FloatArray, n: Int, c: Int, atX: Float): Float {
        var t = innerTop[c]
        var b = innerBottom[c]
        var alpha = 1f
        if (t > b) {
            val center = origin + c + 0.5f
            val atStart = abs(center - startX) <= abs(center - x)
            t = if (atStart) startY else y
            b = t
            alpha = (outer - abs(center - if (atStart) startX else x)).coerceIn(0f, 1f)
        }
        val i = n * 8
        positions[i] = atX
        positions[i + 1] = minOf(outerTop[c], t)
        positions[i + 2] = atX
        positions[i + 3] = t
        positions[i + 4] = atX
        positions[i + 5] = b
        positions[i + 6] = atX
        positions[i + 7] = maxOf(outerBottom[c], b)
        return alpha
    }
}

/**
 * 每次从头算一条粗折线，给整条都在变的线用（频谱、波形）；只是往左滚的时间曲线用 [LineTape]。
 *
 * 用法：[begin] → [moveTo]、[lineTo]（x 只增不减；断开的地方再 [moveTo]）→ [end]。每一笔（到断开为止）算好以后交给 [onRun]。
 * 数组留着下次用，每帧不分配。
 */
internal abstract class LineEnvelope : PenTrace() {
    /** 交给 [onRun] 的顶点：每列四个，从上到下。 */
    private var positions = FloatArray(0)
    private var alphas = FloatArray(0)
    private var drawing = false

    /** 开始一条线：只算 [left]..[right] 之间的像素列，[width] 是线宽（至少 1 px）。 */
    fun begin(left: Float, right: Float, width: Float) {
        origin = ceil(left - 0.5f).toInt()
        columns = (floor(right - 0.5f).toInt() - origin + 1).coerceAtLeast(0)
        setPen(width)
        reserve(columns)
        drawing = false
    }

    /** 起笔。前一笔没收的先收掉。 */
    fun moveTo(x: Float, y: Float) {
        end()
        drawing = true
        penDown(x, y)
    }

    fun lineTo(x: Float, y: Float) = penTo(x, y)

    /** 收笔：补上末端的圆头，把这一笔交出去，再把用过的列清空。 */
    fun end() {
        if (!drawing) return
        drawing = false
        cap()
        if (to < from) return
        val need = to - from + 3
        if (alphas.size < need) {
            positions = FloatArray(need * 8)
            alphas = FloatArray(need)
        }
        var n = 0
        // 头尾各多放一列在像素边上，像素中心不会正好落在三角形的边缘
        alphas[n] = column(positions, n++, from, (origin + from).toFloat())
        for (c in from..to) alphas[n] = column(positions, n++, c, origin + c + 0.5f)
        alphas[n] = column(positions, n++, to, (origin + to + 1).toFloat())
        onRun(positions, alphas, n)
        clear(from, to)
    }

    /**
     * 一笔算好了：[count] 列，每列在 [positions] 里有从上到下四个点（x、y 相间）。
     * 第一、第四个点全透明，中间两个点的不透明度是 [alphas]，之间按直线过渡。
     */
    protected abstract fun onRun(positions: FloatArray, alphas: FloatArray, count: Int)
}

/**
 * 往左滚的时间曲线，攒着算。
 *
 * 曲线每一帧的变化只有两样：整条往左挪一点，右边多出几个点。所以列按 **时间** 摆（第 0 列对着 [baseTime]），算过的一直留着，
 * 每帧只算新来的几个点碰到的十几列；往左挪由画的一方平移。纵轴范围、大小、线宽变了，或者数据换了一份，才从头算一遍。
 *
 * 一列对着一个像素的中心，平移的距离是整数像素时画出来才和逐帧算的一样清楚；差半个像素的话相邻两列会糊在一起，
 * 滚动时细密的地方一闪一闪。所以备两份、错开半个像素（[phase]），哪份对得上就画哪份，见 [TapePair]。
 *
 * 最后 [TAIL] 个采样每帧都当临时的：历史缓冲按格抽稀时还会改它们（见 `RollingHistory`），末端的圆头也只在最后一点上。
 * 下一帧先把临时画的擦掉，再往下接。
 *
 * 断开的几笔依次排在同一串列里，两笔之间各放一列全透明的，连着画也看不出来。
 */
internal abstract class LineTape(val phase: Float) : PenTrace() {
    /** 横坐标 [phase] 对着的时间（毫秒）。 */
    var baseTime = 0L
        private set

    /** 用了多少列（0 到 [size] − 1），每列在 [positions] 里有从上到下四个点；横坐标是离 [baseTime] 多少像素，再加 [phase]。 */
    var size = 0
        private set
    var positions = FloatArray(0)
        private set

    private var plot: PlotMapping? = null
    private var width = 0f
    private var drawing = false

    /** 这一笔从第几列开始；[dirty] 往后的列要重写顶点。 */
    private var runStart = 0
    private var dirty = 0

    /** 第一个和最后一个定下来的采样，以及中间每隔几十个记一个：下一份数据里对得上，才接着往下画。 */
    private var firstTime = 0L
    private var firstValue = 0f
    private var lastTime = 0L
    private var lastValue = 0f
    private var committed = 0
    private val probeTimes = LongArray(PROBES)
    private val probeValues = FloatArray(PROBES)

    /** 临时的那几笔开始之前的样子。 */
    private var saved = FloatArray(0)
    private var savedFrom = 0
    private var savedTo = -1
    private var savedSize = 0
    private var savedOrigin = 0
    private var savedRunStart = 0
    private var savedDrawing = false
    private val savedPen = FloatArray(6)
    private var savedRunFrom = 0

    /** 能不能接着上次的往下画；从没画过、数据换了一份、纵轴变了、放不下了，都不能。 */
    fun canFollow(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, width: Float): Boolean =
        this.plot?.hasSameScale(plot) == true && this.width == width && resume(data, line, first, plot) >= 0

    val isEmpty: Boolean get() = plot == null

    /**
     * 跟上 [data] 第 [line] 条线现在的样子：从第 [first] 个采样画到最后一个，不能是空的。
     * 接不上（[canFollow]）时从头来，横坐标从 [base] 算起。
     */
    fun sync(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, width: Float, base: Long) {
        val count = data.size
        var next = if (this.plot?.hasSameScale(plot) == true && this.width == width) resume(data, line, first, plot) else -1
        if (next < 0) {
            restart(data, line, first, plot, width, base)
            next = first
        } else {
            rewind()
        }
        this.plot = plot
        val stable = maxOf(count - TAIL, next)
        for (i in next until stable) {
            commit(i, data.timeAt(i), data.valueAt(line, i))
            add(plot, data.timeAt(i), data.valueAt(line, i))
        }
        mark()
        for (i in stable until count) add(plot, data.timeAt(i), data.valueAt(line, i))
        closeRun()
    }

    /** 什么都不留，下次从头来。 */
    fun forget() {
        plot = null
        size = 0
        committed = 0
    }

    /** 从哪个采样接着画；接不上（数据换了、清空过、放不下了）时为 −1。 */
    private fun resume(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping): Int {
        if (committed == 0) return -1
        val firstNow = data.timeAt(first)
        // 数据从窗口中间才开始：开头必须就是当初开头的那一个；否则只要开头还在窗口左边就行
        if (firstNow > plot.from) {
            if (firstNow != firstTime || !same(data.valueAt(line, first), firstValue)) return -1
        } else if (firstTime > firstNow) {
            return -1
        }
        val at = find(data, line, lastTime, lastValue)
        if (at < 0) return -1
        for (k in 0 until minOf(PROBES, committed / PROBE_EVERY)) {
            // 早就滚出窗口的不用对
            if (probeTimes[k] > firstNow && find(data, line, probeTimes[k], probeValues[k]) < 0) return -1
        }
        val end = plot.pixels(data.timeAt(data.size - 1) - baseTime) + (TAIL + 1) * runOverhead()
        if (end - savedOrigin >= columns) return -1
        return at + 1
    }

    /** 时间是 [time]、值是 [value] 的那个采样（同一毫秒里有几个时取最后一个对得上的）；没有时为 −1。 */
    private fun find(data: TimeSeriesBuffer, line: Int, time: Long, value: Float): Int {
        var lo = 0
        var hi = data.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (data.timeAt(mid) <= time) lo = mid + 1 else hi = mid
        }
        var i = lo - 1
        while (i >= 0 && data.timeAt(i) == time) {
            if (same(data.valueAt(line, i), value)) return i
            i--
        }
        return -1
    }

    private fun same(a: Float, b: Float) = a == b || (a.isNaN() && b.isNaN())

    /** 多一笔最多多占几列：两头的圆头，加上前后各一列全透明的。 */
    private fun runOverhead() = 2 * outer + 4f

    private fun restart(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, width: Float, base: Long) {
        this.width = width
        setPen(width)
        baseTime = base
        // 放得下两个窗口：滚满一个窗口才从头算一次
        val gaps = (first until data.size).count { !data.valueAt(line, it).isFinite() }
        val need = ceil(plot.pixels(data.timeAt(data.size - 1) - baseTime) + plot.width + (gaps + TAIL + 8) * runOverhead()).toInt()
        if (outerTop.size < need) {
            reserve(need)
            positions = FloatArray(need * 8)
            onReserve(need)
        } else {
            clear(0, outerTop.size - 1)
        }
        columns = outerTop.size
        size = 0
        origin = 0
        runStart = 0
        dirty = 0
        drawing = false
        committed = 0
        firstTime = data.timeAt(first)
        firstValue = data.valueAt(line, first)
        savedTo = -1
    }

    private fun commit(index: Int, time: Long, value: Float) {
        if (committed % PROBE_EVERY == PROBE_EVERY - 1) {
            val k = (committed / PROBE_EVERY) % PROBES
            probeTimes[k] = time
            probeValues[k] = value
        }
        committed++
        lastTime = time
        lastValue = value
    }

    private fun add(plot: PlotMapping, time: Long, value: Float) {
        if (!value.isFinite()) {
            closeRun()
            return
        }
        val x = plot.pixels(time - baseTime) + phase
        val y = plot.y(value)
        if (drawing) penTo(x, y) else openRun(x, y)
    }

    private fun openRun(x: Float, y: Float) {
        // 前面留一列全透明的
        runStart = size
        origin = ceil(x - outer - 0.5f).toInt() - (runStart + 1)
        dirty = runStart
        drawing = true
        penDown(x, y)
    }

    /** 收一笔：补圆头，把这一笔里变过的列写成顶点，前后各接一列全透明的。 */
    private fun closeRun() {
        if (!drawing) return
        drawing = false
        cap()
        if (to < from || to + 1 >= columns) return
        if (dirty <= from) {
            column(positions, from - 1, from, origin + from - 0.5f)
            onColumn(from - 1, 0f)
        }
        for (c in maxOf(dirty, from)..to) onColumn(c, column(positions, c, c, origin + c + 0.5f))
        column(positions, to + 1, to, origin + to + 1.5f)
        onColumn(to + 1, 0f)
        size = to + 2
    }

    /** 下面开始画临时的：把可能被改到的列记下来。 */
    private fun mark() {
        savedSize = size
        savedOrigin = origin
        savedRunStart = runStart
        savedDrawing = drawing
        savedRunFrom = from
        savedPen[0] = startX
        savedPen[1] = startY
        savedPen[2] = x
        savedPen[3] = y
        savedPen[4] = sinTop
        savedPen[5] = sinBottom
        savedTo = -1
        if (!drawing) return
        savedFrom = firstColumn(x - outer - 1f)
        savedTo = to
        val n = (savedTo - savedFrom + 1).coerceAtLeast(0)
        if (saved.size < n * 4) saved = FloatArray(n * 4)
        if (n == 0) return
        outerTop.copyInto(saved, 0, savedFrom, savedTo + 1)
        innerTop.copyInto(saved, n, savedFrom, savedTo + 1)
        innerBottom.copyInto(saved, n * 2, savedFrom, savedTo + 1)
        outerBottom.copyInto(saved, n * 3, savedFrom, savedTo + 1)
    }

    /** 擦掉临时画的。 */
    private fun rewind() {
        // 临时那几笔最远画到 size − 1
        val wipe = if (savedDrawing) savedFrom else savedSize
        clear(wipe, minOf(size, columns) - 1)
        val n = savedTo - savedFrom + 1
        if (savedDrawing && n > 0) {
            saved.copyInto(outerTop, savedFrom, 0, n)
            saved.copyInto(innerTop, savedFrom, n, n * 2)
            saved.copyInto(innerBottom, savedFrom, n * 2, n * 3)
            saved.copyInto(outerBottom, savedFrom, n * 3, n * 4)
        }
        size = savedSize
        origin = savedOrigin
        runStart = savedRunStart
        drawing = savedDrawing
        dirty = wipe
        from = savedRunFrom
        to = if (savedDrawing) savedTo else -1
        startX = savedPen[0]
        startY = savedPen[1]
        x = savedPen[2]
        y = savedPen[3]
        sinTop = savedPen[4]
        sinBottom = savedPen[5]
    }

    /** 横坐标 [x]（离 [baseTime] 多少像素）往左再退一个笔宽，从哪一列开始画才盖得住。 */
    fun columnAt(x: Float): Int {
        val target = x - 2f
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (positions[mid * 8] < target) lo = mid + 1 else hi = mid
        }
        // 两笔挨得很近时，后一笔的圆头和前一笔的叠着，列不完全按左右排
        return (lo - ceil(2 * outer).toInt() - 4).coerceAtLeast(0)
    }

    /** 数组换成了能放 [columns] 列的。 */
    protected abstract fun onReserve(columns: Int)

    /** 第 [column] 列的顶点重写过了，中间两个点的不透明度是 [alpha]。 */
    protected abstract fun onColumn(column: Int, alpha: Float)

    internal companion object {
        /** 最后这么多个采样还可能变。 */
        const val TAIL = 2
        private const val PROBES = 8
        private const val PROBE_EVERY = 64
    }
}

/** 把 [LineEnvelope] 算出来的画到画布上。一条线一次 [draw]，可以一直重复用。只在主线程用。 */
internal class LineMesh : LineEnvelope() {
    private val paint = vertexPaint()
    private var canvas: Canvas? = null
    private var solid = 0
    private var colors = IntArray(0)

    /**
     * 画一条线。[points] 里用 `moveTo`、`lineTo` 走一遍折线，x 只增不减；断开的地方再 `moveTo`。
     *
     * @param left 只画这两个横坐标之间的像素，外面的不画（和裁切一样）。
     */
    inline fun draw(scope: DrawScope, color: Color, width: Float, left: Float, right: Float, points: LineMesh.() -> Unit) {
        start(scope.drawContext.canvas.nativeCanvas, color.toArgb())
        begin(left, right, width)
        points()
        end()
        stop()
    }

    @PublishedApi
    internal fun start(canvas: Canvas, color: Int) {
        this.canvas = canvas
        solid = color
    }

    @PublishedApi
    internal fun stop() {
        canvas = null
    }

    override fun onRun(positions: FloatArray, alphas: FloatArray, count: Int) {
        val canvas = canvas ?: return
        if (count > MAX_COLUMNS) return
        if (colors.size < count * 4) colors = IntArray(count * 4)
        for (n in 0 until count) colors.setColumn(n, solid, alphas[n])
        canvas.drawStrip(positions, colors, count, paint)
    }
}

/**
 * 同一条线备的两份 [LineTape]：[whole] 的列对着整数像素，[half] 错开半个像素。每一帧按曲线滚到哪了选一份，
 * 平移的距离取整以后离真正的位置不超过四分之一像素（两三百分之一毫米），看不出来。
 *
 * 只有选中的那份往下接；另一份落下的，等轮到它时一起补上，所以每个采样在每份里只算一次。
 */
internal class TapePair<T : LineTape>(private val whole: T, private val half: T) {
    private var base = 0L

    /** 上次画的是哪份数据。 */
    private var source: TimeSeriesBuffer? = null

    /** 选中的那份要往右平移多少像素，整数。 */
    var shift = 0f
        private set

    fun forget() {
        whole.forget()
        half.forget()
    }

    /** 跟上 [data] 现在的样子，返回这一帧画哪份；没有数据时为 null。 */
    fun sync(data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, width: Float): T? {
        // 换了一份数据就从头来：记录里换一列看，两列的范围和首尾可能正好一样，光比内容认不出来
        if (data !== source) {
            forget()
            source = data
        }
        if (data.size == 0) {
            forget()
            return null
        }
        var tape = pick(plot)
        if (!tape.canFollow(data, line, first, plot, width)) {
            // 这份还没用过、另一份还接得上时，照同一个起点补画；否则换个起点，两份都重来
            val other = if (tape === whole) half else whole
            if (!tape.isEmpty || !other.canFollow(data, line, first, plot, width)) {
                forget()
                base = data.timeAt(first)
                tape = pick(plot)
            }
        }
        tape.sync(data, line, first, plot, width, base)
        return tape
    }

    /** 曲线的起点落在哪半个像素上，就用哪份。 */
    private fun pick(plot: PlotMapping): T {
        val halves = floor(plot.x(base) * 2f + 0.5f).toInt()
        val odd = halves and 1
        shift = (halves - odd) / 2f
        return if (odd == 0) whole else half
    }
}

/** 画一条往左滚的时间曲线，见 [LineTape]。一条线一个。只在主线程用。 */
internal class TapeLine {
    private val paint = vertexPaint()
    private val tapes = TapePair(ColorTape(0f), ColorTape(0.5f))
    private var color = 0

    /** 把 [data] 第 [line] 条线从第 [first] 个采样画到最后一个，只画横坐标 [left]..[right] 之间的。 */
    fun draw(scope: DrawScope, data: TimeSeriesBuffer, line: Int, first: Int, plot: PlotMapping, color: Color, width: Float, left: Float, right: Float) {
        val argb = color.toArgb()
        // 颜色写在顶点里，换了颜色从头来
        if (argb != this.color) tapes.forget()
        this.color = argb
        val tape = tapes.sync(data, line, first, plot, width) ?: return
        val shift = tapes.shift
        // 只画像素中心在范围里的列，和逐列算的一样
        val clipLeft = ceil(left - 0.5f)
        val clipRight = floor(right - 0.5f) + 1f
        scope.drawContext.canvas.nativeCanvas.withClip(clipLeft, -HUGE, clipRight, HUGE) {
            translate(shift, 0f)
            // 一次画不完的（断开的地方特别多）分几段，段与段共用一列
            var a = tape.columnAt(left - shift)
            while (tape.size - a >= 2) {
                val n = minOf(tape.size - a, MAX_COLUMNS)
                sharedWindow.copy(tape.positions, tape.colors, a, n)
                drawStrip(sharedWindow.positions, sharedWindow.colors, n, paint)
                a += n - 1
            }
        }
    }

    private inner class ColorTape(phase: Float) : LineTape(phase) {
        var colors = IntArray(0)
            private set

        override fun onReserve(columns: Int) {
            colors = IntArray(columns * 4)
        }

        override fun onColumn(column: Int, alpha: Float) = colors.setColumn(column, color, alpha)
    }

    private companion object {
        const val HUGE = 1e5f
    }
}

/** 顶点颜色会和画笔的颜色相乘，画笔用白色，乘上去才是原来的颜色。 */
private fun vertexPaint() = Paint().apply { color = android.graphics.Color.WHITE }

/** 一列四个顶点的颜色：最外面两个全透明，中间两个是 [solid] 乘上 [alpha]。 */
private fun IntArray.setColumn(n: Int, solid: Int, alpha: Float) {
    val clear = solid and 0xFFFFFF
    val middle = if (alpha >= 1f) solid else clear or (((solid ushr 24) * alpha + 0.5f).toInt() shl 24)
    val i = n * 4
    this[i] = clear
    this[i + 1] = middle
    this[i + 2] = middle
    this[i + 3] = clear
}

/** 画开头 [columns] 列。 */
private fun Canvas.drawStrip(positions: FloatArray, colors: IntArray, columns: Int, paint: Paint) = drawVertices(
    Canvas.VertexMode.TRIANGLES, columns * 8, positions, 0, null, 0, colors, 0,
    stripIndices(columns), 0, (columns - 1) * INDICES_PER_COLUMN, paint,
)

/**
 * 卷轴里看得见的那一段，抄到数组开头再画。
 *
 * `drawVertices` 有从数组中间开始取的参数，但不能用：没给贴图坐标时，系统照样把空指针加上那个偏移去读，应用直接崩掉。
 * 画的时候系统会把数据抄走，所以所有线共用一份。只在主线程用。
 */
private class StripWindow {
    var positions = FloatArray(0)
        private set
    var colors = IntArray(0)
        private set

    fun copy(positions: FloatArray, colors: IntArray, from: Int, columns: Int) {
        if (this.positions.size < columns * 8) {
            val room = columns + columns / 4
            this.positions = FloatArray(room * 8)
            this.colors = IntArray(room * 4)
        }
        positions.copyInto(this.positions, 0, from * 8, (from + columns) * 8)
        colors.copyInto(this.colors, 0, from * 4, (from + columns) * 4)
    }
}

private val sharedWindow = StripWindow()

private const val INDICES_PER_COLUMN = 18

/** 索引是 16 位的，一次最多这么多列；屏幕没有这么宽。 */
private const val MAX_COLUMNS = 16_000

/** 所有线共用一份索引：前面几列的写法和总共多少列无关，长的那份短的也能用。只在主线程用。 */
private var sharedIndices = ShortArray(0)

/** 相邻两列之间三个四边形，一个切成两个三角形。 */
private fun stripIndices(columns: Int): ShortArray {
    val need = (columns - 1).coerceAtLeast(0) * INDICES_PER_COLUMN
    if (sharedIndices.size >= need) return sharedIndices
    val out = ShortArray(need)
    var k = 0
    for (n in 0 until columns - 1) {
        for (row in 0 until 3) {
            val a = n * 4 + row
            out[k++] = a.toShort()
            out[k++] = (a + 4).toShort()
            out[k++] = (a + 1).toShort()
            out[k++] = (a + 1).toShort()
            out[k++] = (a + 4).toShort()
            out[k++] = (a + 5).toShort()
        }
    }
    sharedIndices = out
    return out
}

/** 曲线下面填到底边的那一块：每个采样上下两个点连成一条带子。上沿被曲线压着，不用抗锯齿。用法同 [LineMesh]。 */
internal class AreaMesh {
    private val paint = Paint()
    private var canvas: Canvas? = null
    private var bottom = 0f
    private var positions = FloatArray(256)
    private var n = 0

    inline fun draw(scope: DrawScope, color: Color, bottom: Float, points: AreaMesh.() -> Unit) {
        start(scope.drawContext.canvas.nativeCanvas, color.toArgb(), bottom)
        points()
        stop()
    }

    @PublishedApi
    internal fun start(canvas: Canvas, color: Int, bottom: Float) {
        this.canvas = canvas
        this.bottom = bottom
        paint.color = color
        n = 0
    }

    fun moveTo(x: Float, y: Float) {
        flush()
        lineTo(x, y)
    }

    fun lineTo(x: Float, y: Float) {
        if (n + 4 > positions.size) positions = positions.copyOf(positions.size * 2)
        positions[n++] = x
        positions[n++] = y
        positions[n++] = x
        positions[n++] = bottom
    }

    private fun flush() {
        if (n >= 8) canvas?.drawVertices(Canvas.VertexMode.TRIANGLE_STRIP, n, positions, 0, null, 0, null, 0, null, 0, 0, paint)
        n = 0
    }

    @PublishedApi
    internal fun stop() {
        flush()
        canvas = null
    }
}
