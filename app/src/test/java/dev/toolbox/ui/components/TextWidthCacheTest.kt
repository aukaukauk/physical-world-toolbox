package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class TextWidthCacheTest {

    @Test
    fun `text widths are measured once per string and the cache stays bounded`() {
        val cache = TextWidthCache(capacity = 3)
        var measured = 0
        val measure = { s: String -> measured++; s.length * 10 }
        assertEquals(50, cache.width("+0.21", measure))
        assertEquals(50, cache.width("+0.21", measure))
        assertEquals(1, measured)
        cache.width("a", measure)
        cache.width("bb", measure)
        assertEquals(3, measured)
        // 满了清空重来，量过的要重新量
        assertEquals(30, cache.width("ccc", measure))
        assertEquals(50, cache.width("+0.21", measure))
        assertEquals(5, measured)
    }
}
