package dev.toolbox.ui.components

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DeferredAnimationTest {
    @Test
    fun stableContentNeedsNoAnimator() {
        val fade = DeferredAnimation(1f)
        repeat(500) { assertNull(fade.forChange(false)) }
        assertEquals(1f, fade.forChange(true)!!.value, 0f)
    }

    @Test
    fun reversalReusesTheInterruptedProgress() = runBlocking {
        for (start in listOf(0f, 1f)) {
            val fade = DeferredAnimation(start)
            val alpha = requireNotNull(fade.forChange(true))
            assertEquals(start, alpha.value, 0f)
            alpha.snapTo(.375f)
            assertSame(alpha, fade.forChange(false))
            assertEquals(.375f, fade.forChange(true)!!.value, 0f)
            alpha.snapTo(1f - start)
            assertSame(alpha, fade.forChange(false))
            assertEquals(1f - start, fade.forChange(true)!!.value, 0f)
        }
    }
}
