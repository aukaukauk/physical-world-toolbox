package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** 太阳位置：对照 Meeus《Astronomical Algorithms》（第 2 版）书中的例题。 */
class SunMathTest {

    private fun jdeCenturies(jde: Double) = (jde - SunMath.J2000) / 36_525.0

    @Test
    fun julianDayOfJ2000() {
        // 2000-01-01 12:00 UT = JD 2451545.0
        val noon = ZonedDateTime.of(2000, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(SunMath.J2000, SunMath.julianDay(noon), 1e-9)
    }

    /** Meeus 例 25.a：1992-10-13 0h TD，低精度算法。 */
    @Test
    fun sunMatchesMeeusExample25a() {
        val sun = SunMath.sunAt(jdeCenturies(2448908.5))
        assertEquals(199.90895, sun.apparentLongitudeDeg, 2e-5)
        assertEquals(198.38083, sun.equatorial.raDeg, 2e-5)
        assertEquals(-7.78507, sun.equatorial.decDeg, 2e-5)
        assertEquals(0.99766, sun.equatorial.distanceKm / SunMath.AU_KM, 1e-5)
    }
}
