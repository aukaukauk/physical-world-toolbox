package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.feature.blescan.BLE_KIND_GROUPS
import dev.toolbox.feature.blescan.BleFilter
import dev.toolbox.feature.blescan.matchesFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleTranslationTest {

    private fun device(address: String, ad: BleAdData?) = BleDevice(address, null, -60f, true, 0L, advertising = ad)

    private val airPodsBytes = intArrayOf(0x07, 0x19, 0x01, 0x0E, 0x20, 0x2B, 0x99, 0x8F, 0x01, 0x00, 0x00, *zeros(16))
    private val airPods = device("00:00:00:00:00:01", appleAd(*airPodsBytes))
    private val sensor = device("00:00:00:00:00:02", serviceAd(0xFCD2, 0x40, 0x02, 0xC4, 0x09))
    private val tag = device("00:00:00:00:00:03", appleAd(0x12, 0x19, 0x10, *zeros(24)))
    private val plain = device("00:00:00:00:00:04", BleAdData(localName = "电视"))
    private val all = listOf(airPods, sensor, tag, plain)

    @Test
    fun `tracker comes first when apple data also has other messages`() {
        val t = translate(appleAd(0x10, 0x05, 0x01, 0x18, 0x2C, 0x5A, 0x11, 0x12, 0x19, 0x10, *zeros(24)))
        assertEquals(listOf(BleKind.TRACKER, BleKind.APPLE_DEVICE), t.map { it.kind })
        assertEquals("AirTag", t[0].title)
        val state = t[0].facts.first { it.label == FactLabel.STATE }
        assertEquals(FactValue.Code(ValueCode.SEPARATED), state.value)
        assertTrue(state.inRow)
    }

    @Test
    fun `results follow kind order and the same kind is kept once`() {
        val ad = BleAdData(
            manufacturerData = listOf(BleManufacturerData(0x004C, bytes(*airPodsBytes))),
            serviceData = listOf(
                BleServiceData(bleUuid16(0xFCD2), bytes(0x40, 0x01, 0x50)),
                BleServiceData(bleUuid16(0xFE2C), bytes(0xAA, 0xBB, 0xCC)),
            ),
        )
        assertEquals(listOf(BleKind.AIRPODS, BleKind.FAST_PAIR, BleKind.BTHOME), translate(ad).map { it.kind })
        val twice = BleAdData(serviceData = listOf(BleServiceData(bleUuid16(0xFE2C), bytes(0xAA, 0xBB, 0xCC))), serviceUuids = emptyList())
        assertEquals(1, translate(twice.copy(serviceData = twice.serviceData + twice.serviceData)).size)
    }

    @Test
    fun `empty or unknown adverts translate to nothing`() {
        assertTrue(translate(device("a", null)).isEmpty())
        assertTrue(translate(BleAdData()).isEmpty())
        assertTrue(translate(plain).isEmpty())
        assertTrue(translate(BleAdData(manufacturerData = listOf(BleManufacturerData(0x7FFF, bytes(1, 2))))).isEmpty())
        // 32 位、128 位的服务数据不分派
        assertTrue(translate(BleAdData(serviceData = listOf(BleServiceData(bleUuid16(0x1FE2C), bytes(0xAA, 0xBB, 0xCC))))).isEmpty())
    }

    @Test
    fun `broken data never throws`() {
        val junk = listOf(
            appleAd(0x07),
            appleAd(0x07, 0x19, 0x01),
            appleAd(0x12, 0x00),
            serviceAd(0xFCD2),
            serviceAd(0xFCD2, 0x40, 0x04, 0x01),
            serviceAd(0xFE95, 0x40),
            serviceAd(0xFE2C, 0x00, 0xF3),
            serviceAd(0xFEAA, 0x10),
            BleAdData(manufacturerData = listOf(BleManufacturerData(0x0006, bytes(0x03)))),
        )
        for (ad in junk) translate(ad)
    }

    @Test
    fun `test company id is a test advert`() {
        val t = translate(BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, bytes(1, 2, 3, 4)))))
        assertEquals(listOf(BleKind.TEST_ADVERT), t.map { it.kind })
    }

    @Test
    fun `group filter keeps only that group`() {
        fun only(group: BleKindGroup) = all.filter { matchesFilter(it, BleFilter(group = group)) }
        assertEquals(listOf(airPods), only(BleKindGroup.AUDIO))
        assertEquals(listOf(sensor), only(BleKindGroup.SENSOR))
        assertEquals(listOf(tag), only(BleKindGroup.TRACKER))
        assertEquals(all, all.filter { matchesFilter(it, BleFilter()) })
        assertTrue(BleFilter(group = BleKindGroup.AUDIO).isActive)
        assertFalse(BleFilter().isActive)
        assertEquals(listOf(null, BleKindGroup.AUDIO, BleKindGroup.TRACKER, BleKindGroup.SENSOR), BLE_KIND_GROUPS)
    }

    @Test
    fun `search matches translated names and kind keywords`() {
        fun hits(q: String) = all.filter { matchesFilter(it, BleFilter(query = q)) }
        assertEquals(listOf(airPods), hits("airpods"))
        assertEquals(listOf(sensor), hits("BTHome"))
        assertEquals(listOf(tag), hits("airtag"))
        assertEquals(listOf(tag), hits("tracker"))
        // 搜索和种类一起用：两条都要满足
        assertTrue(all.none { matchesFilter(it, BleFilter(query = "airpods", group = BleKindGroup.SENSOR)) })
    }

    @Test
    fun `keywords list names and kinds`() {
        assertEquals(listOf("AirPods Pro", "airpods"), translationKeywords(translate(airPods)))
    }
}
