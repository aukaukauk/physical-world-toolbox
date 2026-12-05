package dev.toolbox.feature.satpass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class Sgp4Test {

    private val test88888 = TleParser.parse(
        """
        1 88888U          80275.98708465  .00073094  13844-3  66816-4 0    87
        2 88888  72.8435 115.9689 0086731  52.6988 110.5714 16.05824518  1058
        """.trimIndent(),
    ).elements.single()

    private val iss = TleParser.parse(
        """
        1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927
        2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537
        """.trimIndent(),
    ).elements.single()

    /** 分钟、x、y、z（km）、ẋ、ẏ、ż（km/s）。 */
    private class Row(val t: Double, vararg val v: Double)

    // Spacetrack Report #3 的原表（单精度算的）
    private val report = listOf(
        Row(0.0, 2328.97048951, -5995.22076416, 1719.97067261, 2.91207230, -0.98341546, -7.09081703),
        Row(360.0, 2456.10705566, -6071.93853760, 1222.89727783, 2.67938992, -0.44829041, -7.22879231),
        Row(720.0, 2567.56195068, -6112.50384522, 713.96397400, 2.44024599, 0.09810869, -7.31995916),
        Row(1080.0, 2663.09078980, -6115.48229980, 196.39640427, 2.19611958, 0.65241995, -7.36282432),
        Row(1440.0, 2742.55133057, -6079.67144775, -326.38095856, 1.94850229, 1.21106251, -7.35619372),
    )

    // 同一组根数的双精度实现
    private val double88888 = listOf(
        Row(0.0, 2328.9698, -5995.2205, 1719.9730, 2.912073, -0.983418, -7.090816),
        Row(360.0, 2456.1071, -6071.9386, 1222.8977, 2.679390, -0.448291, -7.228792),
        Row(720.0, 2567.5623, -6112.5038, 713.9637, 2.440246, 0.098109, -7.319959),
        Row(1080.0, 2663.0896, -6115.4829, 196.4007, 2.196122, 0.652415, -7.362824),
        Row(1440.0, 2742.5540, -6079.6701, -326.3901, 1.948498, 1.211073, -7.356193),
    )

    private val doubleIss = listOf(
        Row(0.0, 4083.9025, -993.6320, 5243.6037, 2.512837, 7.259889, -0.583779),
        Row(10.0, 4550.0752, 3253.0561, 3728.3382, -1.021330, 6.334636, -4.267271),
        Row(100.0, 4633.6670, 2626.6763, 4099.6643, -0.429495, 6.693914, -3.793073),
        Row(1440.0, -3199.1193, -5925.8389, -104.2839, 4.160900, -2.340867, 6.034240),
    )

    private fun check(tle: Tle, rows: List<Row>, posTol: Double, velTol: Double) {
        val model = Sgp4.create(tle)
        assertNotNull(model)
        for (row in rows) {
            val s = model!!.at(row.t)
            assertNotNull("t=${row.t}", s)
            s!!
            assertEquals("x @ ${row.t}", row.v[0], s.x, posTol)
            assertEquals("y @ ${row.t}", row.v[1], s.y, posTol)
            assertEquals("z @ ${row.t}", row.v[2], s.z, posTol)
            assertEquals("vx @ ${row.t}", row.v[3], s.vx, velTol)
            assertEquals("vy @ ${row.t}", row.v[4], s.vy, velTol)
            assertEquals("vz @ ${row.t}", row.v[5], s.vz, velTol)
        }
    }

    @Test
    fun `test satellite matches the original report`() = check(test88888, report, 0.02, 2e-5)

    @Test
    fun `test satellite matches a double precision implementation`() = check(test88888, double88888, 1e-3, 1e-6)

    @Test
    fun `space station matches a double precision implementation`() = check(iss, doubleIss, 1e-3, 1e-6)

    @Test
    fun `periods of 225 minutes or more are not supported`() {
        assertNull(Sgp4.create(iss.copy(meanMotionRevPerDay = 2.0)))
        assertNotNull(Sgp4.create(iss))
        assertEquals(91.6, Sgp4.create(iss)!!.periodMinutes, 0.1)
    }

    @Test
    fun `an orbit decayed by drag has no solution`() {
        // 很大的阻力：半长轴很快掉到地球以内
        val model = Sgp4.create(test88888.copy(bstar = 0.5))!!
        assertNotNull(model.at(0.0))
        assertNull(model.at(100_000.0))
    }
}
