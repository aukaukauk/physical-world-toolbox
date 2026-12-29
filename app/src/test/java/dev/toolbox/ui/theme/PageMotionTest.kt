package dev.toolbox.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class PageMotionTest {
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
        assertTrue(run(PageMotion.ContainerClose, screen, card).durationNanos < 520_000_000L)
    }

    @Test
    fun `closing starts from rest, then shrinks by share and only slows down`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        fun at(ms: Int) = a.getValueFromNanos(ms * 1_000_000L)
        assertEquals(screen, at(0))
        // 第一帧只动一点，不会一下矮掉一大截
        assertTrue("${at(16)}", at(16).height in screen.height * 0.94f..screen.height * 0.99f)
        // 每 16 毫秒缩掉几成：很快到最快，过了最快的那一下一路变慢
        val shares = (0..400 step 16).map { ln(at(it).height / at(it + 16).height) }
        val fastest = shares.indices.maxBy { shares[it] }
        assertTrue("$shares", fastest in 3..9)
        assertTrue("$shares", shares.drop(fastest).zipWithNext().all { (x, y) -> y <= x + 1e-4f })
        // 不越过卡片，半秒时只差一点点
        for (ms in 0..600 step 4) {
            val r = at(ms)
            assertTrue("$ms $r", r.left <= card.left + 0.01f && r.right >= card.right - 0.01f && r.top <= card.top + 0.01f && r.bottom >= card.bottom - 0.01f)
        }
        assertTrue(at(200).height > card.height * 1.5f && at(500).height < card.height * 1.05f)
        assertEquals(card, a.getValueFromNanos(a.durationNanos))
    }

    @Test
    fun `width and height keep pace, and a full width card closes too`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        val half = a.getValueFromNanos(90_000_000L)
        val x = progress(screen.width, card.width, half.width)
        val y = progress(screen.height, card.height, half.height)
        assertEquals(x, y, 1e-3f)
        val row = Rect(0f, 800f, 1120f, 1000f)
        val b = run(PageMotion.ContainerClose, screen, row)
        for (ms in 0..500 step 10) assertEquals(1120f, b.getValueFromNanos(ms * 1_000_000L).width, 0.01f)
        assertEquals(row, b.getValueFromNanos(b.durationNanos))
    }

    @Test
    fun `the hand-over of the content follows the frame`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        val hand = CloseHandOver(start = 0f, startCover = 0f)
        var cover = 0f
        var left = 1f
        for (ms in 0..600 step 8) {
            val done = closeDone(screen.height, card.height, a.getValueFromNanos(ms * 1_000_000L).height)
            assertTrue("$ms", hand.cover(done) >= cover && hand.left(done) <= left)
            cover = hand.cover(done)
            left = hand.left(done)
            // 底色没盖满以前不淡出，不然会露出还没画的卡片
            if (left < 1f) assertEquals("$ms", 1f, cover, 0f)
        }
        assertEquals(1f, cover, 0f)
        assertEquals(0f, left, 0f)
    }

    @Test
    fun `turning back half way starts from what is on screen`() {
        val hand = CloseHandOver(start = 0.5f, startCover = 0.3f)
        assertEquals(0.3f, hand.cover(0.5f), 0f)
        assertEquals(1f, hand.left(0.5f), 0f)
        // 刚掉头时框还会再往外走一点，不往回退
        assertEquals(0.3f, hand.cover(0.4f), 0f)
        // 盖满必须是整 1，差一个浮点误差就永远等不到淡出
        for (i in 0..20) assertEquals(1f, CloseHandOver(0.3f, i / 21f).cover(0.9f), 0f)
        assertEquals(1f, hand.cover(1f), 0f)
        assertEquals(0f, hand.left(1f), 0f)
    }

    @Test
    fun `reported speed matches the movement`() {
        // 中途返回时弹簧从这个速度接着走，报错了会一顿
        val a = run(PageMotion.ContainerOpen, card, screen)
        for (ms in listOf(20L, 60L, 120L, 300L)) {
            // 弹簧按整毫秒取值，步子不能比一毫秒小
            val step = 1_000_000L
            val moved = (a.getValueFromNanos(ms * step + step).top - a.getValueFromNanos(ms * step - step).top) / (2 * step / 1e9f)
            assertEquals(moved, a.getVelocityVectorFromNanos(ms * step).v2, 60f)
        }
    }

    @Test
    fun `closing is a plain spring, so an interrupted opening keeps its speed on the way back`() {
        // 转场被打断时只认自带的弹簧，别的曲线会被换成很硬的默认弹簧
        assertTrue((PageMotion.ContainerClose as Any) is SpringSpec<*>)
        assertTrue((PageMotion.Unveil as Any) is SpringSpec<*>)
    }

    @Test
    fun `the cover follows the frame down and never comes back`() {
        val opening = mutableFloatStateOf(1f)
        val fadeIn = mutableFloatStateOf(0.4f)
        var closing = false
        val cover = PageCover(opening, fadeIn, { closing }) { closeDone(2436f, 300f, it) }
        assertEquals(1f, cover.value, 0f)
        assertEquals(0.4f, cover.pageAlpha, 0f)
        opening.floatValue = 0f
        fadeIn.floatValue = 1f
        cover.height = 2436f
        assertEquals(0f, cover.value, 0f)
        assertEquals(1f, cover.pageAlpha, 0f)
        closing = true
        fadeIn.floatValue = 0f
        assertEquals(0f, cover.value, 0f)
        assertEquals(1f, cover.pageAlpha, 0f)
        cover.height = 300f
        assertEquals(1f, cover.value, 0f)
        assertEquals(0f, cover.fading!!, 0f)
        // 转场结束的那一帧页面又按整屏量了一次，不能当成还没开始收
        cover.height = 2436f
        assertEquals(1f, cover.value, 0f)
        assertEquals(0f, cover.fading!!, 0f)
        closing = false
        assertEquals(0f, cover.value, 0f)
        assertNull(cover.fading)
    }

    @Test
    fun `how far the frame has come needs a known card`() {
        assertEquals(0f, closeDone(2436f, 0f, 1200f), 0f)
        assertEquals(0f, closeDone(2436f, 300f, 0f), 0f)
        assertEquals(0f, closeDone(2436f, 300f, 2436f), 0f)
        assertEquals(1f, closeDone(2436f, 300f, 300f), 1e-6f)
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
