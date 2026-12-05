package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.feature.blescan.BleFilter
import dev.toolbox.feature.blescan.matchesFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuracastTest {

    private fun device(address: String, ad: BleAdData?, name: String? = null, interval: Int? = null) =
        BleDevice(address, name, -60f, false, 0L, advertising = ad, extended = true, periodicIntervalMillis = interval)

    private fun services(vararg pairs: Pair<Int, IntArray>) =
        BleAdData(serviceData = pairs.map { (uuid, v) -> BleServiceData(bleUuid16(uuid.toLong()), bytes(*v)) })

    // ── 广播编号 ──

    @Test
    fun `broadcast id is three little endian bytes`() {
        assertEquals(0x123456, auracastOf(serviceAd(0x1852, 0x56, 0x34, 0x12))?.broadcastId)
        // 后面多出来的字节不影响
        assertEquals(0x123456, auracastOf(serviceAd(0x1852, 0x56, 0x34, 0x12, 0xFF))?.broadcastId)
        // 只有 2 字节：认得出是广播音频，编号不知道
        val short = auracastOf(serviceAd(0x1852, 0x56, 0x34))
        assertEquals(Auracast(), short)
        assertNull(broadcastIdOf(bytes()))
    }

    // ── 公开广播公告 ──

    @Test
    fun `public announcement feature bits`() {
        val a = auracastOf(serviceAd(0x1856, 0x05, 0x00))!!
        assertEquals(true, a.encrypted)
        assertEquals(true, a.highQuality)
        assertEquals(false, a.standardQuality)
        assertNull(a.programInfo)
        assertNull(a.language)
        assertEquals(ValueCode.QUALITY_HIGH, qualityCode(a))
    }

    @Test
    fun `public announcement metadata gives program and language`() {
        val a = auracastOf(serviceAd(0x1856, 0x02, 0x0B, 0x05, 0x03, 0x4E, 0x65, 0x77, 0x73, 0x04, 0x04, 0x65, 0x6E, 0x67))!!
        assertEquals(false, a.encrypted)
        assertEquals(true, a.standardQuality)
        assertEquals(false, a.highQuality)
        assertEquals("News", a.programInfo)
        assertEquals("eng", a.language)
        assertEquals(ValueCode.QUALITY_STANDARD, qualityCode(a))
    }

    @Test
    fun `truncated or odd metadata does not throw and keeps the feature bits`() {
        // 元数据长度写 0x20，后面只有 3 字节
        val a = auracastOf(serviceAd(0x1856, 0x06, 0x20, 0x05, 0x03, 0x4E))!!
        assertEquals(false, a.encrypted)
        assertEquals(true, a.standardQuality)
        assertEquals(true, a.highQuality)
        assertNull(a.programInfo)
        assertEquals(ValueCode.QUALITY_BOTH, qualityCode(a))
        // 越界的那一项之前读出来的保留
        assertEquals(
            PublicMetadata("News", null),
            publicMetadata(bytes(0x00, 0x20, 0x05, 0x03, 0x4E, 0x65, 0x77, 0x73, 0x09, 0x04, 0x65)),
        )
        // 不认识的类型跳过；语言不是三个字母不认
        assertEquals(
            PublicMetadata(null, null),
            publicMetadata(bytes(0x00, 0x08, 0x02, 0x07, 0x01, 0x04, 0x04, 0x31, 0x32, 0x33)),
        )
        // 只有特性字节、什么都没有
        assertEquals(PublicMetadata(null, null), publicMetadata(bytes(0x00)))
        val empty = auracastOf(serviceAd(0x1856))!!
        assertNull(empty.encrypted)
        assertEquals(ValueCode.UNKNOWN, qualityCode(empty))
        assertEquals(ValueCode.QUALITY_NONE, qualityCode(auracastOf(serviceAd(0x1856, 0x00))!!))
    }

    // ── 认不认 ──

    @Test
    fun `a broadcast name alone is enough`() {
        assertEquals(Auracast(name = "Gate 12"), auracastOf(BleAdData(broadcastName = "Gate 12")))
    }

    @Test
    fun `name falls back to the local name and then the device name`() {
        val ad = serviceAd(0x1852, 0x01, 0x00, 0x00)
        assertEquals("Pixel", auracastOf(ad.copy(localName = "Pixel"))?.name)
        assertEquals("Gate 3", auracastOf(ad.copy(localName = "Pixel", broadcastName = "Gate 3"))?.name)
        assertEquals("电视", auracastOf(device("a", ad, name = "电视"))?.name)
        assertNull(auracastOf(device("a", ad, name = " "))?.name)
    }

    @Test
    fun `ordinary devices are not broadcast audio`() {
        assertNull(auracastOf(serviceAd(0x180F, 0x64)))
        assertNull(auracastOf(BleAdData(localName = "手环")))
        assertNull(auracastOf(device("a", null)))
    }

    @Test
    fun `periodic interval comes from the device`() {
        val d = device("a", serviceAd(0x1852, 0x56, 0x34, 0x12), interval = 100)
        assertEquals(100, auracastOf(d)?.periodicIntervalMillis)
    }

    // ── 翻译和筛选 ──

    @Test
    fun `translate gives an auracast block with all the known facts`() {
        val ad = services(
            0x1852 to intArrayOf(0x56, 0x34, 0x12),
            0x1856 to intArrayOf(0x02, 0x0B, 0x05, 0x03, 0x4E, 0x65, 0x77, 0x73, 0x04, 0x04, 0x65, 0x6E, 0x67),
        ).copy(broadcastName = "Gate 12")
        val t = translate(device("a", ad, interval = 100)).single()
        assertEquals(BleKind.AURACAST, t.kind)
        assertEquals(BleKindGroup.BROADCAST_AUDIO, t.kind.group)
        assertEquals(BleOrigin.BLUETOOTH_SIG, t.origin)
        assertEquals(AURACAST_SHORT_TITLE, t.rowTitle)
        assertEquals(
            listOf(
                BleFact(FactLabel.BROADCAST_NAME, FactValue.Text("Gate 12"), inRow = true),
                BleFact(FactLabel.ENCRYPTED, FactValue.Code(ValueCode.NO)),
                BleFact(FactLabel.QUALITY, FactValue.Code(ValueCode.QUALITY_STANDARD)),
                BleFact(FactLabel.BROADCAST_ID, FactValue.Text("0x123456")),
                BleFact(FactLabel.PROGRAM, FactValue.Text("News")),
                BleFact(FactLabel.LANGUAGE, FactValue.Text("eng")),
                BleFact(FactLabel.PERIODIC_INTERVAL, FactValue.Quantity(100.0, 0, FactUnit.MILLISECOND_APPROX)),
            ),
            t.facts,
        )
    }

    @Test
    fun `missing fields read as unknown and are not in the row`() {
        val t = translate(serviceAd(0x1852, 0x56, 0x34)).single()
        val unknown = FactValue.Code(ValueCode.UNKNOWN)
        assertEquals(
            listOf(
                BleFact(FactLabel.BROADCAST_NAME, unknown),
                BleFact(FactLabel.ENCRYPTED, unknown),
                BleFact(FactLabel.QUALITY, unknown),
                BleFact(FactLabel.BROADCAST_ID, unknown),
            ),
            t.facts,
        )
        assertTrue(t.facts.none { it.inRow })
        // 两份公告都在时只出一条
        val both = services(0x1852 to intArrayOf(1, 2, 3), 0x1856 to intArrayOf(0x01, 0x00))
        assertEquals(listOf(BleKind.AURACAST), translate(both).map { it.kind })
        assertEquals(FactValue.Code(ValueCode.YES), translate(both).single().facts.first { it.label == FactLabel.ENCRYPTED }.value)
    }

    @Test
    fun `broadcast audio filter keeps only broadcasts and search finds the name`() {
        val source = device("00:00:00:00:00:01", BleAdData(broadcastName = "Gate 12"))
        val sensor = device("00:00:00:00:00:02", serviceAd(0xFCD2, 0x40, 0x02, 0xC4, 0x09))
        val plain = device("00:00:00:00:00:03", BleAdData(localName = "电视"))
        val all = listOf(source, sensor, plain)
        assertEquals(listOf(source), all.filter { matchesFilter(it, BleFilter(group = BleKindGroup.BROADCAST_AUDIO)) })
        assertEquals(listOf(source), all.filter { matchesFilter(it, BleFilter(query = "auracast")) })
        assertEquals(listOf(source), all.filter { matchesFilter(it, BleFilter(query = "gate 12")) })
        assertFalse(matchesFilter(sensor, BleFilter(group = BleKindGroup.BROADCAST_AUDIO)))
    }
}
