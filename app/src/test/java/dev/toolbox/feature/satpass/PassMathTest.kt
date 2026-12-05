package dev.toolbox.feature.satpass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PassMathTest {

    private val iss = TleParser.parse(
        """
        ISS (ZARYA)
        1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927
        2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537
        """.trimIndent(),
    ).elements.single()

    private val beijing = Observer(39.9042, 116.4074)

    /** 从历元起 48 小时、北京的全部过境（算一次，几个测试共用）。 */
    private val passes: List<SatPass> by lazy {
        PassPredictor(Sgp4.create(iss)!!, iss.epochMillis, beijing).find(iss.epochMillis, 48 * 3_600_000L)
    }

    private fun passRisingNear(millis: Long): SatPass {
        val p = passes.minByOrNull { abs(it.riseMillis - millis) }
        assertNotNull(p)
        assertTrue("最近的一次升起在 ${p!!.riseMillis}", abs(p.riseMillis - millis) <= TIME_TOL)
        return p
    }

    // ── 坐标 ──

    @Test
    fun `a point straight overhead is at elevation 90 and the right range`() {
        val o = Observer(39.9042, 116.4074)
        val up = Vec3(o.cosPhi * o.cosLambda, o.cosPhi * o.sinLambda, o.sinPhi)
        val sat = Vec3(o.ecef.x + up.x * 400.0, o.ecef.y + up.y * 400.0, o.ecef.z + up.z * 400.0)
        val look = PassMath.look(sat, o)
        assertEquals(90.0, look.elevationDeg, 0.01)
        assertEquals(400.0, look.rangeKm, 1e-6)
    }

    @Test
    fun `a point due north on the horizon is at azimuth 0`() {
        val o = Observer(-33.9, 18.4)
        val north = Vec3(-o.sinPhi * o.cosLambda, -o.sinPhi * o.sinLambda, o.cosPhi)
        val p = Vec3(o.ecef.x + north.x * 500.0, o.ecef.y + north.y * 500.0, o.ecef.z + north.z * 500.0)
        val look = PassMath.look(p, o)
        assertEquals(0.0, look.elevationDeg, 0.01)
        val az = if (look.azimuthDeg > 180) look.azimuthDeg - 360 else look.azimuthDeg
        assertEquals(0.0, az, 0.01)
    }

    @Test
    fun `a point due east on the horizon is at azimuth 90`() {
        val o = Observer(10.0, -70.0)
        val east = Vec3(-o.sinLambda, o.cosLambda, 0.0)
        val p = Vec3(o.ecef.x + east.x * 500.0, o.ecef.y + east.y * 500.0, o.ecef.z + east.z * 500.0)
        assertEquals(90.0, PassMath.look(p, o).azimuthDeg, 0.01)
    }

    @Test
    fun `observer on the equator at longitude 0 sits on the x axis`() {
        val e = Observer(0.0, 0.0).ecef
        assertEquals(6378.137, e.x, 1e-9)
        assertEquals(0.0, e.y, 1e-9)
        assertEquals(0.0, e.z, 1e-9)
        // 北极：极半径 6356.752 km
        assertEquals(6356.752, Observer(90.0, 0.0).ecef.z, 0.001)
    }

    // ── 受照 ──

    @Test
    fun `behind the earth is in shadow, in front or beside it is lit`() {
        val sun = Vec3(0.6, 0.8, 0.0)
        assertFalse(PassMath.isSunlit(sun * -7000.0, sun))
        assertTrue(PassMath.isSunlit(sun * 7000.0, sun))
        assertTrue(PassMath.isSunlit(Vec3(-0.8, 0.6, 0.0) * 7000.0, sun))
        // 背后但离日地连线超过一个地球半径：照得到
        assertTrue(PassMath.isSunlit(sun * -2000.0 + Vec3(-0.8, 0.6, 0.0) * 6500.0, sun))
        // 背后、离连线 6000 km：在影里
        assertFalse(PassMath.isSunlit(sun * -2000.0 + Vec3(-0.8, 0.6, 0.0) * 6000.0, sun))
    }

    @Test
    fun `sun direction is a unit vector`() {
        val s = PassMath.sunDirection(2_454_730.0)
        assertEquals(1.0, s.norm, 1e-12)
    }

    // ── 指引 ──

    @Test
    fun `turn right and raise to reach the target`() {
        val aim = PassMath.aim(100.0, 20.0, 135.0, 40.0)
        assertEquals(35.0, aim.turnDeg, 1e-4)
        assertEquals(20.0, aim.raiseDeg, 1e-9)
        assertFalse(aim.aligned)
    }

    @Test
    fun `three degrees apart counts as aligned`() {
        val aim = PassMath.aim(200.0, 30.0, 200.0, 33.0)
        assertEquals(3.0, aim.separationDeg, 1e-6)
        assertTrue(aim.aligned)
        assertFalse(aim.farOff)
        assertTrue(PassMath.aim(200.0, 30.0, 200.0, 39.0).farOff)
    }

    @Test
    fun `turning across north takes the short way`() {
        assertEquals(20.0, PassMath.aim(350.0, 0.0, 10.0, 0.0).turnDeg, 1e-4)
        assertEquals(-20.0, PassMath.aim(10.0, 0.0, 350.0, 0.0).turnDeg, 1e-4)
    }

    @Test
    fun `near the zenith a large turn is a small separation`() {
        // 两个方向都在 85°：方位差 90°，实际只差 7° 左右
        val aim = PassMath.aim(0.0, 85.0, 90.0, 85.0)
        assertEquals(90.0, aim.turnDeg, 1e-4)
        assertEquals(7.07, aim.separationDeg, 0.01)
    }

    // ── 过境搜索（北京、2008 年那组根数、从历元起 48 小时） ──

    @Test
    fun `thirteen passes above five degrees in 48 hours`() {
        assertEquals(13, passes.count { it.peakElevationDeg >= 5.0 })
        // 时间顺序、各自升起早于最高早于落下
        passes.zipWithNext().forEach { (a, b) -> assertTrue(a.setMillis < b.riseMillis) }
        passes.forEach { assertTrue(it.riseMillis <= it.peakMillis && it.peakMillis <= it.setMillis) }
    }

    @Test
    fun `the high evening pass is visible and ends in the shadow`() {
        val p = passRisingNear(1_221_995_005_000L)
        assertEquals(1_221_995_005_000.0, p.riseMillis.toDouble(), TIME_TOL.toDouble())
        assertEquals(232.0, p.riseAzimuthDeg, ANGLE_TOL)
        assertEquals(1_221_995_302_000.0, p.peakMillis.toDouble(), TIME_TOL.toDouble())
        assertEquals(86.3, p.peakElevationDeg, ANGLE_TOL)
        assertEquals(1_221_995_599_000.0, p.setMillis.toDouble(), TIME_TOL.toDouble())
        assertEquals(53.0, p.setAzimuthDeg, ANGLE_TOL)
        assertEquals(PassKind.VISIBLE, p.kind)
        assertEquals(1_221_995_126_000.0, p.visibleStartMillis!!.toDouble(), TIME_TOL.toDouble())
        assertEquals(1_221_995_462_000.0, p.visibleEndMillis!!.toDouble(), TIME_TOL.toDouble())
        assertTrue(p.endsInShadow)
        assertNotNull(p.visibleEndAzimuthDeg)
        // 轨迹：从升起到落下，看得见的点都在可见窗口里
        assertTrue(p.track.size > 50)
        assertEquals(p.riseAzimuthDeg, p.track.first().azimuthDeg, 1e-9)
        assertTrue(p.track.any { it.visible })
        assertFalse(p.track.first().visible)
        assertFalse(p.track.last().visible)
    }

    @Test
    fun `the midnight pass stays in the shadow`() {
        val p = passRisingNear(1_221_930_061_000L)
        assertEquals(1_221_930_348_000.0, p.peakMillis.toDouble(), TIME_TOL.toDouble())
        assertEquals(28.7, p.peakElevationDeg, ANGLE_TOL)
        assertEquals(1_221_930_633_000.0, p.setMillis.toDouble(), TIME_TOL.toDouble())
        assertEquals(PassKind.SHADOW, p.kind)
        assertNull(p.visibleStartMillis)
        assertFalse(p.endsInShadow)
        assertTrue(p.track.none { it.visible })
    }

    @Test
    fun `the daytime grazing pass is low`() {
        val p = passRisingNear(1_221_989_390_000L)
        assertEquals(7.7, p.peakElevationDeg, ANGLE_TOL)
        assertEquals(PassKind.LOW, p.kind)
    }

    @Test
    fun `a search starting mid-pass begins the pass now`() {
        val p = passRisingNear(1_221_995_005_000L)
        val predictor = PassPredictor(Sgp4.create(iss)!!, iss.epochMillis, beijing)
        val start = p.peakMillis
        val found = predictor.find(start, 3_600_000L)
        assertEquals(start, found.first().riseMillis)
        assertEquals(p.setMillis.toDouble(), found.first().setMillis.toDouble(), TIME_TOL.toDouble())
    }

    @Test
    fun `a pass still up when the window ends is followed until it sets`() {
        val p = passRisingNear(1_221_995_005_000L)
        val predictor = PassPredictor(Sgp4.create(iss)!!, iss.epochMillis, beijing)
        // 窗口在过境中途结束
        val found = predictor.find(p.riseMillis - 60_000L, 120_000L)
        assertEquals(1, found.size)
        assertEquals(p.setMillis.toDouble(), found.single().setMillis.toDouble(), TIME_TOL.toDouble())
    }

    @Test
    fun `live position during the pass matches the elevation search`() {
        val p = passRisingNear(1_221_995_005_000L)
        val predictor = PassPredictor(Sgp4.create(iss)!!, iss.epochMillis, beijing)
        val look = predictor.look(p.peakMillis)!!
        assertEquals(p.peakElevationDeg, look.elevationDeg, 1e-9)
        // 头顶附近 400 km 上下
        assertTrue(look.rangeKm in 340.0..420.0)
        assertTrue(predictor.elevation(p.riseMillis - 5_000L) <= 0.0)
    }

    private companion object {
        const val TIME_TOL = 3_000L
        const val ANGLE_TOL = 0.5
    }
}
