package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.RawConstellation
import dev.toolbox.core.source.gnss.RawState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualFreqMathTest {

    private val e5aHz = 1176.45e6

    @Test
    fun `constants match the published values`() {
        assertEquals(7.7637, DualFreqMath.TECU_PER_METER, 1e-3)
        assertEquals(1.79327, DualFreqMath.GAMMA, 1e-5)
    }

    @Test
    fun `one meter of code difference is about eight TECU and 1_26 m of L1 delay`() {
        assertEquals(7.76, DualFreqMath.tecu(1.0), 1e-2)
        assertEquals(1.2606, DualFreqMath.l1DelayMeters(1.0), 1e-4)
    }

    @Test
    fun `a GPS satellite with L1 and L5 makes one pair`() {
        val pairs = dualPairs(
            listOf(
                Fx.obs(RawConstellation.GPS, 5, Fx.L1_HZ, adr = 100.0, pr = 2.10e7),
                Fx.obs(RawConstellation.GPS, 5, Fx.L5_HZ, adr = 98.5, pr = 2.10e7 + 3.0),
            ),
        )
        assertEquals(1, pairs.size)
        val p = pairs[0]
        assertEquals("L1", p.lowBand)
        assertEquals("L5", p.highBand)
        assertEquals(3.0, p.gfCodeMeters, 1e-6)
        assertEquals(1.5, p.gfPhaseMeters!!, 1e-9)
    }

    @Test
    fun `L1 alone is not a pair`() {
        val pairs = dualPairs(listOf(Fx.obs(RawConstellation.GPS, 5, Fx.L1_HZ, adr = 1.0)))
        assertTrue(pairs.isEmpty())
    }

    @Test
    fun `Galileo E1 and E5a pair up`() {
        val pairs = dualPairs(
            listOf(
                Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 0.0),
                Fx.obs(RawConstellation.GALILEO, 11, e5aHz, adr = 0.0),
            ),
        )
        assertEquals(listOf("E1" to "E5a"), pairs.map { it.lowBand to it.highBand })
    }

    @Test
    fun `I and Q duplicates keep the stronger one`() {
        val pairs = dualPairs(
            listOf(
                Fx.obs(RawConstellation.GPS, 7, Fx.L1_HZ, adr = 0.0, pr = 2.0e7),
                Fx.obs(RawConstellation.GPS, 7, Fx.L5_HZ, adr = 0.0, pr = 2.0e7 + 9.0, cn0 = 30.0, codeType = "I"),
                Fx.obs(RawConstellation.GPS, 7, Fx.L5_HZ, adr = 0.0, pr = 2.0e7 + 4.0, cn0 = 42.0, codeType = "Q"),
            ),
        )
        assertEquals(4.0, pairs.single().gfCodeMeters, 1e-6)
    }

    @Test
    fun `when the chosen channel drops the phase difference breaks instead of switching`() {
        val pairer = DualPairer()
        fun observations(withB: Boolean) = listOfNotNull(
            Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 100.0, cn0 = 45.0, codeType = "B").takeIf { withB },
            Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 100.0476, cn0 = 40.0, codeType = "C"),
            Fx.obs(RawConstellation.GALILEO, 11, e5aHz, adr = 50.0, codeType = "Q"),
        )
        assertEquals(50.0, pairer.pairs(observations(withB = true)).single().gfPhaseMeters!!, 1e-9)
        val dropped = pairer.pairs(observations(withB = false)).single()
        assertNull("选定的那一路缺了：断开，不换成另一路", dropped.gfPhaseMeters)
        // 断开以后重新挑，从此跟着 C；B 回来了也不换回去
        assertEquals(50.0476, pairer.pairs(observations(withB = false)).single().gfPhaseMeters!!, 1e-9)
        assertEquals(50.0476, pairer.pairs(observations(withB = true)).single().gfPhaseMeters!!, 1e-9)
    }

    @Test
    fun `phase difference is missing when either carrier phase is not usable`() {
        val pairs = dualPairs(
            listOf(
                Fx.obs(RawConstellation.GPS, 9, Fx.L1_HZ, adr = 10.0),
                Fx.obs(RawConstellation.GPS, 9, Fx.L5_HZ, adr = 9.0, adrState = RawState.ADR_VALID or RawState.ADR_CYCLE_SLIP),
            ),
        )
        assertNull(pairs.single().gfPhaseMeters)
    }

    @Test
    fun `a missing pseudorange drops the pair`() {
        val pairs = dualPairs(
            listOf(
                Fx.obs(RawConstellation.GPS, 9, Fx.L1_HZ, adr = 10.0),
                Fx.obs(RawConstellation.GPS, 9, Fx.L5_HZ, adr = 9.0, pr = null),
            ),
        )
        assertTrue(pairs.isEmpty())
    }

    @Test
    fun `satellite keys separate constellations`() {
        assertEquals(1012, satelliteKey(RawConstellation.GPS, 12))
        assertEquals(6012, satelliteKey(RawConstellation.GALILEO, 12))
    }
}
