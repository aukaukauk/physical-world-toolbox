package dev.toolbox.ui.theme

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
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
import kotlin.random.Random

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

    // ── 写成贝塞尔以后仍是外凸的 ──

    @Test
    fun `the drawn path is convex at any size and place`() {
        // 系统按单精度坐标逐点看拐弯方向，有一处往外拐就当成凹的，改在 CPU 上画蒙版。转场里的宽高、位置都是任意小数
        val random = Random(7)
        repeat(20_000) { n ->
            val w = 60f + random.nextFloat() * 1100f
            val h = 60f + random.nextFloat() * 2400f
            val left = if (n % 2 == 0) 0f else random.nextFloat() * 1000f
            val top = if (n % 2 == 0) 0f else random.nextFloat() * 2000f
            val r = 12f + random.nextFloat() * 130f
            val path = Drawn()
            smoothRoundRect(path, left, top, left + w, top + h, r, r, r, r, DefaultCornerSmoothing)
            assertTrue("${w}×$h 圆角 $r 位置 ($left, $top)：${path.wrongTurn()}", path.wrongTurn() == null)
        }
    }

    @Test
    fun `whole pixel capsules and cards are convex`() {
        for (w in 40..1200 step 7) for (h in listOf(36, 90, 119, 144, 180, 237, 483, 1000)) for (r in listOf(42f, 54f, 66f, 84f, 96f, 132f, 5000f)) {
            val path = Drawn()
            smoothRoundRect(path, 0f, 0f, w.toFloat(), h.toFloat(), r, r, r, r, DefaultCornerSmoothing)
            assertTrue("$w×$h 圆角 $r：${path.wrongTurn()}", path.wrongTurn() == null)
        }
    }

    @Test
    fun `the drawn path stays on the exact outline`() {
        for ((w, h, r) in listOf(Triple(1000f, 1000f, 132f), Triple(760f, 180f, 90f), Triple(313f, 237f, 66f), Triple(200f, 200f, 80f))) {
            val exact = trace(w, h, r, r, r, r, DefaultCornerSmoothing).samples(perSegment = 400)
            val drawn = Drawn().also { smoothRoundRect(it, 0f, 0f, w, h, r, r, r, r, DefaultCornerSmoothing) }
            val worst = drawn.samples().maxOf { polylineDistance(it, exact) }
            assertTrue("$w×$h 圆角 $r 离准确的外形最远 $worst px", worst < r * 6e-4)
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
    fun `radius beyond half the short side is clamped to a smooth capsule and stays inside`() {
        val path = trace(200f, 80f, 100f, 100f, 100f, 100f, DefaultCornerSmoothing)
        // 半径截到半高 40，和直接给 40 画出来的一模一样
        assertEquals(trace(200f, 80f, 40f, 40f, 40f, 40f, DefaultCornerSmoothing).segments, path.segments)
        assertTrue(path.segments.filterIsInstance<Arc>().all { abs(it.r - 40.0) < 1e-6 })
        // 长边方向每端两段过渡（上下各一段），短边方向没有：两端各是两段圆弧在半高处相接
        assertEquals(4, path.segments.count { it is Cubic })
        assertInside(path, 200.0, 80.0)
        assertTrue(path.maxJump < 1e-3)
        assertTrue(path.closeGap < 1e-3)
    }

    @Test
    fun `smoothing shrinks to fit only along the side that is too short`() {
        // 竖直边一半 50：半径 40 放得下，过渡段 1.6 × 40 = 64 放不下，这一侧的平滑度降到 50 / 40 − 1 = 0.25
        assertEquals(0.25f, effectiveCornerSmoothing(40f, 0.6f, 50f), 1e-6f)
        // 水平边一半 100：放得下，照常 0.6
        assertEquals(0.6f, effectiveCornerSmoothing(40f, 0.6f, 100f), 0f)
        val path = trace(200f, 100f, 40f, 40f, 40f, 40f, DefaultCornerSmoothing)
        val lines = path.segments.filterIsInstance<Line>()
        // 上下边：过渡段 64；左右边：过渡段正好占满一半，两个角在半高处相接
        assertPt(Pt(64.0, 0.0), path.start)
        assertPt(Pt(136.0, 0.0), lines[0].b)
        assertPt(Pt(200.0, 50.0), lines[1].a)
        assertPt(Pt(200.0, 50.0), lines[1].b)
        assertPt(Pt(136.0, 100.0), lines[2].a)
        assertPt(Pt(64.0, 100.0), lines[2].b)
        assertPt(Pt(0.0, 50.0), lines[3].a)
        assertPt(Pt(0.0, 50.0), lines[3].b)
        // 每个角两段过渡，圆弧扫过 90° − 45° × (0.6 + 0.25)
        assertEquals(8, path.segments.count { it is Cubic })
        for (arc in path.segments.filterIsInstance<Arc>()) assertEquals(90.0 - 45.0 * 0.85, arc.sweepDeg, 1e-3)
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
    fun `a near capsule snaps only its short side and moves without a visible step`() {
        // 158 px 高、半径 78.75：竖直方向离胶囊端不到半个像素，那一侧不平滑，两端是普通圆弧接 0.5 px 的直边；
        // 水平方向照常平滑
        val near = trace(400f, 158f, 78.75f, 78.75f, 78.75f, 78.75f, DefaultCornerSmoothing)
        val cubics = near.segments.filterIsInstance<Cubic>()
        assertEquals("只有上下两条长边上有过渡段", 4, cubics.size)
        for (c in cubics) assertTrue("过渡段应贴着上下边：$c", abs(c.p0.y - c.p1.y) < 1e-6 || abs(c.p3.y - c.p2.y) < 1e-6)
        for (arc in near.segments.filterIsInstance<Arc>()) assertEquals(90.0 - 45.0 * 0.6, arc.sweepDeg, 1e-3)
        val ends = near.segments.filterIsInstance<Line>().filter { abs(it.a.x - it.b.x) < 1e-6 }
        assertEquals(2, ends.size)
        for (e in ends) assertEquals(158.0 - 2 * 78.75, e.length(), 1e-3)
        // 半径跨过「离胶囊端半个像素」那一点（变形动画里会连续地经过）时，外形几乎不动
        val smoothed = trace(400f, 158f, 78.5f, 78.5f, 78.5f, 78.5f, DefaultCornerSmoothing)
        val snapped = trace(400f, 158f, 78.501f, 78.501f, 78.501f, 78.501f, DefaultCornerSmoothing)
        assertEquals(8, smoothed.segments.count { it is Cubic })
        assertEquals(4, snapped.segments.count { it is Cubic })
        val poly = snapped.samples(perSegment = 400)
        val step = smoothed.samples().maxOf { polylineDistance(it, poly) }
        assertTrue("跨过那一点时外形移动 $step px", step < 0.01)
    }

    // ── 胶囊 ──

    @Test
    fun `a horizontal capsule has smooth ends that meet at half height`() {
        assertSmoothCapsule(300f, 60f)
        // 高度不是整数、长短差得不多也一样
        assertSmoothCapsule(129f, 48.5f)
    }

    @Test
    fun `a vertical capsule has smooth ends that meet at half width`() {
        assertSmoothCapsule(60f, 300f)
        assertSmoothCapsule(48.5f, 129f)
    }

    @Test
    fun `a capsule is mirror symmetric`() {
        for ((w, h) in listOf(300.0 to 60.0, 60.0 to 300.0)) {
            val path = trace(w.toFloat(), h.toFloat(), 1000f, 1000f, 1000f, 1000f, DefaultCornerSmoothing)
            val poly = path.samples(perSegment = 200)
            for (p in path.samples(perSegment = 24)) {
                for (m in listOf(Pt(w - p.x, p.y), Pt(p.x, h - p.y), Pt(w - p.x, h - p.y))) {
                    val d = polylineDistance(m, poly)
                    assertTrue("${w}×$h：$p 的镜像 $m 离路径 $d px", d < 1e-2)
                }
            }
        }
    }

    @Test
    fun `a circle stays a circle`() {
        val path = trace(80f, 80f, 40f, 40f, 40f, 40f, DefaultCornerSmoothing)
        assertTrue("正圆两个方向都没有余地，不该有贝塞尔", path.segments.none { it is Cubic })
        val arcs = path.segments.filterIsInstance<Arc>()
        assertEquals(4, arcs.size)
        assertTrue(arcs.all { abs(it.sweepDeg - 90.0) < 1e-6 && abs(it.r - 40.0) < 1e-6 })
        val worst = path.samples().maxOf { abs((it - Pt(40.0, 40.0)).length() - 40.0) }
        assertTrue("离圆最远 $worst px", worst < 1e-3)
    }

    @Test
    fun `stretching a circle into a capsule moves the outline continuously`() {
        // 正方形慢慢拉宽（短标签、几乎是正方形的药丸）：长边方向的平滑度从 0 连续地长上去，外形不跳。
        // 宽度每次加 0.05 px，右半边跟着右移 0.05 px，平滑度一下子从 0 跳到 0.6 会让外形动约 0.4 px
        var previous: Recorded? = null
        for (i in 0..80) {
            val w = 80f + i * 0.05f
            val path = trace(w, 80f, 40f, 40f, 40f, 40f, DefaultCornerSmoothing)
            assertInside(path, w.toDouble(), 80.0)
            assertTrue(path.maxJump < 1e-3 && path.closeGap < 1e-3)
            previous?.let { prev ->
                val poly = path.samples(perSegment = 100)
                val step = prev.samples(perSegment = 16).maxOf { polylineDistance(it, poly) }
                assertTrue("宽 $w 时外形移动 $step px", step < 0.1)
            }
            previous = path
        }
        assertTrue(previous!!.segments.any { it is Cubic })
    }

    @Test
    fun `the primary button morph from 30 to 20 moves the outline continuously`() {
        // 高 60、宽 300 的主按钮：半径 30 是胶囊（竖直方向不平滑），降到 20 时竖直方向的平滑度连续地长到 0.5，
        // 水平方向一直是 0.6。相邻两帧半径差 0.1 px 时外形最多动零点零几个像素，没有哪一帧跳
        val h = 60f
        val w = 300f
        var previous: Recorded? = null
        var previousXi = Float.NaN
        var worst = 0.0
        for (i in 0..100) {
            val r = 20f + i * 0.1f
            assertEquals(0.6f, effectiveCornerSmoothing(r, DefaultCornerSmoothing, w / 2f), 0f)
            val xi = effectiveCornerSmoothing(r, DefaultCornerSmoothing, h / 2f)
            if (!previousXi.isNaN()) {
                assertTrue("r=$r 竖直方向的平滑度应随半径变大而变小：$previousXi → $xi", xi <= previousXi)
                assertTrue("r=$r 竖直方向的平滑度跳了 ${previousXi - xi}", previousXi - xi < 0.025f)
            }
            previousXi = xi
            val path = trace(w, h, r, r, r, r, DefaultCornerSmoothing)
            assertInside(path, w.toDouble(), h.toDouble())
            previous?.let { prev ->
                val poly = path.samples(perSegment = 100)
                worst = max(worst, prev.samples(perSegment = 16).maxOf { polylineDistance(it, poly) })
            }
            previous = path
        }
        assertEquals("半径 20 时竖直方向的平滑度", 0.5f, effectiveCornerSmoothing(20f, DefaultCornerSmoothing, 30f), 1e-6f)
        assertEquals("半径 30 时是胶囊端", 0f, previousXi, 0f)
        assertTrue("相邻两帧外形最多移动 $worst px", worst < 0.06)
    }

    // ── 一个角两个方向不同 ──

    @Test
    fun `each side of a corner smooths on its own`() {
        // 300 × 100：左上 50 竖直方向是胶囊端（0）、水平 0.6；右上 20 两边都是 0.6；
        // 右下 45 竖直方向放不下（50 / 45 − 1 ≈ 0.111）、水平 0.6；左下直角
        val path = trace(300f, 100f, 50f, 20f, 45f, 0f, DefaultCornerSmoothing)
        val lines = path.segments.filterIsInstance<Line>()
        assertEquals(4, lines.size)
        assertPt(Pt(80.0, 0.0), path.start)
        assertPt(Pt(268.0, 0.0), lines[0].b)
        assertPt(Pt(300.0, 32.0), lines[1].a)
        assertPt(Pt(300.0, 50.0), lines[1].b)
        assertPt(Pt(228.0, 100.0), lines[2].a)
        assertPt(Pt(0.0, 100.0), lines[2].b)
        assertPt(Pt(0.0, 100.0), lines[3].a)
        assertPt(Pt(0.0, 50.0), lines[3].b)
        assertEquals("左上 1 段、右上 2 段、右下 2 段", 5, path.segments.count { it is Cubic })
        val sweeps = path.segments.filterIsInstance<Arc>().map { it.sweepDeg }
        assertEquals(3, sweeps.size)
        assertEquals("右上", 90.0 - 27.0 - 27.0, sweeps[0], 1e-3)
        assertEquals("右下", 90.0 - 45.0 * (50.0 / 45.0 - 1) - 27.0, sweeps[1], 1e-3)
        assertEquals("左上", 90.0 - 0.0 - 27.0, sweeps[2], 1e-3)
        assertCurvatureRamps(path.segments.withoutEmptyLines(), "各角不同")
        assertTangentContinuous(path.segments.withoutEmptyLines(), "各角不同")
        assertInside(path, 300.0, 100.0)
        assertTrue(path.maxJump < 1e-3)
        assertTrue(path.closeGap < 1e-3)
    }

    @Test
    fun `right to left mirrors the smooth outline`() {
        // 四个角各不相同，有胶囊端、有放不下的、有直角：RTL 时外形是 LTR 的左右镜像
        val size = Size(300f, 100f)
        fun traceIn(direction: LayoutDirection): Recorded {
            val c = cornerLayout(size, topStart = 50f, topEnd = 20f, bottomEnd = 45f, bottomStart = 0f, direction)
            return trace(
                300f, 100f,
                c.topLeftCornerRadius.x, c.topRightCornerRadius.x, c.bottomRightCornerRadius.x, c.bottomLeftCornerRadius.x,
                DefaultCornerSmoothing,
            )
        }
        val ltr = traceIn(LayoutDirection.Ltr)
        val rtl = traceIn(LayoutDirection.Rtl)
        val poly = ltr.samples(perSegment = 200)
        for (p in rtl.samples(perSegment = 24)) {
            val d = polylineDistance(Pt(300.0 - p.x, p.y), poly)
            assertTrue("RTL 的 $p 翻过来离 LTR 的外形 $d px", d < 1e-2)
        }
        // RTL 的右上角是 topStart：竖直方向是胶囊端，那一侧没有过渡段
        assertPt(Pt(300.0, 50.0), rtl.segments.filterIsInstance<Line>()[1].a)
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

    // ── 角外面的盖片 ──

    @Test
    fun `corner covers fill exactly what the shape leaves out`() {
        // 有胶囊端、有放不下的、有直角；有取景框那样的大块；有正圆
        val cases = listOf(
            Triple(300f, 100f, floatArrayOf(50f, 20f, 45f, 0f)),
            Triple(180f, 170f, floatArrayOf(26f, 26f, 26f, 26f)),
            Triple(80f, 80f, floatArrayOf(40f, 40f, 40f, 40f)),
        )
        for ((w, h, r) in cases) {
            val label = "${w}×$h ${r.toList()}"
            val shape = trace(w, h, r[0], r[1], r[2], r[3], DefaultCornerSmoothing).samples(perSegment = 48)
            val covers = List(4) { corner ->
                val cover = Recorded().also { smoothCornerCover(it, corner, w, h, r[corner], DefaultCornerSmoothing) }
                assertTrue("$label 第 $corner 块断开 ${cover.maxJump} px", cover.maxJump < 1e-3)
                cover.samples(perSegment = 48)
            }
            assertTrue("$label 直角没有盖片", covers.withIndex().all { (i, c) -> c.isEmpty() == (r[i] == 0f) })
            // 画布上的每一点要么在外形里，要么正好在一块盖片里
            var y = 0.37
            while (y < h) {
                var x = 0.41
                while (x < w) {
                    val p = Pt(x, y)
                    val layers = (if (contains(shape, p)) 1 else 0) + covers.count { contains(it, p) }
                    assertEquals("$label 的 $p 被盖了几层", 1, layers)
                    x += 1.5
                }
                y += 1.5
            }
            // 往画布外多出一点，边落在半个像素上时也盖得住
            val outside = listOf(Pt(-0.5, -0.5), Pt(w + 0.5, -0.5), Pt(w + 0.5, h + 0.5), Pt(-0.5, h + 0.5))
            outside.forEachIndexed { corner, p -> assertEquals("$label 第 $corner 块", r[corner] != 0f, contains(covers[corner], p)) }
        }
    }

    /** 点在多边形里（射线法）。 */
    private fun contains(polygon: List<Pt>, p: Pt): Boolean {
        var inside = false
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            if ((a.y > p.y) != (b.y > p.y) && p.x < a.x + (p.y - a.y) / (b.y - a.y) * (b.x - a.x)) inside = !inside
        }
        return inside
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

    /** 实际交给系统画的那条路径（圆弧已经换成贝塞尔），按单精度记下所有点。 */
    private class Drawn : ConvexArcSink() {
        private val xs = ArrayList<Float>()
        private val ys = ArrayList<Float>()
        private val curves = ArrayList<Segment>()

        private fun add(x: Float, y: Float) {
            xs += x
            ys += y
        }

        private fun last() = Pt(xs.last().toDouble(), ys.last().toDouble())

        override fun move(x: Float, y: Float) = add(x, y)

        override fun line(x: Float, y: Float) {
            curves += Line(last(), Pt(x.toDouble(), y.toDouble()))
            add(x, y)
        }

        override fun cubic(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            curves += Cubic(last(), Pt(x1.toDouble(), y1.toDouble()), Pt(x2.toDouble(), y2.toDouble()), Pt(x3.toDouble(), y3.toDouble()))
            add(x1, y1)
            add(x2, y2)
            add(x3, y3)
        }

        override fun close() = Unit

        fun samples(): List<Pt> = curves.flatMap { s -> (0..64).map { s.point(it / 64.0) } }

        /** 第一处往外拐的地方；没有就是外凸的。和系统的判断一样：相邻两段控制线的叉积（单精度）不能变号，也不能掉头。 */
        fun wrongTurn(): String? {
            var ux = 0f
            var uy = 0f
            val n = xs.size
            // 绕回起点以后再多走几步，把接口处也看了
            for (i in 1..n + 3) {
                val vx = xs[i % n] - xs[(i - 1) % n]
                val vy = ys[i % n] - ys[(i - 1) % n]
                if (vx == 0f && vy == 0f) continue
                val cross = ux * vy - uy * vx
                if (cross < 0f || (cross == 0f && ux * vx + uy * vy < 0f)) return "第 $i 个点 (${xs[i % n]}, ${ys[i % n]})，叉积 $cross"
                ux = vx
                uy = vy
            }
            return null
        }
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

        override fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float, endX: Float, endY: Float) {
            val arc = Arc(Pt(cx.toDouble(), cy.toDouble()), radius.toDouble(), startDegrees.toDouble(), sweepDegrees.toDouble())
            maxJump = max(maxJump, (arc.point(0.0) - current).length())
            maxJump = max(maxJump, (arc.point(1.0) - Pt(endX.toDouble(), endY.toDouble())).length())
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

    /**
     * [w] × [h] 的胶囊（半径给得很大，截到短边一半）：长边方向从直边经过渡段弯进圆弧，曲率从 0 长到 1 / r；
     * 短边方向不平滑，两端各是两段同心同半径的圆弧，正好在短边中点相接，切线、曲率都连续；闭合、不越界。
     */
    private fun assertSmoothCapsule(w: Float, h: Float) {
        val label = "${w}×$h"
        val horizontal = w > h
        val r = min(w, h) / 2.0
        val path = trace(w, h, 1000f, 1000f, 1000f, 1000f, DefaultCornerSmoothing)
        assertEquals(label, 1, path.moves)
        assertTrue("$label 断开 ${path.maxJump} px", path.maxJump < 1e-3)
        assertTrue("$label 没闭合 ${path.closeGap} px", path.closeGap < 1e-3)
        assertInside(path, w.toDouble(), h.toDouble())
        val segs = path.segments.withoutEmptyLines()
        // 长边方向：两条直边，每条两头各一段过渡（长边一半放得下 1.6 r 时平滑度就是 0.6）
        val xi = min(DefaultCornerSmoothing.toDouble(), (max(w, h) / 2.0) / r - 1)
        assertEquals(label, 4, segs.count { it is Cubic })
        for (i in segs.indices) {
            val c = segs[i] as? Cubic ?: continue
            val edgeEnd = if (segs[(i - 1 + segs.size) % segs.size] is Line) c.p0 else c.p3
            val onLongSide = if (horizontal) abs(edgeEnd.y) < 1e-6 || abs(edgeEnd.y - h) < 1e-6 else abs(edgeEnd.x) < 1e-6 || abs(edgeEnd.x - w) < 1e-6
            assertTrue("$label 过渡段应从长边出发：$edgeEnd", onLongSide)
            val along = if (horizontal) min(edgeEnd.x, w - edgeEnd.x) else min(edgeEnd.y, h - edgeEnd.y)
            assertEquals("$label 过渡段从离顶点 (1 + ξ) r 处出发", (1 + xi) * r, along, 1e-3)
        }
        assertCurvatureRamps(segs, label)
        assertTangentContinuous(segs, label)
        // 短边方向：两端各一对相邻的圆弧，圆心、半径相同，在短边中点相接
        val joints = segs.indices.filter { segs[it] is Arc && segs[(it + 1) % segs.size] is Arc }
        assertEquals(label, 2, joints.size)
        for (i in joints) {
            val a = segs[i] as Arc
            val b = segs[(i + 1) % segs.size] as Arc
            assertPt(a.c, b.c, 1e-4)
            assertEquals("$label 两段圆弧半径（曲率）相同", a.r, b.r, 1e-6)
            assertEquals(label, r, a.r, 1e-4)
            assertTrue("$label 两段圆弧同向", a.sweepDeg > 0 && b.sweepDeg > 0)
            assertEquals("$label 每段圆弧扫过 90° − 45° × ξ", 90.0 - 45.0 * xi, a.sweepDeg, 1e-3)
            val joint = a.point(1.0)
            assertPt(joint, b.point(0.0), 1e-4)
            val mid = if (horizontal) listOf(Pt(0.0, h / 2.0), Pt(w.toDouble(), h / 2.0)) else listOf(Pt(w / 2.0, 0.0), Pt(w / 2.0, h.toDouble()))
            assertTrue("$label 圆弧应在短边中点相接：$joint", mid.any { (it - joint).length() < 1e-3 })
        }
    }

    /** 每段贝塞尔一头接直边、一头接圆弧：接直边处曲率 0，接圆弧处曲率 × r = 1，中间不超过 1.35 / r、不反弯。 */
    private fun assertCurvatureRamps(segs: List<Segment>, label: String) {
        for (i in segs.indices) {
            val c = segs[i] as? Cubic ?: continue
            val before = segs[(i - 1 + segs.size) % segs.size]
            val after = segs[(i + 1) % segs.size]
            val (edgeT, arcT, arc) = when {
                before is Line && after is Arc -> Triple(0.0, 1.0, after)
                before is Arc && after is Line -> Triple(1.0, 0.0, before)
                else -> error("$label 第 $i 段贝塞尔两边是 $before / $after")
            }
            assertEquals("$label 接直边处曲率", 0.0, c.curvature(edgeT), 1e-9)
            assertEquals("$label 接圆弧处曲率 × r", 1.0, c.curvature(arcT) * arc.r, 1e-3)
            val ks = (0..100).map { c.curvature(it / 100.0) * arc.r }
            assertTrue("$label 曲率 × r 最大 ${ks.max()}", ks.max() < 1.35)
            assertTrue("$label 曲率 × r 最小 ${ks.min()}", ks.min() > -1e-9)
        }
    }

    /** 各段接点处切线连续；直角（两段直边直接相接）除外。 */
    private fun assertTangentContinuous(segs: List<Segment>, label: String) {
        for (i in segs.indices) {
            val a = segs[i]
            val b = segs[(i + 1) % segs.size]
            if (a is Line && b is Line) continue
            val turn = angleBetween(a.tangent(1.0), b.tangent(0.0))
            assertTrue("$label 第 $i 段和下一段的切线差 $turn rad", turn < 1e-4)
        }
    }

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
