package dev.toolbox.feature.integrity

import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssObservation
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
    fun `one ordered top five feeds both the detector and the display`() {
        val rng = kotlin.random.Random(99)
        for (n in 0..160) {
            val data = List(n) { i -> sat(i, if (i % 3 == 0) 40f else rng.nextFloat() * 60f) }
            val reference = data.map { it.cn0DbHz.toDouble() }.sortedDescending().take(5)
            val both = IntegrityMath.strongest(data)
            assertEquals((reference.sum() + (5 - reference.size) * 10.0) / 5, both.forDetection, 0.0)
            assertEquals(reference.takeIf { it.isNotEmpty() }?.average(), both.forDisplay)
        }
    }

    @Test
    fun median() {
        assertEquals(3.0, IntegrityMath.median(listOf(5.0, 1.0, 3.0))!!, 1e-9)
        assertEquals(2.5, IntegrityMath.median(listOf(4.0, 1.0, 3.0, 2.0))!!, 1e-9)
        assertNull(IntegrityMath.median(emptyList()))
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
    fun `agcL5 reads the epoch list from Android 13 on`() {
        val agc = listOf(
            GnssAgc(1, 1_575.42e6, -1.0),
            GnssAgc(1, 1_176.45e6, -3.0),
            GnssAgc(6, 1_176.45e6, -5.0),
        )
        // 有 GPS 的就只取 GPS 的
        assertEquals(-3.0, IntegrityMath.agcL5Db(agc, emptyList())!!, 1e-9)
        // 没有 GPS 时取这一档上其他星座的
        assertEquals(-5.0, IntegrityMath.agcL5Db(listOf(GnssAgc(6, 1_176.45e6, -5.0)), emptyList())!!, 1e-9)
        assertNull(IntegrityMath.agcL5Db(listOf(GnssAgc(1, 1_575.42e6, -1.0)), emptyList()))
    }

    @Test
    fun `agcL5 falls back to per-observation values before Android 13`() {
        fun obs(svid: Int, hz: Double, agc: Double?) = GnssObservation(1, svid, hz, 40.0, 0.0, 0, agcDb = agc)
        val observations = listOf(obs(1, 1_575.42e6, -1.0), obs(2, 1_176.45e6, -2.0), obs(3, 1_176.45e6, -4.0))
        assertEquals(-3.0, IntegrityMath.agcL5Db(emptyList(), observations)!!, 1e-9)
        assertNull(IntegrityMath.agcL5Db(emptyList(), listOf(obs(1, 1_176.45e6, null))))
    }

    @Test
    fun formats() {
        assertEquals("−2.1", IntegrityMath.formatDb(-2.1))
        assertEquals("1.4", IntegrityMath.formatDb(1.4))
        assertEquals("+0.3", IntegrityMath.formatDelta(0.3))
        assertEquals("−0.3", IntegrityMath.formatDelta(-0.3))
        assertEquals("0.0", IntegrityMath.formatDelta(-0.04))
        assertEquals("5.0", IntegrityMath.formatDrop(-5.0))
        assertEquals("41", IntegrityMath.formatCn0(41.2))
        assertEquals("37", IntegrityMath.formatSeconds(37.0))
        assertEquals("2.0", IntegrityMath.formatSeconds(2.0))
        assertEquals("1.5", IntegrityMath.formatKilometers(1.5))
        assertEquals("12", IntegrityMath.formatKilometers(12.3))
    }
}
