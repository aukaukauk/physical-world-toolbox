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

    // ── 没有平滑余地时和普通圆角一样 ──

    @Test
    fun `capsule falls back to the plain rounded outline`() {
        val o = outline(SmoothCornerShape(30.dp), 200f, 60f)
        assertTrue(o is Outline.Rounded)
        assertEquals(RoundRect(0f, 0f, 200f, 60f, 30f, 30f), (o as Outline.Rounded).roundRect)
        // 和 RoundedCornerShape 给的完全一样
        assertEquals(o.roundRect, (outline(RoundedCornerShape(30.dp), 200f, 60f) as Outline.Rounded).roundRect)
    }

    @Test
    fun `half percent is a circle`() {
        val o = outline(SmoothCornerShape(50), 80f, 80f)
        assertEquals(RoundRect(0f, 0f, 80f, 80f, 40f, 40f), (o as Outline.Rounded).roundRect)
    }

    @Test
    fun `radius larger than the short side is clamped to a capsule`() {
        val o = outline(SmoothCornerShape(100.dp), 200f, 60f)
        assertEquals(RoundRect(0f, 0f, 200f, 60f, 30f, 30f), (o as Outline.Rounded).roundRect)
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
        // 胶囊端、直角、平滑度 0：不要
        assertFalse(needs(200f, 60f, 30f, 30f, 30f, 30f))
        assertFalse(needs(100f, 100f, 50f, 0f, 0f, 50f))
        assertFalse(needs(300f, 120f, 22f, 22f, 22f, 22f, smoothing = 0f))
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
        // 胶囊没有平滑余地，保持 CircleShape
        assertSame(CircleShape, s.pill)
    }
}
