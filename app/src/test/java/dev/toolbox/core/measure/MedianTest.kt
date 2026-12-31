package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MedianTest {
    @Test
    fun `median of even and odd counts`() {
        assertNull(median(emptyList<Double>()))
        assertEquals(2.0, median(listOf(3.0, 1.0, 2.0))!!, 0.0)
        assertEquals(2.5, median(listOf(10.0, 1.0, 3.0, 2.0))!!, 0.0)
        assertNull(median(emptyList<Long>()))
        assertEquals(140L, median(listOf(160L, 120L, 140L)))
        assertEquals(130L, median(listOf(120L, 141L)))
    }
}
