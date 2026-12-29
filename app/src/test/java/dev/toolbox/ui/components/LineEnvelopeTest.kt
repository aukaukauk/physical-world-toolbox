package dev.toolbox.ui.components

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三角形铺出来的粗线和「按离折线的距离算深浅」的标准画法逐像素对比。 */
class LineEnvelopeTest {

    private class P(val x: Float, val y: Float, val pen: Boolean = true)

    /** 把每一笔画进一张深浅图：列中心上，四个点之间按直线过渡，和显卡插值的结果一样。 */
    private class Raster(private val width: Int, private val height: Int) : LineEnvelope() {
        val pixels = Array(height) { FloatArray(width) }
        var runs = 0

        override fun onRun(positions: FloatArray, alphas: FloatArray, count: Int) {
            runs++
            for (n in 1 until count - 1) {
                val i = n * 8
                val column = (positions[i] - 0.5f).toInt()
                for (k in 0 until 4) assertEquals(positions[i], positions[i + k * 2], 0f)
                val ys = FloatArray(4) { positions[i + it * 2 + 1] }
                for (k in 0 until 3) assertTrue("上下颠倒：${ys.toList()}", ys[k] <= ys[k + 1] + 1e-3f)
                for (row in 0 until height) {
                    val y = row + 0.5f
                    val a = when {
                        y < ys[0] || y > ys[3] -> 0f
                        y < ys[1] -> alphas[n] * (y - ys[0]) / (ys[1] - ys[0])
                        y <= ys[2] -> alphas[n]
                        else -> alphas[n] * (ys[3] - y) / (ys[3] - ys[2])
                    }
                    if (a > pixels[row][column]) pixels[row][column] = a
                }
            }
        }
    }

    private fun distance(px: Float, py: Float, points: List<P>): Float {
        var best = Float.POSITIVE_INFINITY
        for (i in points.indices) {
            val b = points[i]
            best = minOf(best, hypot(px - b.x, py - b.y))
            if (!b.pen || i == 0) continue
            val a = points[i - 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = dx * dx + dy * dy
            if (len == 0f) continue
            val t = (((px - a.x) * dx + (py - a.y) * dy) / len).coerceIn(0f, 1f)
            best = minOf(best, hypot(px - a.x - t * dx, py - a.y - t * dy))
        }
        return best
    }

    /** 返回最大差和平均差（只算有颜色的像素）。 */
    private fun compare(points: List<P>, width: Float, w: Int = 220, h: Int = 120, left: Float = 0f, right: Float = w.toFloat()): Pair<Float, Float> {
        val raster = Raster(w, h)
        raster.begin(left, right, width)
        for (p in points) if (p.pen) raster.lineTo(p.x, p.y) else raster.moveTo(p.x, p.y)
        raster.end()
        var worst = 0f
        var sum = 0.0
        var n = 0
        for (row in 0 until h) for (col in 0 until w) {
            val inside = col + 0.5f in left..right
            val expected = if (inside) (width / 2 + 0.5f - distance(col + 0.5f, row + 0.5f, points)).coerceIn(0f, 1f) else 0f
            val got = raster.pixels[row][col]
            if (expected > 0f || got > 0f) {
                val d = abs(expected - got)
                if (d > worst) worst = d
                sum += d
                n++
            }
        }
        return worst to (sum / n.coerceAtLeast(1)).toFloat()
    }

    private fun path(vararg xy: Float) = xy.toList().chunked(2).mapIndexed { i, (x, y) -> P(x, y, pen = i > 0) }

    @Test
    fun `a straight line at any slope matches the distance based one`() {
        for (slope in listOf(0f, 0.2f, -0.5f, 1f, -2f, 5f)) {
            val (worst, mean) = compare(path(20f, 60f - slope * 8, 36f, 60f + slope * 8), width = 7f)
            // 圆头那几列里深浅不完全按直线变，差一点点
            assertTrue("斜率 $slope：最大差 $worst", worst < 0.2f)
            assertTrue("斜率 $slope：平均差 $mean", mean < 0.02f)
        }
    }

    @Test
    fun `a jagged curve denser than the pixels still matches`() {
        val random = Random(7)
        // 最细的曲线是 2 dp，手机上至少 4 像素
        for (width in listOf(4f, 7f, 10.5f)) {
            var x = 12f
            val points = ArrayList<P>()
            points += P(x, 60f, pen = false)
            while (x < 205f) {
                x += random.nextFloat() * 1.6f
                points += P(x, 60f + 30f * sin(x / 9f) + (random.nextFloat() - 0.5f) * 12f)
            }
            val (worst, mean) = compare(points, width)
            // 陡的一段侧边那一列本来是半深不浅的一长条，这里按直线过渡到底，个别像素差得多；放大看不出来，平均差很小
            assertTrue("线宽 $width：最大差 $worst", worst < 0.7f)
            assertTrue("线宽 $width：平均差 $mean", mean < 0.03f)
        }
    }

    @Test
    fun `sparse zigzags get round joins`() {
        val points = path(15f, 100f, 40f, 15f, 70f, 105f, 100f, 60f, 101f, 20f, 160f, 60f, 205f, 60f)
        val (worst, mean) = compare(points, width = 9f)
        // 两段陡线夹出来的角里，个别像素差得多，见上一条
        assertTrue("最大差 $worst", worst < 0.7f)
        assertTrue("平均差 $mean", mean < 0.02f)
    }

    @Test
    fun `gaps stay open and every stroke gets its own caps`() {
        val points = listOf(P(20f, 40f, false), P(60f, 50f), P(100f, 80f, false), P(150f, 70f))
        val (worst, _) = compare(points, width = 8f)
        assertTrue("最大差 $worst", worst < 0.25f)
        val raster = Raster(220, 120)
        raster.begin(0f, 220f, 8f)
        for (p in points) if (p.pen) raster.lineTo(p.x, p.y) else raster.moveTo(p.x, p.y)
        raster.end()
        assertEquals(2, raster.runs)
    }

    @Test
    fun `a single point is a round dot`() {
        val (worst, _) = compare(listOf(P(50.3f, 60.7f, false)), width = 9f)
        assertTrue("最大差 $worst", worst < 0.25f)
    }

    @Test
    fun `nothing is drawn outside the given range`() {
        val points = path(-40f, 30f, 260f, 90f)
        val (worst, _) = compare(points, width = 7f, left = 30f, right = 180f)
        assertTrue("最大差 $worst", worst < 0.05f)
    }

    @Test
    fun `a step back in time stays in the same column`() {
        val raster = Raster(220, 120)
        raster.begin(0f, 220f, 7f)
        raster.moveTo(50f, 60f)
        raster.lineTo(80f, 60f)
        raster.lineTo(70f, 40f)
        raster.lineTo(110f, 40f)
        raster.end()
        // 退回去的那一点画在 80 那一列，后面照常往右
        assertEquals(1f, raster.pixels[50][80], 0.01f)
        assertEquals(0f, raster.pixels[50][60], 0.01f)
        assertEquals(1f, raster.pixels[40][100], 0.01f)
    }

    @Test
    fun `the arrays can be reused for a shorter line`() {
        val raster = Raster(220, 120)
        raster.begin(0f, 220f, 7f)
        raster.moveTo(10f, 20f)
        raster.lineTo(210f, 100f)
        raster.end()
        for (row in raster.pixels) row.fill(0f)
        raster.begin(0f, 220f, 7f)
        raster.moveTo(40f, 60f)
        raster.lineTo(60f, 60f)
        raster.end()
        assertEquals(1f, raster.pixels[60][50], 0f)
        assertEquals(0f, raster.pixels[60][100], 0f)
        assertEquals(0f, raster.pixels[40][60], 0f)
    }
}
