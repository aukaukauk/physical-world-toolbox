package dev.toolbox.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRateTest {
    private val fast = listOf(12..30, 30..30, 12..60, 60..60)
    private val slow = listOf(7..30, 15..30, 30..30)

    @Test
    fun `the fastest range that also keeps its rate in the dark wins`() {
        assertEquals(60..60, pickFrameRate(fast, CameraPace.SMOOTH))
        assertEquals(30..30, pickFrameRate(slow, CameraPace.STEADY))
        assertEquals(15..60, pickFrameRate(listOf(30..30, 15..60, 60..120), CameraPace.STEADY))
    }

    @Test
    fun `readings without a picture may slow down in the dark`() {
        assertEquals(12..60, pickFrameRate(fast, CameraPace.ADAPTIVE))
    }

    @Test
    fun `a camera without 60 frames keeps its own exposure unless the rate must hold`() {
        assertNull(pickFrameRate(slow, CameraPace.SMOOTH))
        assertNull(pickFrameRate(slow, CameraPace.ADAPTIVE))
    }

    @Test
    fun `nothing suitable leaves it to the camera`() {
        assertNull(pickFrameRate(emptyList(), CameraPace.STEADY))
        assertNull(pickFrameRate(listOf(120..120), CameraPace.STEADY))
    }
}
