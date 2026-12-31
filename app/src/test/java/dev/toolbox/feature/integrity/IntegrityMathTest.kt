package dev.toolbox.feature.integrity

import dev.toolbox.core.measure.median
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntegrityMathTest {

    private fun sat(svid: Int, cn0: Float) = Satellite(Constellation.GPS, svid, cn0, 45f, 90f, true, null, 1)

    @Test
    fun `cn0Top averages the five strongest`() {
        val visible = listOf(30f, 45f, 20f, 41f, 44f, 43f, 42f).mapIndexed { i, c -> sat(i + 1, c) }
        assertEquals((45 + 44 + 43 + 42 + 41) / 5.0, IntegrityMath.cn0Top(visible), 1e-9)
    }

    @Test
    fun `cn0Top pads missing satellites with the floor`() {
        assertEquals(21.6, IntegrityMath.cn0Top(listOf(sat(1, 40f), sat(2, 38f))), 1e-9)
        assertEquals(10.0, IntegrityMath.cn0Top(emptyList()), 1e-9)
    }

    @Test
    fun median() {
        assertEquals(3.0, median(listOf(5.0, 1.0, 3.0))!!, 1e-9)
        assertEquals(2.5, median(listOf(4.0, 1.0, 3.0, 2.0))!!, 1e-9)
        assertNull(median(emptyList<Double>()))
    }

    @Test
    fun `standard deviation is the population one`() {
        assertEquals(2.0, IntegrityMath.standardDeviation(listOf(2.0, 4.0, 4.0, 4.0, 5.0, 5.0, 7.0, 9.0))!!, 1e-9)
        assertEquals(0.0, IntegrityMath.standardDeviation(listOf(44.0))!!, 1e-9)
        assertNull(IntegrityMath.standardDeviation(emptyList()))
    }

    @Test
    fun `one degree of longitude on the equator is about 111 km`() {
        assertEquals(111.19, IntegrityMath.haversineMeters(0.0, 0.0, 0.0, 1.0) / 1_000.0, 0.1)
        assertEquals(0.0, IntegrityMath.haversineMeters(31.2, 121.5, 31.2, 121.5), 1e-6)
    }

    @Test
    fun `allowed jump grows with accuracy and speed`() {
        assertEquals(300.0, IntegrityMath.allowedJumpMeters(10.0, 0.0, 1.0), 1e-9)
        assertEquals(500.0, IntegrityMath.allowedJumpMeters(100.0, 0.0, 1.0), 1e-9)
        assertEquals(800.0, IntegrityMath.allowedJumpMeters(10.0, 250.0, 1.0), 1e-9)
        assertEquals(1_100.0, IntegrityMath.allowedJumpMeters(10.0, null, 1.0), 1e-9)
    }

    @Test
    fun formats() {
        assertEquals("−2.1", IntegrityMath.formatDb(-2.1))
        assertEquals("1.4", IntegrityMath.formatDb(1.4))
        assertEquals("0.0", IntegrityMath.formatDb(-0.04))
        assertEquals("5.0", IntegrityMath.formatDrop(-5.0))
        assertEquals("41", IntegrityMath.formatCn0(41.2))
        assertEquals("37", IntegrityMath.formatAmount(37.0))
        assertEquals("2.0", IntegrityMath.formatAmount(2.0))
        assertEquals("12", IntegrityMath.formatAmount(12.3))
    }
}
