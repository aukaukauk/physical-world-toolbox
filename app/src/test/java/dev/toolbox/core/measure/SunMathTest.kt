package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.pow
import kotlin.math.tan

/** 太阳位置：对照 Meeus《Astronomical Algorithms》（第 2 版）书中的例题和 NREL SPA 报告的算例。 */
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

    /** Meeus 例 12.a、12.b：1987-04-10 的格林尼治恒星时。 */
    @Test
    fun siderealTimeMatchesMeeusExample12() {
        assertEquals(197.693195, SunMath.meanSiderealDeg(2446895.5), 1e-5)
        // 视恒星时 13h10m46.1351s；简化的章动式差不到 0.5″
        assertEquals(197.692229, SunMath.apparentSiderealDeg(2446895.5), 2e-4)
        assertEquals(128.737873, SunMath.meanSiderealDeg(2446896.30625), 1e-5)
    }

    /**
     * NREL SPA 报告（Reda & Andreas 2004）的算例：2003-10-17 12:30:30（UTC−7），北纬 39.742476°、西经 105.1786°，
     * 气压 820 hPa、气温 11 °C。天顶角 50.11162°、方位 194.34024°。折射按当时的气压、气温缩放。
     */
    @Test
    fun sunMatchesSpaExample() {
        val millis = ZonedDateTime.of(2003, 10, 17, 12, 30, 30, 0, ZoneOffset.ofHours(-7)).toInstant().toEpochMilli()
        val h = SunMath.sunHorizontal(millis, 39.742476, -105.1786)
        // 5° 以上的标准折射（角秒），NOAA 太阳计算器用的级数
        val te = tan(Math.toRadians(h.altitudeDeg))
        val refraction = (58.1 / te - 0.07 / te.pow(3) + 0.000086 / te.pow(5)) / 3600.0 * (820.0 / 1010.0) * (283.0 / (273.0 + 11.0))
        assertEquals(50.11162, 90.0 - h.altitudeDeg - refraction, 0.01)
        assertEquals(194.34024, h.azimuthDeg, 0.01)
    }
}
