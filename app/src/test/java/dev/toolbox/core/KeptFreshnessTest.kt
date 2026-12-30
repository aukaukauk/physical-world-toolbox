package dev.toolbox.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptFreshnessTest {
    private val kept = KeptFreshness { at, now -> now - at < 5 }

    @Test
    fun `a reading that was fresh on leaving counts again from the return`() {
        assertTrue(kept.check(at = 10, now = 12))
        kept.resume(now = 100)
        assertTrue(kept.check(at = 10, now = 104))
        assertFalse(kept.check(at = 10, now = 105))
        assertTrue(kept.check(at = 104, now = 108))
    }

    @Test
    fun `a reading that was already old stays old`() {
        assertFalse(kept.check(at = 10, now = 20))
        kept.resume(now = 100)
        assertFalse(kept.check(at = 10, now = 100))
        assertTrue(kept.check(at = 101, now = 102))
    }

    @Test
    fun `an old reading handed over on the first visit is not fresh`() {
        kept.resume(now = 100)
        assertFalse(kept.check(at = 10, now = 100))
    }
}
