package dev.toolbox.core.source.gnss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GnssTimeTest {

    /** 2023-11-14T22:13:20Z 的 GPS 时（1980-01-06 起的纳秒）。 */
    private val gps = 1_384_035_218L * NANOS_PER_SECOND

    private fun clock(bias: Double?, fullBias: Long? = 5 * NANOS_PER_SECOND - gps) =
        GnssClockData(timeNanos = 5 * NANOS_PER_SECOND, fullBiasNanos = fullBias, biasNanos = bias)

    @Test
    fun `gps time is time minus full bias minus the rounded sub-nanosecond bias`() {
        assertEquals(gps, gpsNanosOf(clock(bias = 0.4)))
        assertEquals(gps - 1, gpsNanosOf(clock(bias = 0.6)))
        assertEquals(gps, gpsNanosOf(clock(bias = null)))
        assertEquals(gps, gpsNanosOf(clock(bias = Double.NaN)))
    }

    @Test
    fun `no full bias means the receiver has no gps time yet`() {
        assertNull(gpsNanosOf(clock(bias = 0.4, fullBias = null)))
    }

    @Test
    fun `gps time converts to unix utc with the leap seconds`() {
        assertEquals(1_700_000_000L * NANOS_PER_SECOND, utcUnixNanosOf(gps, 18))
        assertEquals(1_700_000_001L * NANOS_PER_SECOND, utcUnixNanosOf(gps, 17))
    }

    @Test
    fun `week and time of week`() {
        assertEquals(2288, gpsWeekOf(gps))
        assertEquals(252_818.0, gpsTowSecondsOf(gps), 1e-9)
        assertEquals(0, gpsWeekOf(0L))
        assertEquals(1, gpsWeekOf(WEEK_NANOS))
        assertEquals(0.0, gpsTowSecondsOf(WEEK_NANOS), 0.0)
    }

    @Test
    fun `new clock fields default to null so existing callers are unchanged`() {
        val c = GnssClockData(timeNanos = 1L)
        assertNull(c.elapsedRealtimeNanos)
        assertNull(c.elapsedRealtimeUncertaintyNanos)
    }
}
