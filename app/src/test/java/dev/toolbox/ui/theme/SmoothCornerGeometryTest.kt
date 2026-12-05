package dev.toolbox.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 平滑圆角的几何。Compose 的 Path 在 JVM 上用不了，所以把路径记成一串直线、贝塞尔、圆弧，逐段检查位置、切线和曲率。
 */
class SmoothCornerGeometryTest {

    // ── 普通圆角（平滑度 0）──

    @Test
    fun `zero smoothing traces the plain rounded rectangle`() {
        val path = trace(300f, 200f, 40f, 40f, 40f, 40f, smoothing = 0f)
        assertTrue("平滑度 0 不该有贝塞尔", path.segments.none { it is Cubic })
        assertTrue(path.segments.filterIsInstance<Arc>().all { abs(it.sweepDeg - 90.0) < 1e-6 })
        val worst = path.samples().maxOf { roundRectDistance(it, 300.0, 200.0, 40.0, 40.0, 40.0, 40.0) }
        assertTrue("离普通圆角矩形最远 $worst px", worst < 1e-3)
        // 周长：直边 2(W + H) − 8r，加上四个四分之一圆
        val expected = 2 * (300 + 200) - 8 * 40 + 2 * PI * 40
        assertEquals(expected, path.length(), 1e-2)
    }

    @Test
    fun `zero smoothing with mixed radii matches the plain rounded rectangle`() {
        val path = trace(240f, 160f, 0f, 24f, 60f, 10f, smoothing = 0f)
        val worst = path.samples().maxOf { roundRectDistance(it, 240.0, 160.0, 0.0, 24.0, 60.0, 10.0) }
        assertTrue("离普通圆角矩形最远 $worst px", worst < 1e-3)
    }

    // ── 连续、闭合 ──

    @Test
    fun `path is one closed continuous contour`() {
        val sizes = listOf(300f to 200f, 120f to 360f, 100f to 100f, 200f to 61f)
        val radii = listOf(floatArrayOf(40f, 40f, 40f, 40f), floatArrayOf(0f, 18f, 44f, 6f))
        for ((w, h) in sizes) for (r in radii) for (s in listOf(0f, 0.25f, 0.6f, 1f)) {
            val path = trace(w, h, r[0], r[1], r[2], r[3], s)
            val label = "${w}×$h ${r.toList()} ξ=$s"
            assertEquals(label, 1, path.moves)
            assertTrue("$label 断开 ${path.maxJump} px", path.maxJump < 1e-3)
            assertTrue("$label 没闭合 ${path.closeGap} px", path.closeGap < 1e-3)
        }
    }

    @Test
    fun `tangent is continuous at every joint`() {
        for (s in listOf(0f, 0.3f, 0.6f, 1f)) {
            val segs = trace(320f, 200f, 48f, 30f, 60f, 12f, s).segments.withoutEmptyLines()
            for (i in segs.indices) {
                val a = segs[i]
                val b = segs[(i + 1) % segs.size]
                val turn = angleBetween(a.tangent(1.0), b.tangent(0.0))
                assertTrue("ξ=$s 第 $i 段和下一段的切线差 $turn rad", turn < 1e-4)
            }
        }
    }

    // ── 曲率 ──

    @Test
    fun `curvature ramps from zero at the edge to 1 over r at the arc`() {
        val radii = floatArrayOf(48f, 30f, 60f, 12f)
        for (s in listOf(0.2f, 0.6f, 1f)) {
            // 平滑度 1 时圆弧缩成一个点（扫过 0°），留着它：两段贝塞尔中间仍要接得上
            val segs = trace(320f, 200f, radii[0], radii[1], radii[2], radii[3], s).segments.withoutEmptyLines()
            val cubics = segs.indices.filter { segs[it] is Cubic }
            assertEquals("ξ=$s：四个角各两段贝塞尔", 8, cubics.size)
            for (i in cubics) {
                val c = segs[i] as Cubic
                val before = segs[(i - 1 + segs.size) % segs.size]
                val after = segs[(i + 1) % segs.size]
                // 一头接直边、一头接圆弧
                val (edgeT, arcT, arc) = when {
                    before is Line && after is Arc -> Triple(0.0, 1.0, after)
                    before is Arc && after is Line -> Triple(1.0, 0.0, before)
                    else -> error("ξ=$s 第 $i 段贝塞尔两边是 $before / $after")
                }
                assertEquals("ξ=$s 接直边处曲率", 0.0, c.curvature(edgeT), 1e-9)
                assertEquals("ξ=$s 接圆弧处曲率 × r", 1.0, c.curvature(arcT) * arc.r, 1e-3)
                // 中间没有尖峰，也不反弯
                val ks = (0..100).map { c.curvature(it / 100.0) * arc.r }
                assertTrue("ξ=$s 曲率 × r 最大 ${ks.max()}", ks.max() < 1.35)
                assertTrue("ξ=$s 曲率 × r 最小 ${ks.min()}", ks.min() > -1e-9)
            }
        }
    }

    // ── 对称 ──

    @Test
    fun `four corners are mirror images of each other`() {
        val w = 320.0
        val h = 200.0
        val path = trace(w.toFloat(), h.toFloat(), 48f, 48f, 48f, 48f, DefaultCornerSmoothing)
        val poly = path.samples(perSegment = 200)
        val points = path.samples(perSegment = 24)
        for (p in points) {
            for (m in listOf(Pt(w - p.x, p.y), Pt(p.x, h - p.y), Pt(w - p.x, h - p.y))) {
                val d = polylineDistance(m, poly)
                assertTrue("$p 的镜像 $m 离路径 $d px", d < 1e-2)
            }
        }
    }

    @Test
    fun `a square is symmetric about its diagonal`() {
        val path = trace(200f, 200f, 36f, 36f, 36f, 36f, DefaultCornerSmoothing)
        val poly = path.samples(perSegment = 200)
        for (p in path.samples(perSegment = 24)) {
            val d = polylineDistance(Pt(p.y, p.x), poly)
            assertTrue("$p 沿对角线翻过去离路径 $d px", d < 1e-2)
        }
    }

    // ── 放不下时截断 ──

    @Test
    fun `radius beyond half the short side becomes a capsule and stays inside`() {
        val path = trace(200f, 80f, 100f, 100f, 100f, 100f, DefaultCornerSmoothing)
        assertTrue("胶囊没有平滑余地，不该有贝塞尔", path.segments.none { it is Cubic })
        assertInside(path, 200.0, 80.0)
        val worst = path.samples().maxOf { roundRectDistance(it, 200.0, 80.0, 40.0, 40.0, 40.0, 40.0) }
        assertTrue("离胶囊最远 $worst px", worst < 1e-3)
    }

    @Test
    fun `smoothing shrinks to fit when the transition would not fit`() {
        // 预算 50：半径 40 放得下，过渡段 1.6 × 40 = 64 放不下，平滑度降到 50 / 40 − 1 = 0.25
        assertEquals(0.25f, effectiveCornerSmoothing(40f, 0.6f, 50f), 1e-6f)
        val path = trace(200f, 100f, 40f, 40f, 40f, 40f, DefaultCornerSmoothing)
        assertPt(Pt(50.0, 0.0), path.start)
        val top = path.segments.first() as Line
        assertEquals(150.0, top.b.x, 1e-4)
        assertTrue(path.segments.any { it is Cubic })
        assertInside(path, 200.0, 100.0)
    }

    @Test
    fun `effective smoothing`() {
        // 直角、胶囊端、没有地方：都是 0
        assertEquals(0f, effectiveCornerSmoothing(0f, 0.6f, 50f), 0f)
        assertEquals(0f, effectiveCornerSmoothing(50f, 0.6f, 50f), 0f)
        assertEquals(0f, effectiveCornerSmoothing(80f, 0.6f, 50f), 0f)
        assertEquals(0f, effectiveCornerSmoothing(10f, 0.6f, 0f), 0f)
        // 放得下就用给的值；超出 0..1 的按边界算
        assertEquals(0.6f, effectiveCornerSmoothing(20f, 0.6f, 50f), 0f)
        assertEquals(1f, effectiveCornerSmoothing(10f, 3f, 50f), 0f)
        // 离胶囊端不到半个像素：过渡段最多长出不到半个像素，看不出来，算胶囊端
        assertEquals(0f, effectiveCornerSmoothing(78.75f, 0.6f, 79f), 0f)
        assertEquals(0f, effectiveCornerSmoothing(49.6f, 0.6f, 50f), 0f)
        // 差半个像素以上照常降低平滑度
        assertEquals(79f / 78.4f - 1f, effectiveCornerSmoothing(78.4f, 0.6f, 79f), 1e-6f)
    }

    @Test
    fun `a near capsule traces the plain rounded rectangle and snaps without a visible step`() {
        // 158 px 高、半径 78.75：和 Outline.Rounded 走的普通圆角一样，画布、转场里画出来的外形也一样
        val near = trace(400f, 158f, 78.75f, 78.75f, 78.75f, 78.75f, DefaultCornerSmoothing)
        assertTrue("离胶囊端不到半个像素，不该有贝塞尔", near.segments.none { it is Cubic })
        val worst = near.samples().maxOf { roundRectDistance(it, 400.0, 158.0, 78.75, 78.75, 78.75, 78.75) }
        assertTrue("离普通圆角矩形最远 $worst px", worst < 1e-3)
        // 半径跨过「离胶囊端半个像素」那一点（变形动画里会连续地经过）时，外形几乎不动
        val smoothed = trace(400f, 158f, 78.5f, 78.5f, 78.5f, 78.5f, DefaultCornerSmoothing)
        val snapped = trace(400f, 158f, 78.501f, 78.501f, 78.501f, 78.501f, DefaultCornerSmoothing)
        assertTrue(smoothed.segments.any { it is Cubic })
        assertTrue(snapped.segments.none { it is Cubic })
        val poly = snapped.samples(perSegment = 400)
        val step = smoothed.samples().maxOf { polylineDistance(it, poly) }
        assertTrue("跨过那一点时外形移动 $step px", step < 0.01)
    }

    // ── 各角不同、直角 ──

    @Test
    fun `mixed radii with a sharp corner`() {
        val s = DefaultCornerSmoothing
        val path = trace(240f, 160f, 0f, 24f, 48f, 8f, s)
        assertInside(path, 240.0, 160.0)
        // 左上直角：从顶点出发，最后回到顶点
        assertPt(Pt(0.0, 0.0), path.start)
        val lines = path.segments.filterIsInstance<Line>()
        assertEquals(4, lines.size)
        // 每段直边的两头都是相邻两个角的过渡段终点：(1 + ξ) × 半径（半径都放得下）
        val p = { r: Double -> (1 + s) * r }
        assertPt(Pt(240 - p(24.0), 0.0), lines[0].b)
        assertPt(Pt(240.0, p(24.0)), lines[1].a)
        assertPt(Pt(240.0, 160 - p(48.0)), lines[1].b)
        assertPt(Pt(240 - p(48.0), 160.0), lines[2].a)
        assertPt(Pt(p(8.0), 160.0), lines[2].b)
        assertPt(Pt(0.0, 160 - p(8.0)), lines[3].a)
        assertPt(Pt(0.0, 0.0), lines[3].b)
        assertTrue(path.maxJump < 1e-3)
        assertTrue(path.closeGap < 1e-3)
    }

    @Test
    fun `an offset rectangle is the same shape moved`() {
        val at = trace(200f, 120f, 30f, 30f, 30f, 30f, DefaultCornerSmoothing).samples()
        val moved = trace(200f, 120f, 30f, 30f, 30f, 30f, DefaultCornerSmoothing, left = 30f, top = 50f).samples()
        assertEquals(at.size, moved.size)
        for (i in at.indices) assertPt(Pt(at[i].x + 30, at[i].y + 50), moved[i], 1e-3)
    }

    // ── 记录路径 ──

    private data class Pt(val x: Double, val y: Double) {
        operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
        operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
        operator fun times(k: Double) = Pt(x * k, y * k)
        fun length() = hypot(x, y)
    }

    private sealed interface Segment {
        fun point(t: Double): Pt

        /** 前进方向（不必是单位向量）。 */
        fun tangent(t: Double): Pt

        fun length(): Double {
            var sum = 0.0
            var prev = point(0.0)
            for (i in 1..400) {
                val p = point(i / 400.0)
                sum += (p - prev).length()
                prev = p
            }
            return sum
        }
    }

    private data class Line(val a: Pt, val b: Pt) : Segment {
        override fun point(t: Double) = a + (b - a) * t
        override fun tangent(t: Double) = b - a
        override fun length() = (b - a).length()
    }

    private data class Cubic(val p0: Pt, val p1: Pt, val p2: Pt, val p3: Pt) : Segment {
        override fun point(t: Double): Pt {
            val u = 1 - t
            return p0 * (u * u * u) + p1 * (3 * u * u * t) + p2 * (3 * u * t * t) + p3 * (t * t * t)
        }

        override fun tangent(t: Double): Pt {
            val u = 1 - t
            return (p1 - p0) * (3 * u * u) + (p2 - p1) * (6 * u * t) + (p3 - p2) * (3 * t * t)
        }

        private fun second(t: Double): Pt = (p2 - p1 * 2.0 + p0) * (6 * (1 - t)) + (p3 - p2 * 2.0 + p1) * (6 * t)

        /** 有符号曲率：顺时针转弯（屏幕坐标）为正。 */
        fun curvature(t: Double): Double {
            val d = tangent(t)
            val dd = second(t)
            val speed = d.length()
            return (d.x * dd.y - d.y * dd.x) / (speed * speed * speed)
        }
    }

    private data class Arc(val c: Pt, val r: Double, val startDeg: Double, val sweepDeg: Double) : Segment {
        private fun angle(t: Double) = (startDeg + sweepDeg * t) * PI / 180
        override fun point(t: Double) = Pt(c.x + r * cos(angle(t)), c.y + r * sin(angle(t)))
        override fun tangent(t: Double) = Pt(-sin(angle(t)), cos(angle(t))) * if (sweepDeg >= 0) 1.0 else -1.0
        override fun length() = r * abs(sweepDeg) * PI / 180
    }

    /** 把几何记下来：每段从上一段的终点开始；接不上的地方（arcTo 会自动补一条直线）记进 [maxJump]。 */
    private class Recorded : SmoothCornerPathSink {
        val segments = mutableListOf<Segment>()
        var moves = 0
        var start = Pt(0.0, 0.0)
        var maxJump = 0.0
        var closeGap = Double.NaN
        private var current = Pt(0.0, 0.0)

        override fun moveTo(x: Float, y: Float) {
            moves++
            start = Pt(x.toDouble(), y.toDouble())
            current = start
        }

        override fun lineTo(x: Float, y: Float) {
            val p = Pt(x.toDouble(), y.toDouble())
            segments += Line(current, p)
            current = p
        }

        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            val c = Cubic(current, Pt(x1.toDouble(), y1.toDouble()), Pt(x2.toDouble(), y2.toDouble()), Pt(x3.toDouble(), y3.toDouble()))
            segments += c
            current = c.p3
        }

        override fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float) {
            val arc = Arc(Pt(cx.toDouble(), cy.toDouble()), radius.toDouble(), startDegrees.toDouble(), sweepDegrees.toDouble())
            maxJump = max(maxJump, (arc.point(0.0) - current).length())
            segments += arc
            current = arc.point(1.0)
        }

        override fun close() {
            closeGap = (current - start).length()
        }

        fun samples(perSegment: Int = 64): List<Pt> = segments.flatMap { s -> (0..perSegment).map { s.point(it.toDouble() / perSegment) } }

        fun length() = segments.sumOf { it.length() }
    }

    private fun trace(
        w: Float,
        h: Float,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float,
        smoothing: Float,
        left: Float = 0f,
        top: Float = 0f,
    ): Recorded = Recorded().also { smoothRoundRect(it, left, top, left + w, top + h, tl, tr, br, bl, smoothing) }

    // ── 几何工具 ──

    /** 两段过渡之间的直边可能正好是 0 长（两个角的过渡段占满了这条边），它没有方向，跳过。 */
    private fun List<Segment>.withoutEmptyLines() = filter { it !is Line || it.length() > 1e-3 }

    private fun angleBetween(a: Pt, b: Pt): Double = abs(atan2(a.x * b.y - a.y * b.x, a.x * b.x + a.y * b.y))

    private fun segmentDistance(p: Pt, a: Pt, b: Pt): Double {
        val ab = b - a
        val len2 = ab.x * ab.x + ab.y * ab.y
        val t = if (len2 == 0.0) 0.0 else (((p.x - a.x) * ab.x + (p.y - a.y) * ab.y) / len2).coerceIn(0.0, 1.0)
        return (p - (a + ab * t)).length()
    }

    private fun polylineDistance(p: Pt, poly: List<Pt>): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until poly.size - 1) best = min(best, segmentDistance(p, poly[i], poly[i + 1]))
        return best
    }

    /** 点到普通圆角矩形（左上角在原点）边界的距离：四段直边加四段四分之一圆，取最近的。 */
    private fun roundRectDistance(p: Pt, w: Double, h: Double, tl: Double, tr: Double, br: Double, bl: Double): Double {
        val edges = listOf(
            segmentDistance(p, Pt(tl, 0.0), Pt(w - tr, 0.0)),
            segmentDistance(p, Pt(w, tr), Pt(w, h - br)),
            segmentDistance(p, Pt(w - br, h), Pt(bl, h)),
            segmentDistance(p, Pt(0.0, h - bl), Pt(0.0, tl)),
        )
        val arcs = listOf(
            quarterDistance(p, Pt(tl, tl), tl, 180.0),
            quarterDistance(p, Pt(w - tr, tr), tr, 270.0),
            quarterDistance(p, Pt(w - br, h - br), br, 0.0),
            quarterDistance(p, Pt(bl, h - bl), bl, 90.0),
        )
        return (edges + arcs).min()
    }

    /** 点到从 [fromDeg] 顺时针 90° 的那段圆弧的距离。 */
    private fun quarterDistance(p: Pt, c: Pt, r: Double, fromDeg: Double): Double {
        val d = p - c
        var a = atan2(d.y, d.x) * 180 / PI - fromDeg
        while (a < 0) a += 360
        while (a >= 360) a -= 360
        if (a <= 90) return abs(d.length() - r)
        val from = fromDeg * PI / 180
        val to = (fromDeg + 90) * PI / 180
        return min((p - Pt(c.x + r * cos(from), c.y + r * sin(from))).length(), (p - Pt(c.x + r * cos(to), c.y + r * sin(to))).length())
    }

    private fun assertInside(path: Recorded, w: Double, h: Double) {
        for (p in path.samples()) {
            assertTrue("$p 出了 ${w}×$h", p.x >= -1e-3 && p.x <= w + 1e-3 && p.y >= -1e-3 && p.y <= h + 1e-3)
        }
    }

    private fun assertPt(expected: Pt, actual: Pt, tolerance: Double = 1e-3) {
        assertTrue("应为 $expected，实际 $actual", abs(expected.x - actual.x) <= tolerance && abs(expected.y - actual.y) <= tolerance)
    }
}
