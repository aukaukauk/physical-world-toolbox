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

    @Test
    fun profilesMatchSelectedCaptureKeysAndEncodeWithinLimits() {
        val profiles = IrProfiles.all.associateBy { it.id }
        assertEquals(2, profiles.size)
        val sony = profiles.getValue("sony-kdl-46w905a").keys
        val samsung = profiles.getValue("samsung-bn59-01315b").keys
        assertEquals(14, sony.size)
        assertEquals(IrCode(IrProtocol.SONY15, 0x97, 0x23), sony[IrKey.BACK])
        assertEquals(24, samsung.size)
        assertEquals(IrCode(IrProtocol.SAMSUNG32, 7, 0xe6), samsung[IrKey.POWER])
        assertEquals(IrCode(IrProtocol.SAMSUNG32, 7, 0x11), samsung[IrKey.DIGIT_0])
        for (profile in IrProfiles.all) {
            for (code in profile.keys.values) assertTrue(IrEncoder.encode(code).validate().isEmpty())
        }
    }
}
