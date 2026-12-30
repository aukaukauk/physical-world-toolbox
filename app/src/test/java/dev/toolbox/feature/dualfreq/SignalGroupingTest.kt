package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.RawConstellation
import dev.toolbox.core.source.gnss.bandOf
import dev.toolbox.core.source.gnss.dualFrequencyCount
import dev.toolbox.core.source.gnss.rowKey
import dev.toolbox.core.source.gnss.sortedByCn0
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class SignalGroupingTest {
    @Test fun `source grouping and ordering preserve ties across satellites and unknown bands`() {
        val random = Random(49)
        val targets = listOf(Fx.L1_HZ, Fx.L5_HZ, 0.0, 1811.0e6, 1227.60e6, 1207.14e6, 1561.098e6)
        for (size in 0..150) {
            val signals = List(size) { i ->
                val con = if (i % 4 == 1) 140 else if (i % 3 == 0) RawConstellation.GALILEO else RawConstellation.GPS
                Fx.obs(con, i % 11, targets.random(random), i.toDouble(), cn0 = random.nextInt(34, 39).toDouble())
            }
            val expected = signals.groupBy { it.constellationType to it.svid }.count { (_, rows) ->
                rows.map { bandOf(it.constellationType, it.carrierFrequencyHz) }.distinct().size >= 2
            }
            assertEquals(expected, dualFrequencyCount(signals))
            val order = signals.sortedWith(compareByDescending<GnssObservation> { it.cn0DbHz }
                .thenBy { it.rowKey() })
            assertEquals(order, sortedByCn0(signals))
        }
    }

    @Test fun `range and phase can come from different codes and paired rows stay sorted`() {
        fun signal(sat: Int, f: Double, adr: Double, code: String, range: Double?, power: Double) =
            Fx.obs(RawConstellation.GPS, sat, f, adr, pr = range, cn0 = power, codeType = code)
        val data = listOf(22, 1, 13).flatMap { id ->
            listOf(
                signal(id, Fx.L1_HZ, 99.0, "I", null, 50.0),
                signal(id, Fx.L1_HZ, 100.0, "Q", 1000.0, 40.0),
                signal(id, Fx.L5_HZ, 99.5, "I", 1003.0, 40.0),
                signal(id, Fx.L5_HZ, 90.0, "Q", 1002.0, 40.0),
            )
        }
        val pairs = DualPairer().pairs(data)
        assertEquals(listOf(1, 13, 22), pairs.map { it.svid })
        for (pair in pairs) {
            assertEquals(3.0, pair.gfCodeMeters, 0.0)
            assertEquals(-0.5, pair.gfPhaseMeters!!, 0.0)
        }
    }
}
