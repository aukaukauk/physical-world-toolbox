package dev.toolbox.feature.beacon

import dev.toolbox.core.bleperipheral.encodeBleAdvertising
import dev.toolbox.core.bleperipheral.legacyAdvertisingSize
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.EddystoneFrame
import dev.toolbox.core.source.bluetooth.IBeacon
import dev.toolbox.core.source.bluetooth.eddystoneFrameOf
import dev.toolbox.core.source.bluetooth.iBeaconOf
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconFormatsTest {

    private val uuid = "01234567-89AB-CDEF-0123-456789ABCDEF"

    @Test
    fun `iBeacon data is laid out byte by byte`() {
        val m = iBeaconData(uuid, 258, 65534, -59)
        assertEquals(COMPANY_APPLE, m.companyId)
        assertEquals(
            "02 15 01 23 45 67 89 AB CD EF 01 23 45 67 89 AB CD EF 01 02 FF FE C5",
            m.data.hex(),
        )
    }

    @Test
    fun `iBeacon encoding and the existing decoder are inverses`() {
        assertEquals(IBeacon(uuid, 258, 65534, -59), iBeaconOf(iBeaconData(uuid, 258, 65534, -59)))
        assertEquals(IBeacon(uuid, 0, 0, -100), iBeaconOf(iBeaconData(uuid, 0, 0, -100)))
    }

    @Test
    fun `lower case uuid without hyphens gives the same bytes`() {
        assertEquals(
            iBeaconData(uuid, 258, 65534, -59),
            iBeaconData("0123456789abcdef0123456789abcdef", 258, 65534, -59),
        )
    }

    @Test
    fun `Eddystone UID frame carries the 0 m power and two reserved bytes`() {
        val s = eddystoneUid("00112233445566778899", "AABBCCDDEEFF", -59)
        assertEquals(EDDYSTONE_UUID, s.uuid)
        assertEquals(20, s.data.size)
        assertEquals("00 EE", s.data.slice(0, 2).hex())
        assertEquals("00 11 22 33 44 55 66 77 88 99", s.data.slice(2, 12).hex())
        assertEquals("AA BB CC DD EE FF", s.data.slice(12, 18).hex())
        assertEquals("00 00", s.data.slice(18).hex())
        assertEquals(EddystoneFrame.UID, eddystoneFrameOf(s))
    }

    @Test
    fun `Eddystone power is 1 m power plus 41 clamped`() {
        assertEquals(-18, eddystoneTxPower(-59))
        assertEquals(-59, eddystoneTxPower(-100))
        assertEquals(20, eddystoneTxPower(-20))
        assertEquals(-100, eddystoneTxPower(-200))
    }

    @Test
    fun `whole advertisements survive a round trip through the scanner's parser`() {
        val ads = listOf(
            iBeaconAd(uuid, 1, 2, -59),
            eddystoneAd("00112233445566778899", "AABBCCDDEEFF", -59),
            customAd(0xFFFF, byteArrayOf(0x3A, 0x9F.toByte(), 0x11, 0xC0.toByte())),
        )
        for (ad in ads) {
            val parsed = parseBleAdvertising(encodeBleAdvertising(ad))!!
            assertEquals(ad.serviceUuids, parsed.serviceUuids)
            assertEquals(ad.serviceData, parsed.serviceData)
            assertEquals(ad.manufacturerData, parsed.manufacturerData)
        }
        assertEquals(27, legacyAdvertisingSize(ads[0], connectable = false))
        assertEquals(28, legacyAdvertisingSize(ads[1], connectable = false))
        assertEquals(8, legacyAdvertisingSize(ads[2], connectable = false))
    }

    @Test
    fun `hex parsing ignores spaces and hyphens and rejects odd or bad digits`() {
        assertArrayEquals(byteArrayOf(0x01, 0xAB.toByte()), parseHex("01 ab"))
        assertArrayEquals(byteArrayOf(0x01, 0xAB.toByte()), parseHex("01-AB"))
        assertArrayEquals(ByteArray(0), parseHex(""))
        assertNull(parseHex("0G"))
        assertNull(parseHex("123"))
        assertNull(parseHexExact("0011", 3))
    }

    @Test
    fun `guard blocks the companies whose phones pop up pairing sheets`() {
        listOf(0x004C, 0x0006, 0x0075, 0x00E0, 0x038F).forEach { assertTrue(it.toString(16), BeaconGuard.blocked(it)) }
        listOf(COMPANY_TEST, 0x0059, 0x0000).forEach { assertFalse(it.toString(16), BeaconGuard.blocked(it)) }
    }
}
