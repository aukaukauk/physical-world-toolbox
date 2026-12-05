package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.bleUuid16
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackersTest {

    @Test
    fun `apple find my separated frame`() {
        val s = trackerOf(appleAd(0x12, 0x19, 0x10, *zeros(24)))!!
        assertEquals(TrackerNetwork.APPLE_FIND_MY, s.network)
        assertEquals(TrackerState.SEPARATED, s.state)
        assertEquals(AppleKind.AIRTAG, s.appleKind)
        assertEquals(TrackerBattery.FULL, s.battery)
        assertEquals("AirTag", trackerTitle(s))
    }

    @Test
    fun `apple status byte gives kind and battery`() {
        val s = trackerOf(appleAd(0x12, 0x19, 0xB0, *zeros(24)))!!
        assertEquals(AppleKind.AIRPODS, s.appleKind)
        assertEquals(TrackerBattery.LOW, s.battery)
        val offline = trackerOf(appleAd(0x12, 0x19, 0xC0, *zeros(24)))!!
        assertEquals(AppleKind.DEVICE, offline.appleKind)
        assertEquals(TrackerBattery.CRITICAL, offline.battery)
    }

    @Test
    fun `apple short frame is near the owner`() {
        val s = trackerOf(appleAd(0x12, 0x02, 0x24, 0x00))!!
        assertEquals(TrackerState.NEAR_OWNER, s.state)
        assertEquals(AppleKind.ACCESSORY, s.appleKind)
        assertEquals(TrackerState.UNKNOWN, trackerOf(appleAd(0x12, 0x03, 0x24, 0x00, 0x00))!!.state)
    }

    @Test
    fun `find my after another message is still found`() {
        val s = trackerOf(appleAd(0x10, 0x05, 0x01, 0x18, 0x2C, 0x5A, 0x11, 0x12, 0x02, 0x24, 0x00))
        assertEquals(TrackerState.NEAR_OWNER, s!!.state)
    }

    @Test
    fun `ibeacon is not a tracker`() {
        assertNull(trackerOf(appleAd(0x02, 0x15, *zeros(21))))
    }

    @Test
    fun `find hub frames on the eddystone uuid`() {
        val separated = trackerOf(serviceAd(0xFEAA, 0x41, *zeros(20)))!!
        assertEquals(TrackerNetwork.GOOGLE_FIND_HUB, separated.network)
        assertEquals(TrackerState.SEPARATED, separated.state)
        assertEquals(TrackerState.UNKNOWN, trackerOf(serviceAd(0xFEAA, 0x40, *zeros(20)))!!.state)
        assertNull(trackerOf(serviceAd(0xFEAA, 0x00, *zeros(17))))
        assertNull(trackerOf(serviceAd(0xFEAA, 0x10, 0xEB, 0x03)))
        assertNull(trackerOf(serviceAd(0xFEAA)))
    }

    @Test
    fun `dult network id and owner bit`() {
        val separated = trackerOf(serviceAd(0xFCB2, 0x01, 0x00))!!
        assertEquals(TrackerNetwork.DULT, separated.network)
        assertEquals(TrackerState.SEPARATED, separated.state)
        assertEquals(1, separated.networkId)
        assertEquals(TrackerState.NEAR_OWNER, trackerOf(serviceAd(0xFCB2, 0x02, 0x01))!!.state)
        assertNull(trackerOf(serviceAd(0xFCB2, 0x01)))
    }

    @Test
    fun `smarttag state from the low three bits`() {
        fun state(b: Int) = trackerOf(serviceAd(0xFD5A, b))!!.state
        assertEquals(TrackerState.SEPARATED, state(0x13))
        assertEquals(TrackerState.SEPARATED, state(0x12))
        assertEquals(TrackerState.UNKNOWN, state(0x11))
        assertEquals(TrackerState.NEAR_OWNER, state(0x15))
        assertEquals(TrackerState.UNKNOWN, state(0x10))
        assertNull(trackerOf(serviceAd(0xFD5A)))
    }

    @Test
    fun `tile chipolo and pebblebee by service uuid only`() {
        val tile = trackerOf(BleAdData(serviceUuids = listOf(bleUuid16(0xFEED))))!!
        assertEquals(TrackerNetwork.TILE, tile.network)
        assertEquals(TrackerState.UNKNOWN, tile.state)
        assertEquals(TrackerNetwork.CHIPOLO, trackerOf(serviceAd(0xFE33, 0x01))!!.network)
        assertEquals(TrackerNetwork.PEBBLEBEE, trackerOf(BleAdData(serviceUuids = listOf(bleUuid16(0xFA25))))!!.network)
    }

    @Test
    fun `ordinary devices are not trackers`() {
        assertNull(trackerOf(BleAdData(localName = "手环", serviceUuids = listOf(bleUuid16(0x180D)))))
        assertNull(trackerOf(BleAdData()))
        assertNull(trackerOf(appleAd(0x12)))
    }
}
