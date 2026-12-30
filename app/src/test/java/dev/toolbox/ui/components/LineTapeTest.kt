package dev.toolbox.ui.components

import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 攒着算的曲线和每次从头算的曲线画出来要一样。 */
class LineTapeTest {

    private class Tape(phase: Float) : LineTape(phase) {
        var alphas = FloatArray(0)
        var written = 0

        override fun onReserve(columns: Int) {
            alphas = FloatArray(columns)
        }

        override fun onColumn(column: Int, alpha: Float) {
            alphas[column] = alpha
            written++
        }

        /** 横坐标 [x]、纵坐标 [y] 处有多深：相邻两列之间、上下四点之间都按直线过渡。 */
        fun depth(x: Float, y: Float): Float {
            var best = 0f
            for (c in 0 until size - 1) {
                val x0 = positions[c * 8]
                val x1 = positions[c * 8 + 8]
                if (x < x0 || x > x1 || x1 <= x0) continue
                val f = (x - x0) / (x1 - x0)
                val ys = FloatArray(4) { positions[c * 8 + it * 2 + 1] * (1 - f) + positions[c * 8 + it * 2 + 9] * f }
                val a = alphas[c] * (1 - f) + alphas[c + 1] * f
                val v = when {
                    y < ys[0] || y > ys[3] -> 0f
                    y < ys[1] -> a * (y - ys[0]) / (ys[1] - ys[0])
                    y <= ys[2] -> a
                    else -> a * (ys[3] - y) / (ys[3] - ys[2])
                }
                if (v > best) best = v
            }
            return best
        }
    }

    /** 错开半个像素的两份，和这条线换过几次起点。 */
    private class Curve {
        private val whole = Tape(0f)
        private val half = Tape(0.5f)
        val pair = TapePair(whole, half)
        private var base = Long.MIN_VALUE
        var restarts = 0
            private set

        /** 上一帧重写了几列。 */
        val written get() = whole.written + half.written
        lateinit var shown: Tape

        fun sync(data: TimeSeriesBuffer, plot: PlotMapping) {
            whole.written = 0
            half.written = 0
            shown = pair.sync(data, 0, firstVisibleIndex(data, plot.from), plot, PEN)!!
            if (shown.baseTime != base) restarts++
            base = shown.baseTime
        }
    }

    private class Feed(val data: TimeSeriesBuffer = TimeSeriesBuffer(4_000)) {
        val times = ArrayList<Long>()
        val values = ArrayList<Float>()

        fun add(t: Long, v: Float) {
            times += t
            values += v
        }

        /** 像历史缓冲那样只交出窗口里的，窗口左边多留一个。 */
        fun publish() {
            val start = times.last() - WINDOW
            while (times.size >= 2 && times[1] <= start) {
                times.removeAt(0)
                values.removeAt(0)
            }
            data.replaceAll(times.size, { times[it] }, { _, i -> values[i] })
        }
    }

    private fun plot(data: TimeSeriesBuffer, lo: Float = -2f, hi: Float = 2f) =
        PlotMapping(from = data.latestTime!! - WINDOW, windowMillis = WINDOW, left = 40f, width = WIDTH, lo = lo, hi = hi, top = 10f, bottom = 210f)

    /** 平移整数个像素、离真正的位置不超过四分之一像素，画出来和刚从头算的一份一样。 */
    private fun assertSame(curve: Curve, data: TimeSeriesBuffer, plot: PlotMapping, note: String) {
        val shown = curve.shown
        val shift = curve.pair.shift
        assertEquals("$note：平移的不是整数像素", 0f, shift % 1f, 0f)
        assertEquals("$note：位置", plot.x(shown.baseTime), shift + shown.phase, 0.2501f)
        val fresh = Tape(shown.phase).apply { sync(data, 0, firstVisibleIndex(data, plot.from), plot, PEN, shown.baseTime) }
        val random = Random(1)
        repeat(160) {
            val x = 40.5f + random.nextInt(WIDTH.toInt()) - shift
            val y = 10.5f + random.nextInt(200)
            val a = shown.depth(x, y)
            val b = fresh.depth(x, y)
            assertTrue("$note：($x, $y) 处 $a，应当是 $b", abs(a - b) < 0.02f)
        }
    }

    private fun wave(i: Int, random: Random) = 1.2f * sin(i / 25f) + (random.nextFloat() - 0.5f) * 0.4f

    @Test
    fun `growing by a few samples a frame gives the same curve as starting over`() {
        val random = Random(3)
        val feed = Feed()
        val curve = Curve()
        var i = 0
        repeat(150) { frame ->
            repeat(1 + frame % 3) { feed.add(i++ * 11L, wave(i, random)) }
            feed.publish()
            val plot = plot(feed.data)
            curve.sync(feed.data, plot)
            if (frame % 10 == 9) assertSame(curve, feed.data, plot, "第 $frame 帧")
        }
        assertEquals(1, curve.restarts)
    }

    @Test
    fun `a full window scrolls without starting over every frame`() {
        val random = Random(5)
        val feed = Feed()
        val curve = Curve()
        repeat(1_000) { feed.add(it * 11L, wave(it, random)) }
        var i = 1_000
        val written = ArrayList<Int>()
        repeat(1_500) { frame ->
            feed.add(i++ * 11L, wave(i, random))
            feed.publish()
            val plot = plot(feed.data)
            curve.sync(feed.data, plot)
            written += curve.written
            if (frame % 100 == 99) assertSame(curve, feed.data, plot, "第 $frame 帧")
        }
        // 滚满一个窗口才重来一次；平时一帧只重写十几列
        assertTrue("重来了 ${curve.restarts} 次", curve.restarts in 2..4)
        assertTrue("平时一帧重写 ${written.sorted()[written.size * 98 / 100]} 列", written.sorted()[written.size * 98 / 100] < 40)
    }

    @Test
    fun `the last two samples may still change`() {
        val random = Random(9)
        val feed = Feed()
        val curve = Curve()
        repeat(300) { feed.add(it * 10L, wave(it, random)) }
        repeat(60) { frame ->
            // 抽稀时最后一格的两个点换成最低、最高，第二个点的时间往后跟
            val n = feed.values.size
            if (frame % 2 == 0) {
                feed.values[n - 2] = feed.values[n - 2] - 0.5f
                feed.values[n - 1] = feed.values[n - 1] + 0.5f
                feed.times[n - 1] = feed.times[n - 1] + 3
            } else {
                val t = feed.times.last()
                feed.add(t + 7, wave(t.toInt(), random))
                feed.add(t + 17, wave(t.toInt() + 1, random))
            }
            feed.publish()
            val plot = plot(feed.data)
            curve.sync(feed.data, plot)
            assertSame(curve, feed.data, plot, "第 $frame 帧")
        }
        assertEquals(1, curve.restarts)
    }

    @Test
    fun `gaps end one stroke and start another`() {
        val random = Random(11)
        val feed = Feed()
        val curve = Curve()
        repeat(700) { i ->
            val v = if (i % 47 in 0..1) Float.NaN else wave(i, random)
            feed.add(i * 11L, v)
            // 断开处的点和前一个点同一毫秒
            if (i % 90 == 89) feed.add(i * 11L, Float.NaN)
            feed.publish()
            val plot = plot(feed.data)
            curve.sync(feed.data, plot)
            if (i % 23 == 22) assertSame(curve, feed.data, plot, "第 $i 个")
        }
        // 断开的地方多占几列，一开始没算到，中间会多重来一两次
        assertTrue("重来了 ${curve.restarts} 次", curve.restarts <= 4)
    }

    /** 记录里换一列看：时间、最低最高、第一个和倒数第三个都一样，中间不一样。 */
    @Test
    fun `another column that starts and ends the same still starts over`() {
        val square = { half: Int -> Feed().apply { repeat(40) { add(it * 250L, if (it % (2 * half) < half) 1f else -1f) }; publish() } }
        val curve = Curve()
        for ((note, feed) in listOf("第一列" to square(4), "换到另一列" to square(5))) {
            val plot = plot(feed.data)
            curve.sync(feed.data, plot)
            assertSame(curve, feed.data, plot, note)
        }
    }

    @Test
    fun `a single changed interior sample in the same buffer repaints the peak`() {
        val chart = TimeSeriesBuffer(40)
        val curve = Curve()
        fun draw(peak: Float) {
            chart.replaceAll(40, { it * 250L }, { _, k -> if (k == 21) peak else 0f })
            curve.sync(chart, plot(chart))
        }
        draw(0f)
        val flat = curve.shown
        val y0 = (0 until flat.size).minOf { flat.positions[it * 8 + 1] }
        draw(1.5f)
        val shown = curve.shown
        val y1 = (0 until shown.size).minOf { shown.positions[it * 8 + 1] }
        assertTrue(y1 < y0 - 60f)
        assertSame(curve, chart, plot(chart), "中间一个点改变")
    }

    @Test
    fun `other data, a cleared buffer or a new scale start over`() {
        val random = Random(13)
        val feed = Feed()
        val curve = Curve()
        fun show(note: String, plot: PlotMapping = plot(feed.data)) {
            curve.sync(feed.data, plot)
            assertSame(curve, feed.data, plot, note)
        }
        repeat(400) { feed.add(it * 10L, wave(it, random)) }
        feed.publish()
        show("开头")

        // 换了一个通道：时间一样，值不一样
        for (i in feed.values.indices) feed.values[i] = -feed.values[i]
        feed.publish()
        show("换了数据")

        // 清空以后重新来
        feed.times.clear()
        feed.values.clear()
        repeat(30) { feed.add(4_000L + it * 10L, wave(it, random)) }
        feed.publish()
        show("清空以后")

        // 纵轴换了范围
        feed.add(4_400L, 0.3f)
        feed.publish()
        show("换了范围", plot(feed.data, lo = -5f, hi = 5f))

        feed.data.clear()
        assertNull(curve.pair.sync(feed.data, 0, 0, plot(Feed().apply { add(0L, 0f); publish() }.data), PEN))
    }

    private companion object {
        const val WINDOW = 10_000L
        const val WIDTH = 1_000f
        const val PEN = 7f
    }
}
