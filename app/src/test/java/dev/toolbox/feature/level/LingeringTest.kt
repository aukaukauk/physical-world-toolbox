package dev.toolbox.feature.level

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LingeringTest {

    private val second = 1_000_000_000L

    @Test
    fun `a reading in use always goes through`() {
        val flat = Lingering<Int>()
        for (i in 0..5) assertEquals(i, flat.update(i, needed = true, nanos = i * second))
        assertNull(flat.update(null, needed = true, nanos = 6 * second))
    }

    @Test
    fun `a reading no longer in use follows while it fades out, then stays`() {
        val upright = Lingering<Int>()
        upright.update(1, needed = true, nanos = 10 * second)
        assertEquals(2, upright.update(2, needed = false, nanos = 10 * second + second / 2))
        assertEquals(2, upright.update(3, needed = false, nanos = 12 * second))
        assertEquals(2, upright.update(4, needed = false, nanos = 60 * second))
        // 又用得到了，马上跟上
        assertEquals(5, upright.update(5, needed = true, nanos = 61 * second))
    }

    @Test
    fun `a reading not needed yet keeps its first value`() {
        val upright = Lingering<Int>()
        assertNull(upright.update(null, needed = false, nanos = second))
        assertEquals(7, upright.update(7, needed = false, nanos = 2 * second))
        assertEquals(7, upright.update(8, needed = false, nanos = 3 * second))
        assertNull(upright.update(null, needed = false, nanos = 4 * second))
    }
}
