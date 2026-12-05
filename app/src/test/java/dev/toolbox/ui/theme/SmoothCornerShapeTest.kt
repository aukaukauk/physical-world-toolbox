package dev.toolbox.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SmoothCornerShape] 本身：什么时候退回普通圆角（不建路径）、RTL、相等和 copy。
 * 需要路径的轮廓（Outline.Generic）在 JVM 上建不出来，几何本身在 [SmoothCornerGeometryTest] 里测。
 */
class SmoothCornerShapeTest {

    private val density = Density(1f)

    private fun outline(shape: Shape, w: Float, h: Float, layoutDirection: LayoutDirection = LayoutDirection.Ltr): Outline =
        shape.createOutline(Size(w, h), layoutDirection, density)

    // ── 胶囊：两端是平滑端头 ──

    @Test
    fun `a capsule has smooth ends and needs a path`() {
        // 200 × 60、半径 30：竖直方向没有余地（0），水平方向 0.6，要建路径，不再退回普通胶囊
        val corners = cornerLayout(Size(200f, 60f), 30f, 30f, 30f, 30f, LayoutDirection.Ltr)
        assertTrue(needsSmoothPath(corners, DefaultCornerSmoothing))
        assertEquals(0f, effectiveCornerSmoothing(30f, DefaultCornerSmoothing, 30f), 0f)
        assertEquals(DefaultCornerSmoothing, effectiveCornerSmoothing(30f, DefaultCornerSmoothing, 100f), 0f)
        // 竖着的胶囊一样
        assertTrue(needsSmoothPath(cornerLayout(Size(60f, 200f), 30f, 30f, 30f, 30f, LayoutDirection.Ltr), DefaultCornerSmoothing))
        // 平滑度 0 的胶囊仍是普通胶囊
        val plain = outline(SmoothCornerShape(30.dp, smoothing = 0f), 200f, 60f)
        assertEquals(RoundRect(0f, 0f, 200f, 60f, 30f, 30f), (plain as Outline.Rounded).roundRect)
    }

    // ── 没有平滑余地时和普通圆角一样 ──

    @Test
    fun `half percent is a circle`() {
        val o = outline(SmoothCornerShape(50), 80f, 80f)
        assertEquals(RoundRect(0f, 0f, 80f, 80f, 40f, 40f), (o as Outline.Rounded).roundRect)
    }

    @Test
    fun `radius larger than the short side is clamped to a smooth capsule`() {
        // 半径截到半高 30 以后和半径 30 一样：竖直方向是胶囊端，水平方向照常平滑，要路径（几何见 SmoothCornerGeometryTest）
        val corners = cornerLayout(Size(200f, 60f), 100f, 100f, 100f, 100f, LayoutDirection.Ltr)
        assertTrue(needsSmoothPath(corners, DefaultCornerSmoothing))
        // 两个方向都放不下（正方形）时才是正圆
        val circle = outline(SmoothCornerShape(100.dp), 60f, 60f)
        assertEquals(RoundRect(0f, 0f, 60f, 60f, 30f, 30f), (circle as Outline.Rounded).roundRect)
    }

    @Test
    fun `a capsule whose height was rounded to whole pixels snaps only its short side`() {
        // 布局尺寸取整到整像素，dp 换算出的半径不取整：高 60 dp 在 2.625 倍屏上是 158 px，半径 30 dp 是 78.75 px，
        // 比半高少 0.25 px。这时竖直方向按胶囊端算（不平滑），水平方向仍是 0.6，主按钮还是平滑胶囊
        val capsules = listOf(
            Triple(Density(2.625f), Size(400f, 158f), 30.dp),
            Triple(Density(2.8125f), Size(400f, 169f), 30.dp),
        )
        for ((d, size, radius) in capsules) {
            val label = "${d.density} 倍屏 ${size.width}×${size.height} 圆角 $radius"
            val r = with(d) { radius.toPx() }
            assertEquals("$label 竖直方向", 0f, effectiveCornerSmoothing(r, DefaultCornerSmoothing, size.height / 2f), 0f)
            assertEquals("$label 水平方向", DefaultCornerSmoothing, effectiveCornerSmoothing(r, DefaultCornerSmoothing, size.width / 2f), 0f)
            assertTrue("$label 要路径", needsSmoothPath(cornerLayout(size, r, r, r, r, LayoutDirection.Ltr), DefaultCornerSmoothing))
        }
        // 录制圆点（14 dp 见方、7 dp）在 2.625 倍屏上是 37 px 见方、半径 18.375 px：两个方向都按胶囊端算，仍是正圆
        val d = Density(2.625f)
        val size = Size(37f, 37f)
        val r = with(d) { 7.dp.toPx() }
        assertFalse(needsSmoothPath(cornerLayout(size, r, r, r, r, LayoutDirection.Ltr), DefaultCornerSmoothing))
        val o = SmoothCornerShape(7.dp).createOutline(size, LayoutDirection.Ltr, d)
        assertTrue("应是 Outline.Rounded，实际 $o", o is Outline.Rounded)
        // 和 RoundedCornerShape 给的完全一样
        val plain = RoundedCornerShape(7.dp).createOutline(size, LayoutDirection.Ltr, d) as Outline.Rounded
        assertEquals(plain.roundRect, (o as Outline.Rounded).roundRect)
    }

    @Test
    fun `a circle stays a circle`() {
        // 主题的胶囊用在正方形上就是正圆，和 CircleShape 给的完全一样；CircleShape 本身不受影响
        for ((d, side) in listOf(Density(1f) to 48f, Density(2.625f) to 37f, Density(3f) to 144f)) {
            val size = Size(side, side)
            val pill = SmoothCapsuleShape.createOutline(size, LayoutDirection.Ltr, d)
            assertTrue("$side px 见方应是 Outline.Rounded，实际 $pill", pill is Outline.Rounded)
            val circle = CircleShape.createOutline(size, LayoutDirection.Ltr, d) as Outline.Rounded
            assertEquals(RoundRect(0f, 0f, side, side, side / 2f, side / 2f), circle.roundRect)
            assertEquals(circle.roundRect, (pill as Outline.Rounded).roundRect)
        }
        // 宽高只差不到半个像素（取整）也还是圆
        assertFalse(needsSmoothPath(cornerLayout(Size(48.4f, 48f), 24f, 24f, 24f, 24f, LayoutDirection.Ltr), DefaultCornerSmoothing))
    }

    @Test
    fun `zero smoothing is the plain rounded outline`() {
        val o = outline(SmoothCornerShape(20.dp, smoothing = 0f), 200f, 100f)
        assertEquals(RoundRect(0f, 0f, 200f, 100f, 20f, 20f), (o as Outline.Rounded).roundRect)
    }

    @Test
    fun `no corners is a rectangle`() {
        val o = outline(SmoothCornerShape(0.dp), 200f, 100f)
        assertEquals(Rect(0f, 0f, 200f, 100f), (o as Outline.Rectangle).rect)
    }

    @Test
    fun `only shapes with room to smooth need a path`() {
        fun needs(w: Float, h: Float, tl: Float, tr: Float, br: Float, bl: Float, smoothing: Float = DefaultCornerSmoothing) =
            needsSmoothPath(cornerLayout(Size(w, h), tl, tr, br, bl, LayoutDirection.Ltr), smoothing)
        // 卡片：22 的角在 300 × 120 上，过渡段 35.2 放得下
        assertTrue(needs(300f, 120f, 22f, 22f, 22f, 22f))
        // 只有一个角能平滑也要路径
        assertTrue(needs(300f, 120f, 0f, 0f, 22f, 0f))
        // 放不下 1.6 倍，但半径本身比短边一半小：降低平滑度，仍要路径
        assertTrue(needs(200f, 60f, 20f, 20f, 20f, 20f))
        // 胶囊：短边方向没有余地，长边方向要平滑，要
        assertTrue(needs(200f, 60f, 30f, 30f, 30f, 30f))
        assertTrue(needs(60f, 200f, 30f, 30f, 30f, 30f))
        // 正圆、半圆端（两个方向都够到一半）、直角、平滑度 0：不要
        assertFalse(needs(100f, 100f, 50f, 50f, 50f, 50f))
        assertFalse(needs(100f, 100f, 50f, 0f, 0f, 50f))
        assertFalse(needs(300f, 120f, 22f, 22f, 22f, 22f, smoothing = 0f))
        assertFalse(needs(200f, 60f, 30f, 30f, 30f, 30f, smoothing = 0f))
        // 离胶囊端不到半个像素的只是那一侧不平滑，长边方向仍要路径；差半个像素以上两侧都平滑
        assertTrue(needs(400f, 158f, 78.75f, 78.75f, 78.75f, 78.75f))
        assertTrue(needs(400f, 158f, 78.4f, 78.4f, 78.4f, 78.4f))
        // 正方形上离半边不到半个像素：两个方向都按胶囊端算，不要
        assertFalse(needs(158f, 158f, 78.75f, 78.75f, 78.75f, 78.75f))
    }

    @Test
    fun `canvas radii match the shape's own conversion`() {
        val out = FloatArray(4)
        val d = Density(2f)
        // dp 换算，start / end 按布局方向落到左右
        val shape = SmoothCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomEnd = 30.dp, bottomStart = 5.dp)
        shapeCornerRadii(shape, Size(300f, 200f), LayoutDirection.Ltr, d, out)
        assertEquals(listOf(20f, 40f, 60f, 10f), out.toList())
        shapeCornerRadii(shape, Size(300f, 200f), LayoutDirection.Rtl, d, out)
        assertEquals(listOf(40f, 20f, 10f, 60f), out.toList())
        // 和 createOutline 第一步用的布局一致
        val rtl = cornerLayout(Size(300f, 200f), 20f, 40f, 60f, 10f, LayoutDirection.Rtl)
        assertEquals(
            listOf(rtl.topLeftCornerRadius.x, rtl.topRightCornerRadius.x, rtl.bottomRightCornerRadius.x, rtl.bottomLeftCornerRadius.x),
            out.toList(),
        )
        // 胶囊：短边的 50%
        shapeCornerRadii(SmoothCapsuleShape, Size(300f, 60f), LayoutDirection.Ltr, d, out)
        assertEquals(listOf(30f, 30f, 30f, 30f), out.toList())
        // 同一侧上下两个角加起来超过短边时按比例缩小（和 CornerBasedShape 一样）
        shapeCornerRadii(SmoothCornerShape(topStart = 60.dp, bottomStart = 40.dp), Size(300f, 100f), LayoutDirection.Ltr, Density(1f), out)
        assertEquals(listOf(60f, 0f, 0f, 40f), out.toList())
        shapeCornerRadii(SmoothCornerShape(topStart = 90.dp, bottomStart = 60.dp), Size(300f, 100f), LayoutDirection.Ltr, Density(1f), out)
        assertEquals(60f, out[0], 1e-4f)
        assertEquals(40f, out[3], 1e-4f)
    }

    // ── RTL ──

    @Test
    fun `right to left swaps start and end`() {
        val size = Size(200f, 100f)
        val ltr = cornerLayout(size, topStart = 10f, topEnd = 20f, bottomEnd = 30f, bottomStart = 40f, LayoutDirection.Ltr)
        assertEquals(CornerRadius(10f), ltr.topLeftCornerRadius)
        assertEquals(CornerRadius(20f), ltr.topRightCornerRadius)
        assertEquals(CornerRadius(30f), ltr.bottomRightCornerRadius)
        assertEquals(CornerRadius(40f), ltr.bottomLeftCornerRadius)
        val rtl = cornerLayout(size, topStart = 10f, topEnd = 20f, bottomEnd = 30f, bottomStart = 40f, LayoutDirection.Rtl)
        assertEquals(CornerRadius(20f), rtl.topLeftCornerRadius)
        assertEquals(CornerRadius(10f), rtl.topRightCornerRadius)
        assertEquals(CornerRadius(40f), rtl.bottomRightCornerRadius)
        assertEquals(CornerRadius(30f), rtl.bottomLeftCornerRadius)
        assertEquals(Rect(0f, 0f, 200f, 100f), Rect(rtl.left, rtl.top, rtl.right, rtl.bottom))
    }

    // ── 相等、copy ──

    @Test
    fun `equality covers corners and smoothing`() {
        assertEquals(SmoothCornerShape(12.dp), SmoothCornerShape(12.dp))
        assertEquals(SmoothCornerShape(12.dp).hashCode(), SmoothCornerShape(12.dp).hashCode())
        assertEquals(SmoothCornerShape(topEnd = 3.dp, bottomEnd = 3.dp), SmoothCornerShape(0.dp, 3.dp, 3.dp, 0.dp))
        assertNotEquals(SmoothCornerShape(12.dp), SmoothCornerShape(12.dp, smoothing = 0.3f))
        assertNotEquals(SmoothCornerShape(12.dp), SmoothCornerShape(14.dp))
        assertNotEquals(SmoothCornerShape(12.dp), SmoothCornerShape(topStart = 12.dp))
        // 普通圆角不是平滑圆角，即使半径一样
        assertNotEquals(RoundedCornerShape(12.dp), SmoothCornerShape(12.dp))
        assertNotEquals(SmoothCornerShape(12.dp), RoundedCornerShape(12.dp))
    }

    @Test
    fun `copy keeps the smoothing`() {
        val shape = SmoothCornerShape(12.dp, smoothing = 0.3f)
        val one = shape.copy(topStart = CornerSize(4.dp))
        assertEquals(SmoothCornerShape(4.dp, 12.dp, 12.dp, 12.dp, smoothing = 0.3f), one)
        val all: CornerBasedShape = shape.copy(all = CornerSize(8.dp))
        assertEquals(SmoothCornerShape(8.dp, smoothing = 0.3f), all)
        assertEquals(DefaultCornerSmoothing, SmoothCornerShape(12.dp).copy(bottomEnd = CornerSize(0.dp)).smoothing, 0f)
    }

    @Test
    fun `smoothing outside 0 to 1 is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { SmoothCornerShape(12.dp, smoothing = 1.5f) }
        assertThrows(IllegalArgumentException::class.java) { SmoothCornerShape(12.dp, smoothing = -0.1f) }
    }

    @Test
    fun `toString names the smoothing`() {
        assertTrue(SmoothCornerShape(12.dp).toString().contains("smoothing = 0.6"))
    }

    // ── 主题 ──

    @Test
    fun `theme shapes are smooth with the same radii as before`() {
        val s = DefaultShapes
        val expected = mapOf(
            "stage" to (s.stage to 44f),
            "panel" to (s.panel to 36f),
            "sheet" to (s.sheet to 32f),
            "tile" to (s.tile to 28f),
            "card" to (s.card to 22f),
            "row" to (s.row to 18f),
            "pillActive" to (s.pillActive to 20f),
            "dataPanel" to (s.dataPanel to 32f),
            "viewfinder" to (s.viewfinder to 26f),
            "swatch" to (s.swatch to 14f),
        )
        for ((name, pair) in expected) {
            val (shape, radius) = pair
            assertTrue("$name 应是平滑圆角", shape is SmoothCornerShape)
            assertEquals(name, SmoothCornerShape(radius.dp), shape)
        }
        // 胶囊是平滑胶囊：四个角都是短边的 50%，平滑度和别的圆角一样
        assertSame(SmoothCapsuleShape, s.pill)
        assertEquals(SmoothCornerShape(50), s.pill)
        assertEquals(DefaultCornerSmoothing, (s.pill as SmoothCornerShape).smoothing, 0f)
    }
}
