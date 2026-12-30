package dev.toolbox.core.source.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BleAdvertisingTest {
    @Test
    fun `slices clamp both ends and stay independent of caller buffers`() {
        val input = byteArrayOf(-1, 0, 4, 5)
        val value = BleBytes(input)
        input.fill(99)
        assertSame(value, value.slice(0))
        assertSame(value, value.slice(-3, 20))
        for (from in -2..6) for (to in -2..6) {
            val start = from.coerceIn(0, 4)
            val end = to.coerceIn(start, 4)
            val expected = byteArrayOf(-1, 0, 4, 5).copyOfRange(start, end)
            val sub = value.slice(from, to)
            assertEquals(BleBytes(expected), sub)
            val target = ByteArray(sub.size + 2)
            sub.copyInto(target, 1)
            assertEquals(BleBytes(expected), BleBytes(target).slice(1, target.size - 1))
            target.fill(0)
            assertEquals(BleBytes(expected), sub)
        }
    }

    @Test
    fun `the index checks all bytes and length when two packets land in one bucket`() {
        val first = BleBytes(bytes(2, 1, 6))
        val second = BleBytes(bytes(2, 1, 7))
        val a = BleAdContent(first, null)
        val b = BleAdContent(second, null)
        val table = mapOf(BleBytes.PacketKey(first, 43) to a, BleBytes.PacketKey(second, 43) to b)
        val probe = BleBytes.PacketKey()
        repeat(2) {
            assertSame(a, probe.find(table, bytes(2, 1, 6), 3, 43))
            assertSame(b, probe.find(table, bytes(2, 1, 7, 0, 1), 3, 43))
            assertNull(probe.find(table, bytes(2, 1, 5), 3, 43))
            assertNull(probe.find(table, bytes(2, 1, 6, 1), 4, 43))
            assertNull(probe.find(table, bytes(2, 1, 6), 2, 43))
        }
    }

    @Test
    fun `a scan buffer may be reused even after it was a cache hit`() {
        val contents = BleAdContents()
        val input = bytes(3, 255, 14, 0, 0, 1)
        val expected = parseBleAdvertising(input)
        val keep = contents.of(input)
        assertSame(keep, contents.of(input))
        input.fill(-1)
        assertEquals(expected, keep.data)
        assertEquals("03 FF 0E 00", keep.bytes.hex())
        val again = contents.of(bytes(3, 255, 14, 0))
        assertSame(keep, again)
        contents.clear()
        assertNotSame(keep, contents.of(bytes(3, 255, 14, 0)))
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** 一段 AD 结构：长度、类型、数据。 */
    private fun ad(type: Int, vararg data: Int) = bytes(data.size + 1, type, *data)

    private fun packet(vararg parts: ByteArray): ByteArray = parts.fold(ByteArray(0)) { acc, p -> acc + p }

    // ── 拆包 ──

    @Test
    fun `parses the common ad types`() {
        val raw = packet(
            ad(0x01, 0x06),
            ad(0x03, 0x0F, 0x18, 0x0D, 0x18), // 电池 0x180F、心率 0x180D
            ad(0x09, *"手环".toByteArray().map { it.toInt() and 0xFF }.toIntArray()),
            ad(0x0A, 0xF4), // −12 dBm
            ad(0x19, 0xC1, 0x03), // 键盘 0x03C1
            ad(0x16, 0xAA, 0xFE, 0x10, 0x00, 0x01), // Eddystone URL 帧
            ad(0xFF, 0x4C, 0x00, 0x10, 0x05),
        )
        val parsed = parseBleAdvertising(raw)!!
        assertEquals(0x06, parsed.flags)
        assertEquals(listOf(bleUuid16(0x180F), bleUuid16(0x180D)), parsed.serviceUuids)
        assertEquals("手环", parsed.localName)
        assertEquals(-12, parsed.txPowerDbm)
        assertEquals(0x03C1, parsed.appearance)
        assertEquals(listOf(BleServiceData(EDDYSTONE_UUID, BleBytes(bytes(0x10, 0x00, 0x01)))), parsed.serviceData)
        assertEquals(listOf(BleManufacturerData(COMPANY_APPLE, BleBytes(bytes(0x10, 0x05)))), parsed.manufacturerData)
    }

    @Test
    fun `128 bit uuids are stored little endian, 32 bit ones expand on the base uuid`() {
        val uuid128 = IntArray(16) { 0x0F - it } // 0F 0E … 00，倒过来是 00 01 … 0F
        val parsed = parseBleAdvertising(packet(ad(0x07, *uuid128), ad(0x05, 0x78, 0x56, 0x34, 0x12)))!!
        assertEquals(listOf("00010203-0405-0607-0809-0a0b0c0d0e0f", bleUuid16(0x12345678)), parsed.serviceUuids)
        assertEquals("12345678-0000-1000-8000-00805f9b34fb", bleUuid16(0x12345678))
        assertEquals(0x12345678L, bleShortUuid(bleUuid16(0x12345678)))
        assertEquals(0x180FL, bleShortUuid("0000180F-0000-1000-8000-00805F9B34FB"))
        assertNull(bleShortUuid("00010203-0405-0607-0809-0a0b0c0d0e0f"))
    }

    @Test
    fun `complete name wins over the shortened one in either order`() {
        val shortFirst = parseBleAdvertising(packet(ad(0x08, 'A'.code), ad(0x09, 'A'.code, 'B'.code)))!!
        assertEquals("AB", shortFirst.localName)
        val completeFirst = parseBleAdvertising(packet(ad(0x09, 'A'.code, 'B'.code), ad(0x08, 'A'.code)))!!
        assertEquals("AB", completeFirst.localName)
        // 只有空白或 0 字节的名字不算
        assertNull(parseBleAdvertising(ad(0x09, 0x00, 0x20))!!.localName)
    }

    @Test
    fun `stops at padding or a truncated structure and keeps what came before`() {
        val padded = packet(ad(0x0A, 0x04), bytes(0x00, 0x00, 0x00), ad(0x0A, 0x08))
        assertEquals(4, parseBleAdvertising(padded)!!.txPowerDbm)
        // 第二段说有 5 个字节，包里只剩 2 个
        val truncated = packet(ad(0x01, 0x1A), bytes(0x05, 0xFF, 0x4C))
        val parsed = parseBleAdvertising(truncated)!!
        assertEquals(0x1A, parsed.flags)
        assertTrue(parsed.manufacturerData.isEmpty())
        assertNull(parseBleAdvertising(null))
        assertNull(parseBleAdvertising(ByteArray(0)))
        assertNull(parseBleAdvertising(bytes(0x00, 0x00)))
        // 太短的项认不出，原样留着
        val short = parseBleAdvertising(packet(ad(0xFF, 0x4C), ad(0x16, 0xAA)))!!
        assertTrue(short.manufacturerData.isEmpty())
        assertTrue(short.serviceData.isEmpty())
        assertEquals(listOf("02 FF 4C", "02 16 AA"), short.segments.map { it.packetHex() })
    }

    @Test
    fun `every segment is kept as it was sent, known or not`() {
        val sent = packet(ad(0x01, 0x06), ad(0x77, 0x01, 0x02), ad(0x7E))
        val segments = parseBleAdvertising(packet(sent, bytes(0x00, 0x00)))!!.segments
        assertEquals(listOf(0x01, 0x77, 0x7E), segments.map { it.type })
        assertEquals(BleBytes(sent).hex(), segments.joinToString(" ") { it.packetHex() })
        // 写的长度超出包尾：剩下的整个留一段
        val broken = parseBleAdvertising(packet(ad(0x01, 0x1A), bytes(0x05, 0xFF, 0x4C)))!!.segments.last()
        assertEquals(BLE_AD_BROKEN, broken.type)
        assertEquals("05 FF 4C", broken.packetHex())
    }

    @Test
    fun `merging replaces the same kind of segment in place`() {
        val advert = parseBleAdvertising(packet(ad(0x01, 0x06), ad(0xFF, 0x4C, 0x00, 0x01), ad(0x16, 0x95, 0xFE, 0x01)))!!
        val response = parseBleAdvertising(packet(ad(0x09, 0x41), ad(0xFF, 0x4C, 0x00, 0x02), ad(0xFF, 0x75, 0x00, 0x03)))!!
        val merged = response.mergedOver(advert).segments.map { it.packetHex() }
        assertEquals(listOf("02 01 06", "04 FF 4C 00 02", "04 16 95 FE 01", "02 09 41", "04 FF 75 00 03"), merged)
        // 两种包来回到达，次序不变
        assertEquals(merged.map { it.take(5) }, advert.mergedOver(response.mergedOver(advert)).segments.map { it.packetHex().take(5) })
        // 一包里两段同一种的都留着
        val twice = parseBleAdvertising(packet(ad(0xFF, 0x4C, 0x00, 0x01), ad(0xFF, 0x4C, 0x00, 0x02)))!!
        assertEquals(2, twice.mergedOver(twice).segments.size)
    }

    @Test
    fun `merging keeps older fields the new packet does not carry`() {
        val advert = BleAdData(
            flags = 0x06,
            serviceUuids = listOf(bleUuid16(0x180F)),
            manufacturerData = listOf(BleManufacturerData(0x0075, BleBytes(bytes(1)))),
        )
        val response = BleAdData(
            localName = "电视",
            serviceUuids = listOf(bleUuid16(0x1812)),
            manufacturerData = listOf(BleManufacturerData(0x0075, BleBytes(bytes(2)))),
        )
        val merged = response.mergedOver(advert)
        assertEquals(0x06, merged.flags)
        assertEquals("电视", merged.localName)
        assertEquals(listOf(bleUuid16(0x1812), bleUuid16(0x180F)), merged.serviceUuids)
        // 同一个公司编号留新的
        assertEquals(listOf(BleManufacturerData(0x0075, BleBytes(bytes(2)))), merged.manufacturerData)
        assertEquals(response, response.mergedOver(null))
    }

    @Test
    fun `bytes compare by content and print as hex`() {
        assertEquals(BleBytes(bytes(1, 2)), BleBytes(bytes(1, 2)))
        assertNotEquals(BleBytes(bytes(1, 2)), BleBytes(bytes(2, 1)))
        assertEquals("4C 00 FF", BleBytes(bytes(0x4C, 0x00, 0xFF)).hex())
        assertEquals(0xFF, BleBytes(bytes(0xFF))[0])
        assertEquals("00 FF", BleBytes(bytes(0x4C, 0x00, 0xFF)).slice(1).hex())
        assertEquals("", BleBytes(bytes(1)).slice(5).hex())
    }

    @Test
    fun `hex text is what String format writes`() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(all.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }, BleBytes(all).hex())
        for (type in listOf(0x01, 0x09, 0x16, 0xFF)) for (size in listOf(0, 1, 14, 15, 30, 254)) {
            val head = "%02X %02X".format(size + 1, type)
            val expected = if (size == 0) head else "$head ${BleBytes(ByteArray(size)).hex()}"
            assertEquals(expected, BleAdSegment(type, BleBytes(ByteArray(size))).packetHex())
        }
        for (value in listOf(0L, 0x0FL, 0x180FL, 0xFEAAL, 0x12345678L, 0xFFFF_FFFFL, 0x1_0000_180FL)) {
            assertEquals("%08x".format(value and 0xFFFF_FFFFL), bleUuid16(value).take(8))
        }
    }

    // ── 合并、重复的内容 ──

    /** 每一段按「哪一种、第几段」起名字，同名的换掉旧的：合并应有的结果。 */
    private fun mergedByName(older: List<BleAdSegment>, newer: List<BleAdSegment>): List<BleAdSegment> {
        fun named(segments: List<BleAdSegment>): List<Pair<String, BleAdSegment>> {
            val seen = HashMap<String, Int>()
            return segments.map { s ->
                val owner = when (s.type) {
                    0xFF, 0x16 -> 2
                    0x20 -> 4
                    0x21 -> 16
                    else -> 0
                }
                val kind = "${s.type} ${s.data.slice(0, owner).hex()}"
                "$kind #${seen.merge(kind, 1, Int::plus)}" to s
            }
        }
        return LinkedHashMap<String, BleAdSegment>().apply {
            putAll(named(older))
            putAll(named(newer))
        }.values.toList()
    }

    @Test
    fun `segments of the same kind are matched by their order in the packet`() {
        val random = java.util.Random(3)
        val types = listOf(BLE_AD_BROKEN, 0x01, 0x09, 0xFF, 0xFF, 0x16, 0x20, 0x21)
        val sizes = listOf(0, 1, 2, 3, 4, 5, 16, 18)
        // 字节只取 0 和 1：公司编号、服务 UUID 经常撞上
        fun segments() = List(random.nextInt(7)) {
            BleAdSegment(types[random.nextInt(types.size)], BleBytes(ByteArray(sizes[random.nextInt(sizes.size)]) { random.nextInt(2).toByte() }))
        }
        repeat(5_000) {
            val older = segments()
            val newer = segments()
            val merged = BleAdData(segments = newer).mergedOver(BleAdData(segments = older))
            assertEquals(mergedByName(older, newer), merged.segments)
            // 同一条再来一次，什么也不变
            assertEquals(merged, BleAdData(segments = newer).mergedOver(merged))
        }
    }

    @Test
    fun `equal packets share one parsed content, the longest unheard one is dropped first`() {
        val contents = BleAdContents(capacity = 2)
        val flags = ad(0x01, 0x06)
        val first = contents.of(flags)
        assertEquals("02 01 06", first.bytes.hex())
        assertEquals(parseBleAdvertising(flags), first.data)
        // 缓冲区后面补的零不算内容
        assertSame(first, contents.of(packet(flags, bytes(0, 0, 0))))
        val second = contents.of(ad(0x0A, 0x04))
        assertNotSame(first, second)
        assertSame(first, contents.of(flags))
        // 第三种进来，丢掉的是最久没再收到的第二种
        contents.of(ad(0x0A, 0x08))
        assertSame(first, contents.of(flags))
        val again = contents.of(ad(0x0A, 0x04))
        assertNotSame(second, again)
        assertEquals(second.data, again.data)
        // 一段也没有的包：没有内容，字节是空的
        val empty = contents.of(ByteArray(31))
        assertNull(empty.data)
        assertTrue(empty.bytes.isEmpty())
    }

    @Test
    fun `merged content stays the same object until something in it changes`() {
        val table = BleDeviceTable()
        val contents = BleAdContents()
        fun hear(t: Long, packet: ByteArray): BleAdData {
            val content = contents.of(packet)
            table.add(BleAdvert("X", null, -60, true, t, advertising = content.data, raw = content.bytes))
            return table.snapshot(t).single().advertising!!
        }
        val flags = ad(0x01, 0x06)
        val named = packet(flags, ad(0x09, 0x41))
        val first = hear(0L, flags)
        assertSame(first, hear(1L, flags))
        val withName = hear(2L, named)
        assertEquals("A", withName.localName)
        // 又收到不带名称的那一种：名称还在，合并出来和刚才一样
        assertSame(withName, hear(3L, flags))
        assertSame(withName, hear(4L, named))
        val changed = hear(5L, ad(0x01, 0x04))
        assertEquals(0x04, changed.flags)
        assertEquals("A", changed.localName)
        assertEquals(6, table.packets("X").size)
    }

    // ── 认得出的格式 ──

    @Test
    fun `ibeacon is decoded from apple manufacturer data`() {
        val data = bytes(
            0x02, 0x15,
            0xE2, 0xC5, 0x6D, 0xB5, 0xDF, 0xFB, 0x48, 0xD2, 0xB0, 0x60, 0xD0, 0xF5, 0xA7, 0x10, 0x96, 0xE0,
            0x00, 0x01, 0x01, 0x2A, 0xC5,
        )
        val beacon = iBeaconOf(BleManufacturerData(COMPANY_APPLE, BleBytes(data)))!!
        assertEquals("E2C56DB5-DFFB-48D2-B060-D0F5A71096E0", beacon.uuid)
        assertEquals(1, beacon.major)
        assertEquals(0x012A, beacon.minor)
        assertEquals(-59, beacon.measuredPowerDbm)
        // 别的公司、别的类型、太短的都不是
        assertNull(iBeaconOf(BleManufacturerData(0x0075, BleBytes(data))))
        assertNull(iBeaconOf(BleManufacturerData(COMPANY_APPLE, BleBytes(bytes(0x10, 0x05, 0x01)))))
        assertNull(iBeaconOf(BleManufacturerData(COMPANY_APPLE, BleBytes(data.copyOf(22)))))
    }

    @Test
    fun `eddystone frame types`() {
        fun frame(first: Int) = eddystoneFrameOf(BleServiceData(EDDYSTONE_UUID, BleBytes(bytes(first, 0))))
        assertEquals(EddystoneFrame.UID, frame(0x00))
        assertEquals(EddystoneFrame.URL, frame(0x10))
        assertEquals(EddystoneFrame.TLM, frame(0x20))
        assertEquals(EddystoneFrame.EID, frame(0x30))
        assertNull(frame(0x40))
        assertNull(eddystoneFrameOf(BleServiceData(bleUuid16(0xFE95), BleBytes(bytes(0x10)))))
        assertNull(eddystoneFrameOf(BleServiceData(EDDYSTONE_UUID, BleBytes(ByteArray(0)))))
    }

    // ── 广播间隔 ──

    private val ms = 1_000_000L

    @Test
    fun `interval is the lower quartile of the gaps and ignores scan responses`() {
        // 每 100 ms 一次广播，每次后面 2 ms 跟一条扫描响应，中间漏收了两次（间隔变成 200 ms）
        val events = listOf(0, 100, 200, 400, 500, 700, 800, 900)
        val arrivals = events.flatMap { listOf(it * ms, it * ms + 2 * ms) }.shuffled(java.util.Random(1)).toLongArray()
        assertEquals(100, estimateAdvertisingIntervalMillis(arrivals))
    }

    @Test
    fun `interval needs enough samples`() {
        assertNull(estimateAdvertisingIntervalMillis(LongArray(0)))
        assertNull(estimateAdvertisingIntervalMillis(longArrayOf(0L)))
        // 3 个间隔不够
        assertNull(estimateAdvertisingIntervalMillis(longArrayOf(0L, 100 * ms, 200 * ms, 300 * ms)))
        assertEquals(100, estimateAdvertisingIntervalMillis(longArrayOf(0L, 100 * ms, 200 * ms, 300 * ms, 400 * ms)))
        // 同一次广播事件里的几条不算间隔
        assertNull(estimateAdvertisingIntervalMillis(longArrayOf(0L, 1 * ms, 2 * ms, 3 * ms, 4 * ms, 5 * ms)))
        // 四舍五入到毫秒
        assertEquals(153, estimateAdvertisingIntervalMillis(LongArray(6) { it * 152_600_000L }))
    }

    // ── 设备表里的新字段 ──

    @Test
    fun `device table counts adverts, merges content and estimates the interval`() {
        val table = BleDeviceTable()
        val nameAd = BleAdData(localName = "手环")
        val makerAd = BleAdData(manufacturerData = listOf(BleManufacturerData(0x0157, BleBytes(bytes(1, 2)))), txPowerDbm = -8)
        for (i in 0 until 10) {
            val t = 1_000 * ms + i * 200 * ms
            table.add(BleAdvert("AA:BB", null, -60 - i, true, t, advertising = if (i % 2 == 0) nameAd else makerAd))
        }
        val d = table.snapshot(3_000 * ms).single()
        assertEquals(10, d.advertCount)
        assertEquals(1_000 * ms, d.firstSeenNanos)
        assertEquals(2_800 * ms, d.lastSeenNanos)
        assertEquals(-69, d.lastRssiDbm)
        assertEquals(200, d.intervalMillis)
        assertEquals("手环", d.advertising?.localName)
        assertEquals(0x0157, d.advertising?.manufacturerData?.single()?.companyId)
        // 扫描结果里没有发射功率时用广播里声明的
        assertEquals(-8, d.txPowerDbm)
        table.add(BleAdvert("AA:BB", null, -60, true, 2_900 * ms, txPowerDbm = 4))
        assertEquals(4, table.snapshot(3_000 * ms).single().txPowerDbm)
    }

    @Test
    fun `interval only uses the most recent arrivals`() {
        val table = BleDeviceTable()
        // 先 1 秒一次，后来 100 ms 一次：留下的最近 16 条都是 100 ms 的
        var t = 0L
        repeat(10) { table.add(BleAdvert("CC", null, -70, false, t)); t += 1_000 * ms }
        repeat(BLE_ARRIVALS_KEPT) { table.add(BleAdvert("CC", null, -70, false, t)); t += 100 * ms }
        assertEquals(100, table.snapshot(t).single().intervalMillis)
    }

    // ── 广播名 ──

    @Test
    fun `broadcast name is read, trimmed and kept when merging`() {
        val name = "Gate 12\u0000".toByteArray().map { it.toInt() and 0xFF }.toIntArray()
        val parsed = parseBleAdvertising(packet(ad(0x30, *name)))
        assertEquals("Gate 12", parsed!!.broadcastName)
        // 只有广播名的包也不算空
        assertEquals(BleAdData(broadcastName = "Gate 12"), parsed.copy(segments = emptyList()))
        // 全是空白的广播名当没有
        assertNull(parseBleAdvertising(packet(ad(0x30, 0x20, 0x00)))!!.broadcastName)
        // 后一条没带广播名时保留前一条的
        val merged = BleAdData(flags = 0x06).mergedOver(parsed)
        assertEquals("Gate 12", merged.broadcastName)
        assertEquals("Gate 2", BleAdData(broadcastName = "Gate 2").mergedOver(parsed).broadcastName)
    }
}
