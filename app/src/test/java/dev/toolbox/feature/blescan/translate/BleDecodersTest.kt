package dev.toolbox.feature.blescan.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleDecodersTest {

    private fun facts(t: BleTranslation?) = t!!.facts.associate { it.label to it.value }

    private fun quantity(t: BleTranslation?, label: FactLabel) = facts(t)[label] as FactValue.Quantity

    // ── 快速配对 ──

    @Test
    fun `fast pair model id`() {
        val t = fastPair(bytes(0xAA, 0xBB, 0xCC))
        assertEquals(BleKind.FAST_PAIR, t!!.kind)
        val f = facts(t)
        assertEquals(FactValue.Text("0xAABBCC"), f[FactLabel.MODEL])
        assertEquals(FactValue.Code(ValueCode.NEEDS_NETWORK), f[FactLabel.MODEL_NAME])
        assertEquals(FactValue.Code(ValueCode.YES), f[FactLabel.PAIRING])
    }

    @Test
    fun `fast pair account data with battery`() {
        val t = fastPair(bytes(0x00, 0x40, 0x11, 0x22, 0x33, 0x44, 0x21, 0xA1, 0xB2, 0x33, 0xE4, 0x3C, 0x7F))
        val f = facts(t)
        assertEquals(FactValue.Level(100, true), f[FactLabel.LEFT])
        assertEquals(FactValue.Level(60, false), f[FactLabel.RIGHT])
        assertEquals(FactValue.Level(null, false), f[FactLabel.CASE])
        assertNull(f[FactLabel.PAIRING])
    }

    @Test
    fun `fast pair account data without battery or cut short`() {
        assertTrue(fastPair(bytes(0x00, 0x40, 0x11, 0x22, 0x33, 0x44))!!.facts.isEmpty())
        // 电量字段的长度超出末尾：停下，不抛
        assertTrue(fastPair(bytes(0x00, 0x33, 0xE4, 0x3C))!!.facts.isEmpty())
        assertNull(fastPair(bytes()))
    }

    // ── BTHome ──

    @Test
    fun `bthome temperature and humidity`() {
        val t = btHome(bytes(0x40, 0x02, 0xC4, 0x09, 0x03, 0xBF, 0x13))
        assertEquals(BleKind.BTHOME, t!!.kind)
        assertFalse(t.unreadable)
        val temp = quantity(t, FactLabel.TEMPERATURE)
        assertEquals(25.0, temp.value, 1e-9)
        assertEquals(2, temp.decimals)
        assertEquals(FactUnit.CELSIUS, temp.unit)
        assertEquals(50.55, quantity(t, FactLabel.HUMIDITY).value, 1e-9)
        assertEquals(FactUnit.PERCENT, quantity(t, FactLabel.HUMIDITY).unit)
    }

    @Test
    fun `bthome encrypted frame is recognised but unreadable`() {
        val t = btHome(bytes(0x41, 0x12, 0x34, 0x56))
        assertTrue(t!!.unreadable)
        assertTrue(t.facts.isEmpty())
    }

    @Test
    fun `bthome stops at an unknown object id`() {
        val t = btHome(bytes(0x40, 0x02, 0xC4, 0x09, 0xF0, 0x01))
        assertEquals(listOf(FactLabel.TEMPERATURE), t!!.facts.map { it.label })
    }

    @Test
    fun `bthome skips one byte binary objects it does not show`() {
        // 0x00 包编号、0x15 电量低、0x16 充电中都只是跳过，后面的电量照样读出
        val t = btHome(bytes(0x40, 0x00, 0x07, 0x15, 0x00, 0x16, 0x01, 0x2E, 0x37))
        assertEquals(FactValue.Quantity(55.0, 0, FactUnit.PERCENT), facts(t)[FactLabel.HUMIDITY])
    }

    @Test
    fun `bthome negative and scaled values`() {
        // −1.5 °C（0x45，×0.1）、电量 87 %、门开、气压 1013.25 hPa
        val t = btHome(bytes(0x40, 0x01, 0x57, 0x04, 0xCD, 0x8B, 0x01, 0x1A, 0x01, 0x45, 0xF1, 0xFF))
        val f = facts(t)
        assertEquals(FactValue.Level(87), f[FactLabel.BATTERY])
        assertEquals(1013.25, (f[FactLabel.PRESSURE] as FactValue.Quantity).value, 1e-9)
        assertEquals(FactValue.Code(ValueCode.OPEN), f[FactLabel.DOOR])
        assertEquals(-1.5, (f[FactLabel.TEMPERATURE] as FactValue.Quantity).value, 1e-9)
    }

    @Test
    fun `bthome other versions and truncated values`() {
        assertNull(btHome(bytes(0x00, 0x02, 0xC4, 0x09)))
        assertNull(btHome(bytes()))
        // 温度只剩一个字节：停下，不抛
        assertTrue(btHome(bytes(0x40, 0x02, 0xC4))!!.facts.isEmpty())
    }

    // ── 微软 ──

    @Test
    fun `swift pair with a display name`() {
        val t = microsoft(bytes(0x03, 0x00, 0x80, 0x4D, 0x6F, 0x75, 0x73, 0x65))
        assertEquals(BleKind.SWIFT_PAIR, t!!.kind)
        val f = facts(t)
        assertEquals(FactValue.Text("Mouse"), f[FactLabel.NAME])
        assertEquals(FactValue.Code(ValueCode.YES), f[FactLabel.PAIRING])
    }

    @Test
    fun `swift pair other sub scenarios do not decode a name`() {
        val t = microsoft(bytes(0x03, 0x01, 0x80, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66))
        assertNull(facts(t)[FactLabel.NAME])
        assertNull(microsoft(bytes(0x03, 0x00)))
        assertEquals(BleKind.WINDOWS_BEACON, microsoft(bytes(0x01, 0x09, 0x20))!!.kind)
        assertNull(microsoft(bytes(0x07)))
        assertNull(microsoft(bytes()))
    }

    // ── Eddystone ──

    @Test
    fun `eddystone url expands the scheme and suffixes`() {
        assertEquals("https://goo.gl.com", eddystoneUrl(bytes(0x10, 0xEB, 0x03, 0x67, 0x6F, 0x6F, 0x2E, 0x67, 0x6C, 0x07)))
        assertEquals("http://www.example.com/", eddystoneUrl(bytes(0x10, 0x00, 0x00, 0x65, 0x78, 0x61, 0x6D, 0x70, 0x6C, 0x65, 0x00)))
        val t = eddystone(bytes(0x10, 0xEB, 0x03, 0x67, 0x6F, 0x6F, 0x2E, 0x67, 0x6C, 0x07))
        assertEquals(FactValue.Text("https://goo.gl.com"), facts(t)[FactLabel.URL])
    }

    @Test
    fun `eddystone other frames and tracker frames`() {
        assertEquals(FactValue.Text("TLM"), facts(eddystone(bytes(0x20, 0x00)))[FactLabel.FRAME])
        assertNull(eddystone(bytes(0x40, 0x00)))
        assertNull(eddystone(bytes(0x41, 0x00)))
        assertNull(eddystone(bytes(0x10, 0x00)))
        assertNull(eddystone(bytes(0x10, 0x00, 0x09)))
        assertNull(eddystone(bytes()))
    }

    // ── 小米 ──

    @Test
    fun `mibeacon temperature and humidity after the mac`() {
        val mac = intArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val t = miBeacon(bytes(0x50, 0x20, 0xAA, 0x01, 0x12, *mac, 0x0D, 0x10, 0x04, 0xFE, 0x00, 0xE0, 0x01))
        assertEquals(BleKind.MIBEACON, t!!.kind)
        assertFalse(t.unreadable)
        val f = facts(t)
        assertEquals(FactValue.Text("0x01AA"), f[FactLabel.PRODUCT_ID])
        assertEquals(25.4, (f[FactLabel.TEMPERATURE] as FactValue.Quantity).value, 1e-9)
        assertEquals(48.0, (f[FactLabel.HUMIDITY] as FactValue.Quantity).value, 1e-9)
    }

    @Test
    fun `mibeacon encrypted or without objects only gives the product id`() {
        val encrypted = miBeacon(bytes(0x58, 0x30, 0x5B, 0x05, 0x01, 0x11, 0x22, 0x33))
        assertTrue(encrypted!!.unreadable)
        assertEquals(listOf(FactLabel.PRODUCT_ID), encrypted.facts.map { it.label })
        val bare = miBeacon(bytes(0x10, 0x20, 0x5B, 0x05, 0x01))
        assertEquals(listOf(FactLabel.PRODUCT_ID), bare!!.facts.map { it.label })
        // 说有地址和对象、实际被截断：只有产品编号，不抛
        assertEquals(listOf(FactLabel.PRODUCT_ID), miBeacon(bytes(0x50, 0x20, 0x5B, 0x05, 0x01))!!.facts.map { it.label })
        assertNull(miBeacon(bytes(0x50, 0x20, 0x5B)))
    }

    // ── 其余 ──

    @Test
    fun `remote id exposure and test adverts`() {
        val drone = remoteId(bytes(0x0D, 0x01, 0x02))
        assertEquals(BleKind.REMOTE_ID, drone!!.kind)
        assertEquals(FactValue.Code(ValueCode.SEE_DRONE_ID), facts(drone)[FactLabel.DETAILS])
        assertNull(remoteId(bytes(0x0C)))
        assertNull(remoteId(bytes()))
        assertEquals(BleKind.EXPOSURE, exposureNotification().kind)
        val test = testAdvert(bytes(0xDE, 0xAD, 0xBE, 0xEF))
        assertEquals(TEST_ADVERT_TITLE, test.title)
        assertEquals(FactValue.Text("DE AD BE EF"), facts(test)[FactLabel.DATA])
        assertTrue(testAdvert(bytes()).facts.isEmpty())
    }

    @Test
    fun `decimals are formatted the same everywhere`() {
        assertEquals("25.00", formatDecimal(25.0, 2))
        assertEquals("−1.5", formatDecimal(-1.5, 1))
        assertEquals("0.0", formatDecimal(-0.04, 1))
        assertEquals("1013.25", formatDecimal(1013.25, 2))
        assertEquals("−59", formatDecimal(-59.0, 0))
        assertNotNull(formatDecimal(1e9, 3))
    }
}
