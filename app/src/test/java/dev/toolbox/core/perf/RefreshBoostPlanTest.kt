package dev.toolbox.core.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshBoostPlanTest {
    private val plan = RefreshBoostPlan()
    private val linger = RefreshBoostPlan.LINGER_MILLIS

    @Test
    fun `without a camera nothing is asked for`() {
        plan.touch(1_000)
        assertFalse(plan.next(1_000))
        plan.motions(1, 1_010)
        assertFalse(plan.next(1_010))
    }

    @Test
    fun `just watching the preview leaves the rate to the system`() {
        plan.camera = true
        assertFalse(plan.next(5_000))
    }

    @Test
    fun `a touch raises the rate and it is given back a while after`() {
        plan.camera = true
        plan.touch(1_000)
        assertTrue(plan.next(1_000))
        assertEquals(1_000 + linger, plan.until(1_000))
        assertTrue(plan.next(1_000 + linger - 1))
        assertFalse(plan.next(1_000 + linger))
        // 再碰一下重新算
        plan.touch(9_000)
        assertTrue(plan.next(9_000))
    }

    @Test
    fun `a page in motion holds the rate until it has landed`() {
        plan.camera = true
        plan.motions(2, 1_000)
        assertTrue(plan.next(1_000 + linger * 3))
        assertNull(plan.until(1_000 + linger * 3))
        plan.motions(1, 6_000)
        assertTrue(plan.next(6_000 + linger * 3))
        plan.motions(0, 12_000)
        assertTrue(plan.next(12_000 + linger - 1))
        assertFalse(plan.next(12_000 + linger))
    }

    @Test
    fun `closing the camera half way does not change the rate under a running motion`() {
        plan.camera = true
        plan.motions(1, 1_000)
        assertTrue(plan.next(1_000))
        plan.camera = false
        assertTrue(plan.next(1_200))
        plan.motions(0, 1_500)
        assertTrue(plan.next(1_600))
        assertFalse(plan.next(1_500 + linger))
        // 还回去以后，没有相机就不再要
        plan.motions(1, 5_000)
        assertFalse(plan.next(5_000))
    }
}
