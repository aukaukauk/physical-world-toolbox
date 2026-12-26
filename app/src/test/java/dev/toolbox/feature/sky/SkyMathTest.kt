package dev.toolbox.feature.sky

import android.location.GnssStatus
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.gnss.constellationOf
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.feature.gps.GlobePlace
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyMathTest {

    // 系统的星座编号（GnssStatus.CONSTELLATION_*），测试数据和真机一样从这里出发
    private val gps = GnssStatus.CONSTELLATION_GPS
    private val sbas = GnssStatus.CONSTELLATION_SBAS
    private val glonass = GnssStatus.CONSTELLATION_GLONASS
    private val qzss = GnssStatus.CONSTELLATION_QZSS
    private val beidou = GnssStatus.CONSTELLATION_BEIDOU
    private val galileo = GnssStatus.CONSTELLATION_GALILEO

    /** 一颗测试卫星。星座分类和真机一样由 [constellationOf] 按系统编号算出，不在测试里手写。 */
    private fun sat(
        type: Int = gps,
        svid: Int = 1,
        cn0: Float = 30f,
        el: Float = 45f,
        az: Float = 0f,
        used: Boolean = true,
        carrier: Float? = null,
        hasPosition: Boolean = true,
    ) = Satellite(constellationOf(type), svid, cn0, el, az, used, carrier, type, hasPosition)

    @Test
    fun constantsAreTheRealAndroidValues() {
        // 防止测试数据又按枚举序号编：北斗是 5，2 是 SBAS
        assertEquals(1, gps)
        assertEquals(2, sbas)
        assertEquals(3, glonass)
        assertEquals(4, qzss)
        assertEquals(5, beidou)
        assertEquals(6, galileo)
    }

    private fun assertPoint(expectedX: Float, expectedY: Float, actual: Pair<Float, Float>) {
        assertEquals("x", expectedX, actual.first, 1e-4f)
        assertEquals("y", expectedY, actual.second, 1e-4f)
    }

    @Test
    fun zenithIsCenter() = assertPoint(0f, 0f, SkyMath.polar(123f, 90f))

    @Test
    fun northIsUpEastIsRight() {
        assertPoint(0f, -1f, SkyMath.polar(0f, 0f))
        assertPoint(1f, 0f, SkyMath.polar(90f, 0f))
        assertPoint(0f, 1f, SkyMath.polar(180f, 0f))
        assertPoint(-1f, 0f, SkyMath.polar(270f, 0f))
        assertPoint(0f, -1f, SkyMath.polar(360f, 0f))
    }

    @Test
    fun elevationMapsLinearlyToRadius() {
        assertPoint(0f, 2f / 3f, SkyMath.polar(180f, 30f))
        assertPoint(-1f / 3f, 0f, SkyMath.polar(270f, 60f))
        // 东北 45°、仰角 45°：半径 0.5
        val p = SkyMath.polar(45f, 45f)
        assertEquals(0.5f, kotlin.math.hypot(p.first, p.second), 1e-4f)
        assertEquals(0.3536f, p.first, 1e-3f)
        assertEquals(-0.3536f, p.second, 1e-3f)
    }

    @Test
    fun negativeElevationStaysOnHorizon() = assertPoint(0f, -1f, SkyMath.polar(0f, -5f))

    @Test
    fun ringRadii() {
        assertEquals(1f, SkyMath.ringRadius(0f), 0f)
        assertEquals(2f / 3f, SkyMath.ringRadius(30f), 1e-6f)
        assertEquals(1f / 3f, SkyMath.ringRadius(60f), 1e-6f)
    }

    @Test
    fun horizonKeepsPrototypeRatioWhenNorthFits() {
        // 411 dp 宽的手机、1.0 倍字体：图边长 371，「北」行高约 20，比例给的半径更小
        assertEquals(371f * 150f / 350f, SkyMath.horizonPx(371f, 150f / 350f, 20f, 4f, 2f), 1e-3f)
    }

    @Test
    fun horizonShrinksForTallNorthLabel() {
        assertEquals(350f / 2 - 46f, SkyMath.horizonPx(350f, 150f / 350f, 40f, 4f, 2f), 1e-3f)
    }

    @Test
    fun horizonIsContinuousWhereBothLimitsMeet() {
        // 175 − 4 − 19 − 2 = 150 = 350 × 150 / 350
        assertEquals(150f, SkyMath.horizonPx(350f, 150f / 350f, 19f, 4f, 2f), 1e-3f)
        assertEquals(149f, SkyMath.horizonPx(350f, 150f / 350f, 20f, 4f, 2f), 1e-3f)
    }

    @Test
    fun domeStaysCenteredWhenNorthFits() {
        assertEquals(SkyMath.Dome(200f, 170f), SkyMath.dome(400f, 20f, 14f))
    }

    @Test
    fun domeMovesDownThenShrinksForTallNorthLabel() {
        val moved = SkyMath.dome(400f, 40f, 14f)
        assertEquals(170f, moved.radius, 1e-3f)
        assertEquals(210f, moved.centerY, 1e-3f)
        val shrunk = SkyMath.dome(400f, 80f, 14f)
        assertEquals(153f, shrunk.radius, 1e-3f)
        assertEquals(233f, shrunk.centerY, 1e-3f)
        assertEquals(400f - 14f, shrunk.centerY + shrunk.radius, 1e-3f)
    }

    private fun onShell(lat: Double, lon: Double, az: Float, el: Float) = FloatArray(3).also { SkyMath.onShell(lat, lon, az, el, 1.6f, it) }

    @Test
    fun zenithSatelliteIsStraightAbovePlace() {
        assertArrayEquals(floatArrayOf(1.6f, 0f, 0f), onShell(0.0, 0.0, 77f, 90f), 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 1.6f, 0f), onShell(0.0, 90.0, 0f, 90f), 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1.6f), onShell(90.0, 0.0, 0f, 90f), 1e-5f)
    }

    @Test
    fun horizonSatellitesLieInTheirDirection() {
        // 站在赤道 0° 经线上：地平面是 x = 1，东是 +y，北是 +z
        val reach = kotlin.math.sqrt(1.6f * 1.6f - 1f)
        assertArrayEquals(floatArrayOf(1f, 0f, reach), onShell(0.0, 0.0, 0f, 0f), 1e-5f)
        assertArrayEquals(floatArrayOf(1f, reach, 0f), onShell(0.0, 0.0, 90f, 0f), 1e-5f)
        assertArrayEquals(onShell(0.0, 0.0, 90f, 0f), onShell(0.0, 0.0, 90f, -8f), 1e-5f)
    }

    @Test
    fun everySatelliteIsOnTheShellAtItsElevation() {
        val up = onShell(-33.9, 151.2, 0f, 90f).map { it / 1.6f }
        for (az in 0..330 step 30) for (el in 0..80 step 20) {
            val v = onShell(-33.9, 151.2, az.toFloat(), el.toFloat())
            assertEquals(1.6f, kotlin.math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]), 1e-4f)
            val d = FloatArray(3) { v[it] - up[it] }
            val length = kotlin.math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
            val sine = (d[0] * up[0] + d[1] * up[1] + d[2] * up[2]) / length
            assertEquals(el.toDouble(), Math.toDegrees(kotlin.math.asin(sine.toDouble())), 0.02)
        }
    }

    @Test
    fun markerSizeFollowsPrototype() {
        assertEquals(10f, SkyMath.markerDiameterDp(12f), 1e-4f)
        assertEquals(10f, SkyMath.markerDiameterDp(5f), 1e-4f)
        assertEquals(26f, SkyMath.markerDiameterDp(48f), 1e-4f)
        assertEquals(26f, SkyMath.markerDiameterDp(60f), 1e-4f)
        assertEquals(18f, SkyMath.markerDiameterDp(30f), 1e-4f)
    }

    @Test
    fun columnFraction() {
        assertEquals(1f, SkyMath.columnFraction(48f), 1e-4f)
        assertEquals(0.8f, SkyMath.columnFraction(36f), 1e-4f)
        assertEquals(0.6f, SkyMath.columnFraction(5f), 1e-4f)
    }

    @Test
    fun visibleDropsSilentAndMergesFrequencies() {
        val raw = listOf(
            sat(svid = 5, cn0 = 32f, used = false, carrier = 1_575_420_000f),
            sat(svid = 5, cn0 = 38f, used = true, carrier = 1_176_450_000f),
            sat(svid = 7, cn0 = 0f),
            sat(beidou, svid = 5, cn0 = 20f, used = false),
        )
        val visible = SkyMath.visibleSatellites(raw)
        assertEquals(2, visible.size)
        val gps5 = visible.single { it.constellation == Constellation.GPS }
        assertEquals(38f, gps5.cn0DbHz, 0f)
        assertTrue(gps5.usedInFix)
        // 同一编号、不同星座是两颗星
        assertTrue(visible.any { it.constellation == Constellation.BEIDOU && it.svid == 5 })
    }

    @Test
    fun otherConstellationsWithSameSvidAreNotMerged() {
        // QZSS 和 SBAS 都归「其他」，但合并按系统编号区分，同一编号仍是两颗星
        val visible = SkyMath.visibleSatellites(listOf(sat(qzss, svid = 3), sat(sbas, svid = 3)))
        assertEquals(2, visible.size)
        assertEquals(setOf(Constellation.OTHER), SkyMath.byConstellation(visible).keys)
    }

    @Test
    fun mergeKeepsPositionFromSignalThatHasIt() {
        val raw = listOf(
            sat(svid = 9, cn0 = 40f, el = 0f, az = 0f, hasPosition = false),
            sat(svid = 9, cn0 = 25f, el = 50f, az = 120f, hasPosition = true),
        )
        val merged = SkyMath.visibleSatellites(raw).single()
        assertEquals(40f, merged.cn0DbHz, 0f)
        assertEquals(50f, merged.elevationDegrees, 0f)
        assertEquals(120f, merged.azimuthDegrees, 0f)
        assertTrue(merged.hasPosition)
    }

    @Test
    fun sortedDescending() {
        val sorted = SkyMath.sortedByCn0(listOf(sat(svid = 1, cn0 = 20f), sat(svid = 2, cn0 = 44f), sat(svid = 3, cn0 = 31f)))
        assertEquals(listOf(2, 3, 1), sorted.map { it.svid })
    }

    @Test
    fun countsInFixedOrderOnlyVisible() {
        val sats = listOf(
            sat(glonass, 1),
            sat(gps, 2),
            sat(qzss, 3),
            sat(gps, 4),
            sat(glonass, 5),
            sat(gps, 6),
            sat(galileo, 7),
            sat(sbas, 8),
            sat(beidou, 9),
        )
        assertEquals(
            listOf(
                Constellation.GPS to 3,
                Constellation.BEIDOU to 1,
                Constellation.GALILEO to 1,
                Constellation.GLONASS to 2,
                Constellation.OTHER to 2,
            ),
            Constellation.entries.mapNotNull { c -> SkyMath.byConstellation(sats)[c]?.let { c to it.size } },
        )
        assertTrue(SkyMath.byConstellation(emptyList()).isEmpty())
    }

    @Test
    fun usedCount() {
        assertEquals(2, SkyMath.usedCount(listOf(sat(svid = 1), sat(svid = 2, used = false), sat(svid = 3))))
    }

    @Test
    fun fixFreshness() {
        assertTrue(SkyMath.isFixFresh(fixNanos = 10_000_000_000L, snapshotNanos = 12_000_000_000L))
        assertTrue(SkyMath.isFixFresh(fixNanos = 10_000_000_000L, snapshotNanos = 15_000_000_000L))
        assertFalse(SkyMath.isFixFresh(fixNanos = 10_000_000_000L, snapshotNanos = 15_000_000_001L))
    }

    private fun fix(nanos: Long, accuracy: Float? = 4.5f) =
        LocationFix(0.0, 0.0, null, accuracy, "gps", 0L, nanos)

    @Test
    fun stateBeforeAnything() {
        val s = buildSkyState(null, null)
        assertFalse(s.received)
        assertTrue(s.searching)
        assertNull(s.accuracyMeters)
        assertNull(s.place)
    }

    @Test
    fun stateWithSatellitesAndFreshFix() {
        val snapshot = GnssSnapshot(
            listOf(sat(svid = 1, cn0 = 41f), sat(svid = 2, cn0 = 22f, used = false), sat(beidou, 3, cn0 = 35f)),
            timestampNanos = 20_000_000_000L,
        )
        val s = buildSkyState(snapshot, fix(19_000_000_000L))
        assertTrue(s.received)
        assertFalse(s.searching)
        assertEquals(3, s.visibleCount)
        assertEquals(2, s.usedCount)
        assertEquals(listOf(41f, 22f), s.shown(Constellation.GPS).map { it.cn0DbHz })
        assertEquals(listOf(35f), s.shown(Constellation.BEIDOU).map { it.cn0DbHz })
        assertTrue(s.shown(Constellation.GALILEO).isEmpty())
        assertEquals(3, s.shown(null).size)
        assertEquals(4.5f, s.accuracyMeters!!, 0f)
    }

    @Test
    fun staleFixHidesAccuracy() {
        val snapshot = GnssSnapshot(listOf(sat()), timestampNanos = 60_000_000_000L)
        assertNull(buildSkyState(snapshot, fix(10_000_000_000L)).accuracyMeters)
    }

    @Test
    fun placeComesFromTheLastFixThenTheApproximateOne() {
        val snapshot = GnssSnapshot(listOf(sat()), 60_000_000_000L)
        val stale = fix(10_000_000_000L)
        val rough = stale.copy(latitude = 10.0, longitude = 20.0)
        assertEquals(GlobePlace(stale.latitude, stale.longitude), buildSkyState(snapshot, stale, approximate = rough).place)
        assertEquals(GlobePlace(10.0, 20.0), buildSkyState(snapshot, null, approximate = rough).place)
    }

    @Test
    fun emptySnapshotIsReceivedButSearching() {
        val s = buildSkyState(GnssSnapshot(emptyList(), 1L), null)
        assertTrue(s.received)
        assertTrue(s.searching)
        assertEquals(0, s.visibleCount)
    }

    @Test
    fun noGnssHardwareIsNotSearching() {
        val s = buildSkyState(null, null, gnssPresent = false)
        assertFalse(s.gnssPresent)
        assertFalse(s.searching)
        assertFalse(s.received)
        assertNull(s.accuracyMeters)
        // 即便有数据进来（不应该发生），也不显示卫星
        val withData = buildSkyState(GnssSnapshot(listOf(sat()), 1L), fix(1L), gnssPresent = false)
        assertEquals(0, withData.visibleCount)
        assertFalse(withData.searching)
    }

    @Test
    fun accuracyFormatting() {
        assertEquals("3.2", formatAccuracy(3.21f))
        assertEquals("12", formatAccuracy(12.4f))
    }
}
