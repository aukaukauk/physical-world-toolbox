package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepRiseTimingTest {

    @Test
    fun `走完时每一块都到位`() {
        for (count in 1..8) {
            val total = StepRiseTiming.total(count).toFloat()
            for (i in 0 until count) assertEquals(1f, StepRiseTiming.share(total, i), 0f)
        }
    }

    @Test
    fun `旧内容退掉之前新的不出现`() {
        assertEquals(0f, StepRiseTiming.share(80f, 0), 0f)
    }

    @Test
    fun `后一块不比前一块快`() {
        for (t in 0..600 step 20) {
            assertTrue(StepRiseTiming.share(t.toFloat(), 1) <= StepRiseTiming.share(t.toFloat(), 0))
        }
    }
}
