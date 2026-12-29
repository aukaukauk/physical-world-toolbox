package dev.toolbox.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class SidesSpringTest {
    private val card = Rect(40f, 1300f, 540f, 1600f)
    private val screen = Rect(0f, 0f, 1120f, 2436f)

    private fun run(spec: FiniteAnimationSpec<Rect>, from: Rect, to: Rect) =
        TargetBasedAnimation(spec, Rect.VectorConverter, from, to)

    private fun progress(from: Float, to: Float, now: Float) = (now - from) / (to - from)

    @Test
    fun `opening starts on the card, widens first and never leaves the screen`() {
        val a = run(PageMotion.ContainerOpen, card, screen)
        assertEquals(card, a.getValueFromNanos(0))
        for (ms in 20..a.durationNanos.div(1_000_000).toInt() step 10) {
            val r = a.getValueFromNanos(ms * 1_000_000L)
            assertTrue("$ms", progress(card.right, screen.right, r.right) >= progress(card.top, screen.top, r.top) - 1e-3f)
            assertTrue("$ms $r", r.left >= -0.5f && r.top >= -0.5f && r.right <= 1120.5f && r.bottom <= 2436.5f)
        }
        assertEquals(screen, a.getValueFromNanos(a.durationNanos))
    }

    @Test
    fun `both directions settle within half a second or so`() {
        assertTrue(run(PageMotion.ContainerOpen, card, screen).durationNanos < 500_000_000L)
        // 收回的最后几个像素走得慢，看着早就停了
        assertTrue(run(PageMotion.ContainerClose, screen, card).durationNanos < 560_000_000L)
    }

    @Test
    fun `closing shrinks by the same share at every step and only slows down`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        fun at(ms: Int) = a.getValueFromNanos(ms * 1_000_000L)
        assertEquals(screen, at(0))
        // 每 16 毫秒缩掉几成：一开始就快，过了最快的那一下一路变慢
        val shares = (0..400 step 16).map { ln(at(it).height / at(it + 16).height) }
        val fastest = shares.indices.maxBy { shares[it] }
        assertTrue("$shares", fastest in 1..4 && shares[0] > shares[fastest] * 0.6f)
        assertTrue("$shares", shares.drop(fastest).zipWithNext().all { (x, y) -> y <= x + 1e-4f })
        // 不越过卡片，三分之一秒时只差一点点
        for (ms in 0..600 step 4) {
            val r = at(ms)
            assertTrue("$ms $r", r.left <= card.left + 0.01f && r.right >= card.right - 0.01f && r.top <= card.top + 0.01f && r.bottom >= card.bottom - 0.01f)
        }
        assertTrue(at(350).height < card.height * 1.05f)
        assertEquals(card, a.getValueFromNanos(a.durationNanos))
    }

    @Test
    fun `width and height keep pace, and a full width card closes too`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        val half = a.getValueFromNanos(90_000_000L)
        val x = ln(screen.width / half.width) / ln(screen.width / card.width)
        val y = ln(screen.height / half.height) / ln(screen.height / card.height)
        assertEquals(x, y, 1e-3f)
        val row = Rect(0f, 800f, 1120f, 1000f)
        val b = run(PageMotion.ContainerClose, screen, row)
        for (ms in 0..500 step 10) assertEquals(1120f, b.getValueFromNanos(ms * 1_000_000L).width, 0.01f)
        assertEquals(row, b.getValueFromNanos(b.durationNanos))
    }

    @Test
    fun `reported speed matches the movement`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        for (ms in listOf(5L, 40L, 120L, 300L)) {
            val step = 100_000L
            val moved = (a.getValueFromNanos(ms * 1_000_000 + step).top - a.getValueFromNanos(ms * 1_000_000 - step).top) / (2 * step / 1e9f)
            assertEquals(moved, a.getVelocityVectorFromNanos(ms * 1_000_000).v2, 60f)
        }
    }

    @Test
    fun `the hand-over of the content follows the frame`() {
        val cover = CloseCurve.window(0.15f, 0.6f)
        val reveal = CloseCurve.window(0.62f, 0.88f)
        for (w in listOf(cover, reveal)) {
            assertEquals(0f, w.transform(0f), 0f)
            assertEquals(1f, w.transform(1f), 0f)
        }
        // 底色没盖满以前页面不淡出，不然会露出还没画的卡片
        for (i in 0..100) if (reveal.transform(i / 100f) > 0f) assertEquals(1f, cover.transform(i / 100f), 0f)
    }

    @Test
    fun `an interrupted opening keeps its speed`() {
        val a = run(PageMotion.ContainerOpen, card, screen)
        val at = 80_000_000L
        val back = TargetBasedAnimation(PageMotion.ContainerClose, Rect.VectorConverter, a.getValueFromNanos(at), card, a.getVelocityVectorFromNanos(at))
        // 刚掉头的一瞬间还在往外走，不会原地急停
        assertTrue(back.getValueFromNanos(5_000_000L).right > a.getValueFromNanos(at).right)
    }
}
