package dev.toolbox.feature.sunmoon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * 天文算法本身：对照 Meeus《Astronomical Algorithms》（第 2 版）书中的例题、NREL SPA 报告的算例，
 * 以及美国海军天文台（USNO）公布的月相时刻。
 */
class AstroTest {

    private fun jdeCenturies(jde: Double) = (jde - Astro.J2000) / 36_525.0

    private fun utcMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test
    fun julianDayRoundTrip() {
        // 2000-01-01 12:00 UT = JD 2451545.0
        assertEquals(Astro.J2000, Astro.julianDay(utcMillis(2000, 1, 1, 12, 0)), 1e-9)
        val t = utcMillis(2024, 6, 21, 4, 16, 13)
        assertEquals(t, Astro.epochMillis(Astro.julianDay(t)))
    }

    /** Meeus 例 25.a：1992-10-13 0h TD，低精度算法。 */
    @Test
    fun sunMatchesMeeusExample25a() {
        val sun = Astro.sunAt(jdeCenturies(2448908.5))
        assertEquals(199.90895, sun.apparentLongitudeDeg, 2e-5)
        assertEquals(198.38083, sun.equatorial.raDeg, 2e-5)
        assertEquals(-7.78507, sun.equatorial.decDeg, 2e-5)
        assertEquals(0.99766, sun.equatorial.distanceKm / Astro.AU_KM, 1e-5)
    }

    /** Meeus 例 47.a：1992-04-12 0h TD。书里用完整的章动，这里用简化式，视位置允许差 0.001°。 */
    @Test
    fun moonMatchesMeeusExample47a() {
        val moon = Astro.moonAt(jdeCenturies(2448724.5))
        assertEquals(-3.229126, moon.latitudeDeg, 1e-6)
        assertEquals(368409.7, moon.equatorial.distanceKm, 0.1)
        assertEquals(0.991990, moon.parallaxDeg, 1e-5)
        assertEquals(133.167265, moon.apparentLongitudeDeg, 1e-3)
        assertEquals(134.688470, moon.equatorial.raDeg, 1e-3)
        assertEquals(13.768368, moon.equatorial.decDeg, 1e-3)
    }

    /** Meeus 例 48.a：同一时刻的照亮比例 0.6786。 */
    @Test
    fun illuminationMatchesMeeusExample48a() {
        val t = jdeCenturies(2448724.5)
        val ill = Astro.illumination(Astro.sunAt(t), Astro.moonAt(t))
        assertEquals(0.6786, ill.fraction, 5e-4)
        assertTrue("盈", ill.waxing)
    }

    /** Meeus 例 12.a、12.b：1987-04-10 的格林尼治恒星时。 */
    @Test
    fun siderealTimeMatchesMeeusExample12() {
        assertEquals(197.693195, Astro.meanSiderealDeg(2446895.5), 1e-5)
        // 视恒星时 13h10m46.1351s；简化的章动式差不到 0.5″
        assertEquals(197.692229, Astro.apparentSiderealDeg(2446895.5), 2e-4)
        assertEquals(128.737873, Astro.meanSiderealDeg(2446896.30625), 1e-5)
    }

    /**
     * NREL SPA 报告（Reda & Andreas 2004）的算例：2003-10-17 12:30:30（UTC−7），北纬 39.742476°、西经 105.1786°，
     * 气压 820 hPa、气温 11 °C。天顶角 50.11162°、方位 194.34024°。折射按当时的气压、气温缩放。
     */
    @Test
    fun sunMatchesSpaExample() {
        val millis = ZonedDateTime.of(2003, 10, 17, 12, 30, 30, 0, ZoneOffset.ofHours(-7)).toInstant().toEpochMilli()
        val h = SkyDays.sunHorizontal(millis, 39.742476, -105.1786)
        val refraction = Astro.refractionDeg(h.altitudeDeg) * (820.0 / 1010.0) * (283.0 / (273.0 + 11.0))
        assertEquals(50.11162, 90.0 - h.altitudeDeg - refraction, 0.01)
        assertEquals(194.34024, h.azimuthDeg, 0.01)
    }

    @Test
    fun refractionIsContinuousAndStandardAtHorizon() {
        // 看到的高度为 0（几何高度约 −34′）时折射约 34′（升落时刻按这个值），各段交界处不跳变
        assertEquals(34.0 / 60.0, Astro.refractionDeg(-34.0 / 60.0), 0.02)
        for (edge in listOf(5.0, -0.575)) {
            assertEquals(Astro.refractionDeg(edge - 1e-6), Astro.refractionDeg(edge + 1e-6), 0.002)
        }
        assertEquals(0.0, Astro.refractionDeg(89.0), 0.0)
    }

    /** USNO 公布的月相时刻（整分钟）：误差 ±1 分钟。 */
    @Test
    fun phasesMatchUsno() {
        fun check(fromMillis: Long, target: Double, expected: Long) {
            val found = Astro.epochMillis(Astro.nextPhase(Astro.julianDay(fromMillis), target))
            assertTrue("相差 ${(found - expected) / 1000} 秒", abs(found - expected) <= 60_000)
        }
        check(utcMillis(2024, 6, 21, 0, 0), 180.0, utcMillis(2024, 6, 22, 1, 8)) // 满月
        check(utcMillis(2024, 12, 21, 0, 0), 270.0, utcMillis(2024, 12, 22, 22, 18)) // 下弦
        check(utcMillis(2025, 3, 1, 0, 0), 180.0, utcMillis(2025, 3, 14, 6, 55)) // 满月
    }

    @Test
    fun previousPhaseFindsTheSameEventBackwards() {
        val full = Astro.nextPhase(Astro.julianDay(utcMillis(2024, 6, 21, 0, 0)), 180.0)
        assertEquals(full, Astro.previousPhase(full + 3.0, 180.0), 1.0 / 86_400)
        // 往前找不会越过一个月以上
        val from = Astro.julianDay(utcMillis(2024, 6, 21, 0, 0))
        val prevNew = Astro.previousPhase(from, 0.0)
        assertTrue(from - prevNew in 0.0..Astro.SYNODIC_MONTH_DAYS)
        assertEquals(0.0, Astro.normalize180(Astro.elongation(prevNew)), 1e-4)
    }

    @Test
    fun moonPhaseNames() {
        assertEquals(MoonPhase.NEW, MoonPhase.of(0.0))
        assertEquals(MoonPhase.NEW, MoonPhase.of(355.0))
        assertEquals(MoonPhase.WAXING_CRESCENT, MoonPhase.of(7.0))
        assertEquals(MoonPhase.FIRST_QUARTER, MoonPhase.of(92.0))
        assertEquals(MoonPhase.WAXING_GIBBOUS, MoonPhase.of(120.0))
        assertEquals(MoonPhase.FULL, MoonPhase.of(176.0))
        assertEquals(MoonPhase.WANING_GIBBOUS, MoonPhase.of(200.0))
        assertEquals(MoonPhase.LAST_QUARTER, MoonPhase.of(270.0))
        assertEquals(MoonPhase.WANING_CRESCENT, MoonPhase.of(300.0))
    }
}
