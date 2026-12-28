package dev.toolbox.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRateTest {
    @Test
    fun `the fastest range that also keeps its rate in the dark wins`() {
        assertEquals(60..60, pickFrameRate(listOf(12..30, 30..30, 12..60, 60..60), 60))
        assertEquals(30..30, pickFrameRate(listOf(7..30, 15..30, 30..30), 60))
        assertEquals(15..60, pickFrameRate(listOf(30..30, 15..60, 60..120), 60))
    }

    @Test
    fun `nothing suitable leaves it to the camera`() {
        assertNull(pickFrameRate(emptyList(), 60))
        assertNull(pickFrameRate(listOf(120..120), 60))
    }
}
