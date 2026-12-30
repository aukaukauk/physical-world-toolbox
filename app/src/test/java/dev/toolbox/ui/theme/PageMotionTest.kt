package dev.toolbox.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class PageMotionTest {
    private val card = Rect(40f, 1300f, 540f, 1600f)
    private val screen = Rect(0f, 0f, 1120f, 2436f)

    private fun run(spec: FiniteAnimationSpec<Rect>, from: Rect, to: Rect) =
        TargetBasedAnimation(spec, FrameVector, from, to)

    private fun near(expected: Rect, actual: Rect, by: Float = 0.01f) {
        assertEquals(expected.left, actual.left, by)
        assertEquals(expected.top, actual.top, by)
        assertEquals(expected.right, actual.right, by)
        assertEquals(expected.bottom, actual.bottom, by)
    }

    @Test
    fun `return and takeover use velocity at last scaled frame`() {
        for (scale in listOf(0.5f, 1f, 2f)) for (takeOver in listOf(false, true)) {
            val original = RectMotion(card)
            original.step(0L, PageMotion.ContainerOpen, scale) { screen }
            val played = original.step(73_000_000L, PageMotion.ContainerOpen, scale) { screen }
            val target = if (takeOver) RectMotion(Rect.Zero).also { it.takeOver(original) } else original
            if (!takeOver) target.redirect()
            val expected = run(PageMotion.ContainerOpen, card, screen)
            val back = TargetBasedAnimation(
                PageMotion.ContainerClose, FrameVector, expected.getValueFromNanos(played), card,
                expected.getVelocityVectorFromNanos(played),
            )
            for (delta in 9..240 step 9) {
                val elapsed = target.step(73_000_000L + delta * 1_000_000L, PageMotion.ContainerClose, scale) { card }
                assertEquals(if (elapsed < 0) card else back.getValueFromNanos(elapsed), target.value)
                if (elapsed < 0) break
            }
        }
    }

    private fun progress(from: Float, to: Float, now: Float) = (now - from) / (to - from)

    @Test
    fun `opening is quick at first, eases in softly and never leaves the screen`() {
        for (from in listOf(card, Rect(40f, 200f, 1080f, 420f), Rect(620f, 2100f, 1080f, 2400f))) {
            val a = run(PageMotion.ContainerOpen, from, screen)
            fun at(ms: Int) = a.getValueFromNanos(ms * 1_000_000L)
            near(from, at(0))
            for (ms in 0..a.durationNanos.div(1_000_000).toInt() step 4) {
                val r = at(ms)
                assertTrue("$ms $r", r.left >= -1f && r.top >= -1f && r.right <= 1121f && r.bottom <= 2437f)
            }
            assertEquals(screen, a.getValueFromNanos(a.durationNanos))
        }
        // 照着量到的系统动画：80 毫秒一半，200 毫秒九成，400 毫秒差不多到头
        val a = run(PageMotion.ContainerOpen, card, screen)
        fun wide(ms: Int) = progress(card.width, screen.width, a.getValueFromNanos(ms * 1_000_000L).width)
        assertEquals(0.5f, wide(77), 0.03f)
        assertEquals(0.9f, wide(204), 0.02f)
        assertEquals(0.99f, wide(394), 0.01f)
    }

    @Test
    fun `both directions settle within two thirds of a second`() {
        // 最后几个像素走得慢，看着早就停了
        assertTrue(run(PageMotion.ContainerOpen, card, screen).durationNanos < 670_000_000L)
        assertTrue(run(PageMotion.ContainerClose, screen, card).durationNanos < 670_000_000L)
    }

    @Test
    fun `closing turns into the card's shape first, then flies home`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        fun at(ms: Int) = a.getValueFromNanos(ms * 1_000_000L)
        fun shape(r: Rect) = progress(screen.height / screen.width, card.height / card.width, r.height / r.width)
        fun place(r: Rect) = progress(screen.center.y, card.center.y, r.center.y)
        near(screen, at(0))
        // 第一帧只动一点，不会一下矮掉一大截
        assertTrue("${at(16)}", at(16).height in screen.height * 0.9f..screen.height * 0.99f)
        for (ms in 40..200 step 8) assertTrue("$ms", shape(at(ms)) > place(at(ms)) + 0.05f)
        assertEquals(0.5f, shape(at(89)), 0.03f)
        assertEquals(0.5f, place(at(115)), 0.03f)
        // 落位冲过头一点点就回来
        val past = (0..600 step 4).maxOf { place(at(it)) }
        assertTrue("$past", past in 1.004f..1.015f)
        near(card, at(500), 6f)
        assertEquals(card, a.getValueFromNanos(a.durationNanos))
    }

    @Test
    fun `a full width card closes without getting narrower than itself`() {
        val row = Rect(0f, 800f, 1120f, 1000f)
        val b = run(PageMotion.ContainerClose, screen, row)
        for (ms in 0..500 step 10) assertEquals(1120f, b.getValueFromNanos(ms * 1_000_000L).width, 0.01f)
        assertEquals(row, b.getValueFromNanos(b.durationNanos))
    }

    @Test
    fun `sliding moves the whole screen without changing its size`() {
        val a = run(PageMotion.SlideFrame, screen.translate(1120f, 0f), screen)
        for (ms in 0..400 step 8) {
            val r = a.getValueFromNanos(ms * 1_000_000L)
            assertEquals(1120f, r.width, 0.01f)
            assertEquals(2436f, r.height, 0.01f)
            assertEquals(0f, r.top, 0.01f)
        }
        assertEquals(screen, a.getValueFromNanos(a.durationNanos))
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
            val moved = (a.getValueFromNanos(ms * step + step).center.y - a.getValueFromNanos(ms * step - step).center.y) / (2 * step / 1e9f)
            assertEquals(moved, a.getVelocityVectorFromNanos(ms * step).v2, 60f)
        }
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
        val back = TargetBasedAnimation(PageMotion.ContainerClose, FrameVector, a.getValueFromNanos(at), card, a.getVelocityVectorFromNanos(at))
        // 刚掉头的一瞬间还在往外走，不会原地急停
        assertTrue(back.getValueFromNanos(5_000_000L).right > a.getValueFromNanos(at).right)
    }
}
