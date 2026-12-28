package dev.toolbox.ui.theme

import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidesSpringTest {
    private val card = Rect(40f, 1300f, 540f, 1600f)
    private val screen = Rect(0f, 0f, 1120f, 2436f)

    private fun run(spec: SidesSpring, from: Rect, to: Rect) =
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
    fun `both directions settle within half a second`() {
        assertTrue(run(PageMotion.ContainerOpen, card, screen).durationNanos < 500_000_000L)
        assertTrue(run(PageMotion.ContainerClose, screen, card).durationNanos < 500_000_000L)
    }

    @Test
    fun `closing folds the height first and overshoots only slightly`() {
        val a = run(PageMotion.ContainerClose, screen, card)
        val half = a.getValueFromNanos(100_000_000L)
        assertTrue(progress(screen.top, card.top, half.top) > progress(screen.right, card.right, half.right))
        val peak = (0..500 step 5).maxOf { progress(screen.top, card.top, a.getValueFromNanos(it * 1_000_000L).top) }
        assertTrue("$peak", peak in 1f..1.02f)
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
