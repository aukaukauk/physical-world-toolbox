package dev.toolbox.core.ir

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IrPatternTest {
    @Test
    fun validationReportsAllApplicableIssues() {
        assertEquals(2, IrPattern(19_999, intArrayOf()).validate().size)
        assertEquals(2, IrPattern(60_001, intArrayOf(0, -1)).validate().size)
        assertTrue(IrPattern(38_000, intArrayOf(2_000_000)).validate().isNotEmpty())
        for (hz in listOf(20_000, 60_000)) {
            assertTrue(IrPattern(hz, intArrayOf(1_999_999)).validate().isEmpty())
        }
    }

    @Test
    fun totalsUseLongAndEqualityComparesDurations() {
        val pattern = IrPattern(38_000, intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(4_294_967_294L, pattern.totalMicros)
        assertTrue(pattern.validate().isNotEmpty())
        val same = pattern.copy(timingsMicros = pattern.timingsMicros.copyOf())
        assertEquals(same, pattern)
        assertEquals(same.hashCode(), pattern.hashCode())
        assertNotEquals(same.copy(carrierHz = 36_000), pattern)
    }
}
