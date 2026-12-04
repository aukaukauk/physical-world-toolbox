package dev.toolbox.core.source.gnss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RinexCodesTest {
    private fun obs(type: Int, svid: Int, hz: Double?, code: String? = null) =
        GnssObservation(type, svid, hz, 40.0, 0.0, 0, codeType = code)

    private fun code(type: Int, svid: Int, hz: Double?, code: String? = null): String {
        val m = rinexSignalOf(obs(type, svid, hz, code))
        return (m as RinexMapping.Ok).signal.let { "${it.satellite} ${it.code}" }
    }

    private fun skip(type: Int, svid: Int, hz: Double?, code: String? = null): RinexSkip? =
        (rinexSignalOf(obs(type, svid, hz, code)) as? RinexMapping.Skip)?.reason

    @Test fun bandAndCodeTypeGiveObservationCodes() {
        // 不报码型时用各频点最常见的那一路
        assertEquals("G05 1C", code(RawConstellation.GPS, 5, 1575.42e6))
        assertEquals("G05 5Q", code(RawConstellation.GPS, 5, 1176.45e6))
        assertEquals("G05 5I", code(RawConstellation.GPS, 5, 1176.45e6, "I"))
        assertEquals("G05 5X", code(RawConstellation.GPS, 5, 1176.45e6, "x"))
        assertEquals("G05 2L", code(RawConstellation.GPS, 5, 1227.60e6))
        assertEquals("E11 1C", code(RawConstellation.GALILEO, 11, 1575.42e6))
        assertEquals("E11 1B", code(RawConstellation.GALILEO, 11, 1575.42e6, "B"))
        assertEquals("E11 5Q", code(RawConstellation.GALILEO, 11, 1176.45e6))
        assertEquals("E11 7Q", code(RawConstellation.GALILEO, 11, 1207.14e6))
        assertEquals("C23 2I", code(RawConstellation.BEIDOU, 23, 1561.098e6))
        assertEquals("C23 1P", code(RawConstellation.BEIDOU, 23, 1575.42e6))
        assertEquals("C23 5P", code(RawConstellation.BEIDOU, 23, 1176.45e6))
        assertEquals("C23 7I", code(RawConstellation.BEIDOU, 23, 1207.14e6))
        assertEquals("C23 6I", code(RawConstellation.BEIDOU, 23, 1268.52e6))
        assertEquals("J02 1C", code(RawConstellation.QZSS, 194, 1575.42e6))
        assertEquals("J02 5Q", code(RawConstellation.QZSS, 194, 1176.45e6))
        assertEquals("I03 5A", code(RawConstellation.IRNSS, 3, 1176.45e6))
        assertEquals("S31 1C", code(RawConstellation.SBAS, 131, 1575.42e6))
        // 没报频率：这个星座最常用的频点
        assertEquals("G05 1C", code(RawConstellation.GPS, 5, null))
        assertEquals("C23 2I", code(RawConstellation.BEIDOU, 23, null))
    }

    @Test fun unsupportedCodesBandsAndSatellitesAreSkipped() {
        // GPS L1 不会有 I / Q 支路
        assertEquals(RinexSkip.UNKNOWN_CODE, skip(RawConstellation.GPS, 5, 1575.42e6, "Q"))
        assertEquals(RinexSkip.UNKNOWN_CODE, skip(RawConstellation.GPS, 5, 1575.42e6, "CC"))
        assertEquals(RinexSkip.UNKNOWN_BAND, skip(RawConstellation.GPS, 5, 1561.098e6))
        assertEquals(RinexSkip.UNKNOWN_SATELLITE, skip(RawConstellation.QZSS, 150, 1575.42e6))
        assertEquals(RinexSkip.UNKNOWN_SATELLITE, skip(RawConstellation.SBAS, 200, 1575.42e6))
        assertEquals(RinexSkip.UNKNOWN_SATELLITE, skip(0, 5, 1575.42e6))
    }

    @Test fun glonassSlotsChannelsAndUnknownSlots() {
        // k = +1：1602 + 0.5625 MHz
        val m = rinexSignalOf(obs(RawConstellation.GLONASS, 9, 1602.5625e6)) as RinexMapping.Ok
        assertEquals("R09", m.signal.satellite)
        assertEquals("1C", m.signal.code)
        assertEquals(1, m.signal.glonassChannel)
        assertEquals(-7, glonassChannelOf((1602.0 - 7 * 0.5625) * 1e6))
        assertEquals(6, glonassChannelOf((1246.0 + 6 * 0.4375) * 1e6))
        assertNull(glonassChannelOf(1602.3e6))
        assertNull(glonassChannelOf(null))
        // svid 93–106：只知道频道号（93 + k + 7），不知道轨位号
        for (svid in listOf(93, 100, 106)) assertEquals(RinexSkip.GLONASS_UNKNOWN_SLOT, skip(RawConstellation.GLONASS, svid, 1602.0e6))
        assertEquals(RinexSkip.UNKNOWN_SATELLITE, skip(RawConstellation.GLONASS, 107, 1602.0e6))
        // 没报频率：当 G1，但不知道波长和频道
        val noHz = rinexSignalOf(obs(RawConstellation.GLONASS, 9, null)) as RinexMapping.Ok
        assertEquals("1C", noHz.signal.code)
        assertNull(noHz.signal.frequencyHz)
        assertNull(noHz.signal.glonassChannel)
    }

    @Test fun phaseShiftsFollowTableA23() {
        assertEquals(0.0, phaseShiftCycles('G', "1C")!!, 0.0)
        assertEquals(-0.25, phaseShiftCycles('G', "5Q")!!, 0.0)
        assertEquals(0.0, phaseShiftCycles('G', "5I")!!, 0.0)
        assertEquals(-0.25, phaseShiftCycles('G', "2L")!!, 0.0)
        assertEquals(0.5, phaseShiftCycles('E', "1C")!!, 0.0)
        assertEquals(-0.25, phaseShiftCycles('E', "5Q")!!, 0.0)
        assertEquals(0.0, phaseShiftCycles('C', "2I")!!, 0.0)
        assertEquals(0.0, phaseShiftCycles('R', "1C")!!, 0.0)
        // 修正量取决于实现的：不写相位
        assertNull(phaseShiftCycles('C', "5P"))
        assertNull(phaseShiftCycles('C', "1P"))
        assertNull(phaseShiftCycles('E', "1X"))
        assertNull(phaseShiftCycles('S', "5Q"))
    }

    @Test fun strengthIndicatorFromCn0() {
        assertEquals(0, signalStrengthIndicator(0.0))
        assertEquals(0, signalStrengthIndicator(Double.NaN))
        assertEquals(1, signalStrengthIndicator(5.0))
        assertEquals(6, signalStrengthIndicator(36.0))
        assertEquals(7, signalStrengthIndicator(45.5))
        assertEquals(9, signalStrengthIndicator(60.0))
    }
}
