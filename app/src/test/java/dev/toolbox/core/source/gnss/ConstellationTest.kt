package dev.toolbox.core.source.gnss

import android.location.GnssStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ConstellationTest {
    @Test
    fun mapsFourMainConstellationsAndGroupsTheRest() {
        assertEquals(Constellation.GPS, constellationOf(GnssStatus.CONSTELLATION_GPS))
        assertEquals(Constellation.BEIDOU, constellationOf(GnssStatus.CONSTELLATION_BEIDOU))
        assertEquals(Constellation.GALILEO, constellationOf(GnssStatus.CONSTELLATION_GALILEO))
        assertEquals(Constellation.GLONASS, constellationOf(GnssStatus.CONSTELLATION_GLONASS))
        for (other in listOf(
            GnssStatus.CONSTELLATION_QZSS,
            GnssStatus.CONSTELLATION_IRNSS,
            GnssStatus.CONSTELLATION_SBAS,
            GnssStatus.CONSTELLATION_UNKNOWN,
            99,
        )) {
            assertEquals(Constellation.OTHER, constellationOf(other))
        }
    }
}
