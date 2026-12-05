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
import org.junit.Assert.assertNull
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
    fun `offline apple devices on find my are not trackers`() {
        val mac = device("00:00:00:00:00:05", appleAd(0x12, 0x19, 0x00, *zeros(24)))
        val t = translate(mac)
        assertEquals(listOf(BleKind.APPLE_DEVICE), t.map { it.kind })
        assertEquals("离线的苹果设备", t[0].title)
        val state = t[0].facts.single()
        assertEquals(FactLabel.STATE, state.label)
        assertEquals(FactValue.Code(ValueCode.SEPARATED), state.value)
        assertFalse(state.inRow)
        assertFalse(matchesFilter(mac, BleFilter(group = BleKindGroup.TRACKER)))
        assertTrue(matchesFilter(mac, BleFilter(group = BleKindGroup.OTHER)))
        // 同一段帧里状态字节说是 AirTag 的，照样是跟踪器
        assertEquals(listOf(BleKind.TRACKER), translate(tag).map { it.kind })
    }

    /*
     * 截断的输入直接喂给各个解码函数，不经过 translate 和 trackerOf 外面的 runCatching：
     * 长度检查改坏了，这里会抛出来，而不是被兜底吞掉、静默地认不出。
     */

    @Test
    fun `truncated apple data decodes to nothing without throwing`() {
        assertTrue(appleTranslations(bytes()).isEmpty())
        assertTrue(appleTranslations(bytes(0x07)).isEmpty())
        // 长度字节超出包尾
        assertTrue(appleTranslations(bytes(0x07, 0x19, 0x01)).isEmpty())
        // 耳机消息本身太短
        assertTrue(appleTranslations(bytes(0x07, 0x03, 0x01, 0x0E, 0x20)).isEmpty())
        // 类型是 iBeacon、长度不对
        assertTrue(appleTranslations(bytes(0x02, 0x03, 0x01, 0x02, 0x03)).isEmpty())
    }

    @Test
    fun `truncated service data decodes to null or no facts without throwing`() {
        assertNull(btHome(bytes()))
        assertTrue(btHome(bytes(0x40, 0x04, 0x01))!!.facts.isEmpty())
        assertTrue(btHome(bytes(0x40, 0x02, 0xC4))!!.facts.isEmpty())
        assertNull(miBeacon(bytes(0x40)))
        assertNull(miBeacon(bytes(0x50, 0x20, 0xAA, 0x01)))
        assertNull(fastPair(bytes()))
        assertTrue(fastPair(bytes(0x00, 0xF3))!!.facts.isEmpty())
        assertTrue(fastPair(bytes(0x00, 0x33, 0x01, 0x02))!!.facts.isEmpty())
        assertNull(eddystone(bytes()))
        assertNull(eddystone(bytes(0x10)))
        assertNull(eddystone(bytes(0x10, 0x00, 0x09)))
        assertNull(microsoft(bytes()))
        assertNull(microsoft(bytes(0x03)))
        assertNull(microsoft(bytes(0x03, 0x00)))
        assertNull(remoteId(bytes()))
        assertTrue(testAdvert(bytes()).facts.isEmpty())
    }

    @Test
    fun `truncated mibeacon object leaves only the product id`() {
        val d = bytes(0x50, 0x20, 0xAA, 0x01, 0x12, *zeros(6), 0x0D, 0x10, 0x04, 0xFE)
        val t = miBeacon(d)!!
        assertEquals(listOf(FactLabel.PRODUCT_ID), t.facts.map { it.label })
        assertEquals(FactValue.Text("0x01AA"), t.facts[0].value)
        // 地址都没收全的也一样
        assertEquals(listOf(FactLabel.PRODUCT_ID), miBeacon(bytes(0x50, 0x20, 0xAA, 0x01, 0x12, 0x00))!!.facts.map { it.label })
    }

    @Test
    fun `truncated tracker frames decode without throwing`() {
        val empty = findTracker(appleAd(0x12, 0x00))!!
        assertEquals(TrackerState.UNKNOWN, empty.state)
        assertNull(empty.appleKind)
        assertNull(empty.battery)
        assertNull(findTracker(appleAd(0x12, 0x19, 0x10)))
        assertNull(findTracker(serviceAd(0xFEAA)))
        assertNull(findTracker(serviceAd(0xFCB2, 0x01)))
        assertNull(findTracker(serviceAd(0xFD5A)))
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
        assertEquals(
            listOf(null, BleKindGroup.AUDIO, BleKindGroup.TRACKER, BleKindGroup.SENSOR, BleKindGroup.BROADCAST_AUDIO),
            BLE_KIND_GROUPS,
        )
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
