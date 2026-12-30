package dev.toolbox.feature.blescan

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import dev.toolbox.feature.blescan.translate.BleKind
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.feature.blescan.translate.FactLabel
import dev.toolbox.feature.blescan.translate.FactValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class BleScanModelTest {

    private val sec = 1_000_000_000L

    private fun device(
        address: String,
        name: String?,
        rssi: Float,
        connectable: Boolean = true,
        firstSeen: Long = 0L,
        lastSeen: Long = 10 * sec,
        ad: BleAdData? = null,
    ) = BleDevice(address, name, rssi, connectable, lastSeen, firstSeenNanos = firstSeen, advertising = ad)

    private fun bytes(vararg v: Int) = BleBytes(ByteArray(v.size) { v[it].toByte() })

    private val appleAd = BleAdData(manufacturerData = listOf(BleManufacturerData(0x004C, bytes(0x10, 0x05))))
    private val beaconAd = BleAdData(
        manufacturerData = listOf(
            BleManufacturerData(0x004C, bytes(0x02, 0x15, *IntArray(16) { it }, 0x00, 0x01, 0x00, 0x02, 0xC5)),
        ),
    )
    private val eddystoneAd = BleAdData(serviceData = listOf(BleServiceData(EDDYSTONE_UUID, bytes(0x10, 0x00))))

    private val earbuds = device("00:00:00:00:3A:9F", "耳机", -48f, firstSeen = 5 * sec, ad = appleAd)
    private val band = device("00:00:00:00:C1:07", "手环", -55f, firstSeen = 1 * sec)
    private val beacon = device("00:00:00:00:5B:D4", null, -66f, connectable = false, firstSeen = 8 * sec, ad = beaconAd)
    private val tv = device("00:00:00:00:0F:A8", "Apple TV", -70f, firstSeen = 2 * sec)
    private val unknown = device("00:00:00:00:E7:31", null, -83f, connectable = false, firstSeen = 3 * sec)
    private val all = listOf(unknown, tv, beacon, band, earbuds)

    private val natural: Comparator<in String> = naturalOrder<String>()

    // ── 品牌 ──

    @Test
    fun `brand prefers beacon type over company name`() {
        assertEquals("Apple", brandOf(earbuds))
        assertEquals(BRAND_IBEACON, brandOf(beacon))
        assertEquals(BRAND_EDDYSTONE, brandOf(device("a", null, -60f, ad = eddystoneAd)))
        assertEquals(BRAND_EDDYSTONE, brandOf(device("a", null, -60f, ad = BleAdData(serviceUuids = listOf(EDDYSTONE_UUID)))))
        assertNull(brandOf(band))
        assertNull(brandOf(device("a", null, -60f, ad = BleAdData(manufacturerData = listOf(BleManufacturerData(0x7FFF, bytes(1)))))))
    }

    // ── 筛选 ──

    @Test
    fun `filter by text matches name, brand and address tail ignoring case`() {
        fun names(q: String) = all.filter { matchesFilter(it, BleFilter(query = q)) }.map { it.address.takeLast(5) }.toSet()
        assertEquals(setOf("3A:9F", "0F:A8"), names("apple")) // 耳机的厂商、电视的名字
        assertEquals(setOf("5B:D4"), names("ibeacon"))
        assertEquals(setOf("E7:31"), names("e7:3"))
        assertEquals(setOf("C1:07"), names(" 手环 "))
        assertEquals(all.size, names("").size)
        assertTrue(names("没有这个").isEmpty())
    }

    @Test
    fun `filter by signal threshold and connectable`() {
        val strong = all.filter { matchesFilter(it, BleFilter(minRssiDbm = -70)) }
        assertEquals(setOf(earbuds, band, beacon, tv), strong.toSet())
        // 取整后比较：−70.4 算 −70
        assertTrue(matchesFilter(device("x", null, -70.4f), BleFilter(minRssiDbm = -70)))
        assertFalse(matchesFilter(device("x", null, -70.6f), BleFilter(minRssiDbm = -70)))
        val connectable = all.filter { matchesFilter(it, BleFilter(connectableOnly = true)) }
        assertEquals(setOf(earbuds, band, tv), connectable.toSet())
        assertTrue(BleFilter(connectableOnly = true).isActive)
        assertTrue(BleFilter(query = "a").isActive)
        assertFalse(BleFilter(query = "  ").isActive)
        assertEquals(BLE_SIGNAL_THRESHOLDS, listOf(null, -90, -80, -70))
    }

    // ── 排序 ──

    @Test
    fun `sort by signal, by name with unnamed last, and by first seen`() {
        assertEquals(listOf(earbuds, band, beacon, tv, unknown), sortDevices(all, BleSort.SIGNAL, natural))
        // 有名字的按名字，没名字的放最后、按信号
        assertEquals(listOf(tv, band, earbuds, beacon, unknown), sortDevices(all, BleSort.NAME, natural))
        assertEquals(listOf(beacon, earbuds, unknown, tv, band), sortDevices(all, BleSort.RECENT, natural))
    }

    @Test
    fun `equal keys fall back to signal then address so the order is stable`() {
        val a = device("A", "同名", -60f)
        val b = device("B", "同名", -60f)
        val c = device("C", "同名", -50f)
        assertEquals(listOf(c, a, b), sortDevices(listOf(b, a, c), BleSort.NAME, natural))
        assertEquals(listOf(c, a, b), sortDevices(listOf(b, c, a), BleSort.SIGNAL, natural))
    }

    @Test
    fun `chinese names sort by pinyin`() {
        val names = listOf("温湿度计", "电视", "耳机", "手环")
        val sorted = names.sortedWith(chineseOrder())
        // diàn、ěr、shǒu、wēn
        assertEquals(listOf("电视", "耳机", "手环", "温湿度计"), sorted)
    }

    @Test
    fun `filter and sort combine`() {
        val result = filterAndSort(all, BleFilter(connectableOnly = true, minRssiDbm = -60), BleSort.NAME, natural)
        assertEquals(listOf(band, earbuds), result)
    }

    // ── 带回差的信号排序 ──

    /** 一份快照：按带回差的信号顺序排，返回地址和下一份要用的顺序。 */
    private fun order(previous: List<String>, vararg devices: BleDevice): Pair<List<String>, List<String>> {
        val next = stableSignalOrder(previous, devices.toList())
        return sortDevices(devices.toList(), BleSort.SIGNAL, natural, next).map { it.address } to next
    }

    @Test
    fun `small rssi wobble does not swap rows`() {
        val (first, o1) = order(emptyList(), device("A", null, -60f), device("B", null, -62f))
        assertEquals(listOf("A", "B"), first)
        // 两台各抖了 3–4 dB，B 现在反而强 4 dB：不换位置
        val (second, o2) = order(o1, device("A", null, -63.4f), device("B", null, -59f))
        assertEquals(listOf("A", "B"), second)
        // 正好强 5 dB 也还不动
        val (third, o3) = order(o2, device("A", null, -65f), device("B", null, -60f))
        assertEquals(listOf("A", "B"), third)
        // 强 6 dB 才换
        val (fourth, _) = order(o3, device("A", null, -65f), device("B", null, -59f))
        assertEquals(listOf("B", "A"), fourth)
    }

    @Test
    fun `a real change of more than the hysteresis swaps rows`() {
        val (_, o1) = order(emptyList(), device("A", null, -60f), device("B", null, -62f), device("C", null, -64f))
        // C 走近了：一下子越过两台
        val (second, o2) = order(o1, device("A", null, -61f), device("B", null, -62f), device("C", null, -50f))
        assertEquals(listOf("C", "A", "B"), second)
        // A 走远了：被 B 越过
        val (third, _) = order(o2, device("A", null, -70f), device("B", null, -62f), device("C", null, -50f))
        assertEquals(listOf("C", "B", "A"), third)
    }

    @Test
    fun `small steps cannot add up to a large inversion`() {
        val (_, o1) = order(emptyList(), device("A", null, -60f), device("B", null, -60f), device("C", null, -60f))
        assertEquals(listOf("A", "B", "C"), o1)
        // 每一对相邻的只差 5 dB 以内，C 比 A 强 9 dB：还不动
        val (second, o2) = order(o1, device("A", null, -60f), device("B", null, -56f), device("C", null, -51f))
        assertEquals(listOf("A", "B", "C"), second)
        // C 比 A 强 11 dB，超过两倍回差：C 越过 B 和 A
        val (third, _) = order(o2, device("A", null, -60f), device("B", null, -56f), device("C", null, -49f))
        assertEquals(listOf("C", "A", "B"), third)
    }

    @Test
    fun `a new device is placed by its current signal`() {
        val (_, o1) = order(emptyList(), device("A", null, -50f), device("B", null, -70f))
        val (second, o2) = order(o1, device("A", null, -52f), device("B", null, -68f), device("C", null, -60f))
        assertEquals(listOf("A", "C", "B"), second)
        // 新设备比谁都强就排第一
        val (third, _) = order(o2, device("A", null, -52f), device("B", null, -68f), device("C", null, -60f), device("D", null, -40f))
        assertEquals(listOf("D", "A", "C", "B"), third)
    }

    @Test
    fun `a device that leaves is forgotten and comes back with its new signal`() {
        val (_, o1) = order(emptyList(), device("A", null, -50f), device("B", null, -60f), device("C", null, -70f))
        val (second, o2) = order(o1, device("A", null, -51f), device("C", null, -69f))
        assertEquals(listOf("A", "C"), second)
        assertFalse("B" in o2)
        // 回来时按回来那一刻的信号插进去
        val (third, _) = order(o2, device("A", null, -51f), device("B", null, -75f), device("C", null, -69f))
        assertEquals(listOf("A", "C", "B"), third)
    }

    @Test
    fun `stable order still keeps strong devices first`() {
        // 二十台设备，每秒随机抖 ±4 dB，偶尔一台猛地变强或变弱
        fun simulate(stable: Boolean): Int {
            val random = java.util.Random(42)
            val base = FloatArray(20) { -45f - it * 2.5f }
            var signalOrder = emptyList<String>()
            var previous: List<String>? = null
            var swaps = 0
            repeat(300) { tick ->
                if (tick % 40 == 39) base[random.nextInt(base.size)] += if (random.nextBoolean()) 15f else -15f
                val devices = base.mapIndexed { i, b -> device("D%02d".format(i), null, b + (random.nextFloat() * 8f - 4f)) }
                if (stable) signalOrder = stableSignalOrder(signalOrder, devices)
                val sorted = sortDevices(devices, BleSort.SIGNAL, natural, signalOrder)
                if (stable) {
                    // 任何时候：后一行不比紧挨着的前一行强过回差，也不比前面任何一行强过两倍回差
                    val rssi = sorted.map { it.rssiDbm.roundToInt() }
                    for (j in 1 until rssi.size) {
                        assertTrue("第 $tick 秒：第 $j 行 $rssi", rssi[j] - rssi[j - 1] <= BLE_SORT_HYSTERESIS_DB)
                        for (i in 0 until j) {
                            assertTrue("第 $tick 秒：第 $j、$i 行 $rssi", rssi[j] - rssi[i] <= 2 * BLE_SORT_HYSTERESIS_DB)
                        }
                    }
                }
                val now = sorted.map { it.address }
                previous?.let { p -> swaps += now.indices.count { now[it] != p[it] } }
                previous = now
            }
            return swaps
        }
        val swaps = simulate(stable = true)
        val unstable = simulate(stable = false)
        // 不带回差时这样的抖动几乎每秒都换位置；带回差后只零星地换
        assertTrue("带回差 $swaps 次换位，不带 $unstable 次", swaps * 5 < unstable)
    }

    @Test
    fun `tracker keeps the order steady but shows the real rssi`() {
        val tracker = BleScanTracker()
        tracker.onSnapshot(snapshot(1 * sec, device("A", "甲", -60f), device("B", "乙", -62f)))
        tracker.onSnapshot(snapshot(2 * sec, device("A", "甲", -63f), device("B", "乙", -59f)))
        val rows = tracker.state(true, BleControls(), natural).rows
        assertEquals(listOf("A", "B"), rows.map { it.key })
        // 行上是这一秒真实的 RSSI
        assertEquals(listOf(-63, -59), rows.map { it.rssiDbm })
        // 清掉以后重新按当前信号排
        tracker.reset()
        tracker.onSnapshot(snapshot(3 * sec, device("A", "甲", -63f), device("B", "乙", -59f)))
        assertEquals(listOf("B", "A"), tracker.state(true, BleControls(), natural).rows.map { it.key })
    }

    // ── 表格行 ──

    @Test
    fun `row rounds rssi and sizes the bar like the design`() {
        val row = bleRow(device("00:11:22:33:3a:9f", null, -47.6f, ad = appleAd))
        assertEquals(-48, row.rssiDbm)
        assertEquals("3A:9F", row.tail)
        assertEquals("Apple", row.brand)
        assertEquals((100 - 48) / 60f, row.fraction, 1e-6f)
        assertEquals(1f, signalFraction(-30), 0f)
        assertEquals(0.04f, signalFraction(-100), 0f)
        assertEquals(0.04f, signalFraction(-120), 0f)
    }

    // ── 信号历史 ──

    @Test
    fun `history records a point only when the device was heard again`() {
        val h = BleSignalHistory()
        val d = device("A", null, -60f, lastSeen = 1 * sec)
        h.add(1 * sec, listOf(d))
        // 这一秒没有新广播：不记点
        h.add(2 * sec, listOf(d))
        h.add(3 * sec, listOf(d.copy(rssiDbm = -62f, lastSeenNanos = 3 * sec)))
        assertEquals(listOf(RssiPoint(1_000, -60f), RssiPoint(3_000, -62f)), h.points("A"))
        assertEquals(-62f, h.lastKnown("A")!!.rssiDbm, 0f)
        assertTrue(h.points("B").isEmpty())
        assertNull(h.lastKnown("B"))
    }

    @Test
    fun `leaving the table adds one gap and the track expires after the window`() {
        val h = BleSignalHistory()
        h.add(1 * sec, listOf(device("A", null, -60f, lastSeen = 1 * sec)))
        h.add(2 * sec, emptyList())
        h.add(3 * sec, emptyList())
        val points = h.points("A")
        assertEquals(2, points.size)
        assertTrue(points.last().value.isNaN())
        assertNotNull(h.lastKnown("A"))
        // 回来：另起一段
        h.add(4 * sec, listOf(device("A", null, -58f, lastSeen = 4 * sec)))
        assertEquals(listOf(1_000L, 2_000L, 4_000L), h.points("A").map { it.timeMillis })
        // 再走掉、过了一分钟：整个去掉
        h.add(5 * sec, emptyList())
        h.add(70 * sec, emptyList())
        assertEquals(0, h.size)
        assertNull(h.lastKnown("A"))
    }

    @Test
    fun `history drops points older than the window`() {
        val h = BleSignalHistory()
        for (t in 0..90) h.add(t * sec, listOf(device("A", null, -60f - t % 3, lastSeen = t * sec)))
        val points = h.points("A")
        assertEquals(30_000L, points.first().timeMillis)
        assertEquals(90_000L, points.last().timeMillis)
        assertEquals(61, points.size)
        // 时间倒退：清空
        h.add(1 * sec, emptyList())
        assertEquals(0, h.size)
    }

    @Test
    fun `dense history grows after wrapping and retains gaps and both endpoints`() {
        val history = BleSignalHistory(windowNanos = 30 * sec)
        val reference = ArrayList<RssiPoint>()
        var now = 0L
        val random = kotlin.random.Random(864)
        repeat(1_400) { step ->
            if (step == 900) {
                now = 0L
                reference.clear()
            }
            now += when (step % 180) {
                in 0..50 -> 2 * sec
                in 51..123 -> sec / 100
                else -> random.nextInt(10) * sec / 8
            }
            val absent = step % 23 in 0..2
            val rssi = -42f - (step % 19) / 4f
            val data = if (absent) emptyList() else listOf(device("a", "样本", rssi, lastSeen = step.toLong()))
            history.add(now, data)
            if (!absent || reference.lastOrNull()?.value?.isFinite() == true) {
                reference.add(RssiPoint(now / 1_000_000, if (absent) Float.NaN else rssi))
            }
            while (reference.isNotEmpty() && (reference.first().timeMillis < now / 1_000_000 - 30_000 ||
                    reference.first().value.isNaN())) {
                reference.removeAt(0)
            }
            assertEquals("step $step", reference, history.points("a"))
        }
        history.clear()
        assertTrue(history.points("a").isEmpty())
    }

    @Test
    fun `span widens in 10 dB steps`() {
        assertEquals(BLE_BASE_SPAN, rssiSpan(emptyList()))
        assertEquals(BLE_BASE_SPAN, rssiSpan(listOf(RssiPoint(0, -70f), RssiPoint(1, Float.NaN))))
        assertEquals(RssiSpan(-110f, -40f), rssiSpan(listOf(RssiPoint(0, -103f))))
        assertEquals(RssiSpan(-100f, -30f), rssiSpan(listOf(RssiPoint(0, -35f))))
    }

    // ── 详情 ──

    private fun packet(hex: String): BleAdData = parseBleAdvertising(hex.split(' ').map { it.toInt(16).toByte() }.toByteArray())!!

    @Test
    fun `every segment says what it is and what it carries`() {
        val sent = "02 01 06 03 03 95 FE 05 16 95 FE 50 20 02 0A FC 05 12 06 00 14 00 03 19 C1 00 05 FF FF 7F 01 02 03 77 AA BB"
        val items = segmentItems(packet(sent))
        assertEquals(
            listOf(
                SegmentKind.FLAGS, SegmentKind.SERVICES, SegmentKind.SERVICE_DATA, SegmentKind.TX_POWER,
                SegmentKind.CONNECTION_INTERVAL, SegmentKind.APPEARANCE, SegmentKind.MANUFACTURER, SegmentKind.UNKNOWN,
            ),
            items.map { it.kind },
        )
        assertEquals(
            listOf(null, "小米\u00A0· 0xFE95", "小米\u00A0· 0xFE95", "−4\u00A0dBm", "7.5–25\u00A0ms", "手表", "0x7FFF", null),
            items.map { it.note },
        )
        assertEquals("0x77", items.last().type)
        assertEquals("AA BB", items.last().hex)
        // 复制出去的连起来就是收到的
        assertEquals(sent, segmentsText(items).replace('\n', ' '))
        assertTrue(segmentItems(null).isEmpty())
    }

    @Test
    fun `segments cover names, long intervals, plain uuids and broken tails`() {
        fun note(hex: String) = segmentItems(packet(hex)).first().note
        assertEquals("AB", note("03 09 41 42"))
        assertEquals("100\u00A0ms", note("03 1A A0 00"))
        assertEquals("0x1234、心率\u00A0· 0x180D", note("05 03 34 12 0D 18"))
        assertEquals("0x1234", note("03 14 34 12"))
        assertNull(note("05 12 FF FF FF FF"))
        val broken = segmentItems(packet("02 01 06 09 FF 4C")).last()
        assertEquals(SegmentKind.BROKEN, broken.kind)
        assertNull(broken.type)
        assertEquals("09 FF 4C", broken.packet)
    }

    @Test
    fun `every segment kind has its own type numbers`() {
        val types = SegmentKind.entries.flatMap { it.types.toList() }
        assertEquals(types.size, types.toSet().size)
        assertEquals(SegmentKind.entries.size, SegmentKind.entries.map(::segmentRes).toSet().size)
    }

    @Test
    fun `long data is cut short`() {
        val long = BleBytes(ByteArray(30) { it.toByte() })
        val preview = hexPreview(long)
        assertTrue(preview.endsWith(" …"))
        assertEquals(HEX_PREVIEW_BYTES, preview.removeSuffix(" …").split(' ').size)
        assertEquals("01 02", hexPreview(bytes(1, 2)))
    }

    @Test
    fun `names for companies, services, appearances and uuids`() {
        assertEquals("Apple", BleNames.company(0x004C))
        assertNull(BleNames.company(0x7FFF))
        assertEquals("心率", BleNames.service(bleUuid16(0x180D)))
        assertEquals("小米", BleNames.service(bleUuid16(0xFE95)))
        assertEquals("华为", BleNames.member(bleUuid16(0xFDEE)))
        assertNull(BleNames.member(bleUuid16(0x180D)))
        // 很多设备借用微信的编号，不当品牌
        assertNull(BleNames.member(bleUuid16(0xFEE7)))
        assertEquals("微信", BleNames.service(bleUuid16(0xFEE7)))
        assertNull(BleNames.service(bleUuid16(0x12345678)))
        assertNull(BleNames.service("00010203-0405-0607-0809-0a0b0c0d0e0f"))
        assertEquals("键盘", BleNames.appearance(0x03C1))
        assertEquals("输入设备", BleNames.appearance(0x03C0))
        assertEquals("手表", BleNames.appearance(0x00C1))
        assertEquals("耳机", BleNames.appearance(0x0941))
        assertNull(BleNames.appearance(0x0000))
        assertEquals("0x004C", companyIdText(0x004C))
        assertEquals("0x180F", uuidText(bleUuid16(0x180F)))
        assertEquals("0x12345678", uuidText(bleUuid16(0x12345678)))
        assertEquals("00010203-0405-0607-0809-0A0B0C0D0E0F", uuidText("00010203-0405-0607-0809-0a0b0c0d0e0f"))
    }

    // ── 页面状态 ──

    private fun snapshot(t: Long, vararg devices: BleDevice, state: BleScanState = BleScanState.SCANNING) =
        BleScanSnapshot(state, devices.toList(), t)

    @Test
    fun `tracker builds counts, rows and signal columns`() {
        val tracker = BleScanTracker()
        for (t in 1..5) tracker.onSnapshot(snapshot(t * sec, *all.map { it.copy(lastSeenNanos = t * sec) }.toTypedArray()))
        val state = tracker.state(true, BleControls(filter = BleFilter(connectableOnly = true)), natural)
        assertEquals(BleScanState.SCANNING, state.scan)
        assertEquals(5, state.total)
        assertEquals(3, state.matched)
        assertEquals(listOf("耳机", "手环", "Apple TV"), state.rows.map { it.name })
        // 柱子只画符合筛选的，从强到弱
        assertEquals(listOf(-48, -55, -70), state.levels)
        assertEquals(state.levels, tracker.state(true, BleControls(sort = BleSort.NAME, filter = state.filter), natural).levels)
        assertNull(state.detail)
    }

    @Test
    fun `rows are capped but the match count is not`() {
        val many = (0 until BLE_MAX_ROWS + 20).map { device("D$it", "N$it", -50f - it % 40) }
        val tracker = BleScanTracker()
        tracker.onSnapshot(snapshot(1 * sec, *many.toTypedArray()))
        val state = tracker.state(true, BleControls(), natural)
        assertEquals(BLE_MAX_ROWS, state.rows.size)
        assertTrue(state.capped)
        assertEquals(BLE_MAX_ROWS + 20, state.matched)
        assertEquals(BLE_COLUMNS, state.levels.size)
    }

    @Test
    fun `reusing the same devices advances time and does not pin settings or old rows`() {
        val tracker = BleScanTracker()
        val a = earbuds.copy(lastSeenNanos = 10 * sec)
        val packet = snapshot(10 * sec, a, device("b", null, -50f))
        val controls = BleControls(selected = a.address)
        tracker.onSnapshot(packet)
        val before = tracker.state(true, controls, natural)
        assertEquals(0, before.detail!!.silentSeconds)
        assertTrue(before.unknownRows.isEmpty())
        tracker.onSnapshot(packet.copy(timestampNanos = 14 * sec))
        val later = tracker.state(true, controls.copy(showUnknown = true), natural)
        assertEquals(4, later.detail!!.silentSeconds)
        assertEquals(before.detail.history, later.detail.history)
        assertEquals(1, later.unknownRows.size)
        val search = controls.copy(filter = BleFilter(query = "找不到"))
        assertEquals(0, tracker.state(true, search, natural).matched)
        tracker.onSnapshot(snapshot(15 * sec, a.copy(rssiDbm = -76f, lastSeenNanos = 15 * sec)))
        val live = tracker.state(true, controls, natural)
        assertEquals(-76, live.rows.single().rssiDbm)
        assertEquals(0, live.unknownCount)
        tracker.reset()
        assertEquals(0, tracker.state(true, controls, natural).matched)
    }

    @Test
    fun `detail follows the selected device after it leaves the table`() {
        val tracker = BleScanTracker()
        val d = earbuds.copy(firstSeenNanos = 1 * sec)
        tracker.onSnapshot(snapshot(1 * sec, d.copy(lastSeenNanos = 1 * sec)))
        tracker.onSnapshot(snapshot(2 * sec, d.copy(lastSeenNanos = 2 * sec, rssiDbm = -50f)))
        val controls = BleControls(selected = d.address)
        val live = tracker.state(true, controls, natural).detail!!
        assertTrue(live.inRange)
        assertEquals(0, live.silentSeconds)
        assertEquals(1, live.seenSeconds)
        assertEquals(listOf(-48f, -50f), live.history.map { it.value })

        tracker.onSnapshot(snapshot(14 * sec))
        val gone = tracker.state(true, controls, natural).detail!!
        assertFalse(gone.inRange)
        assertEquals(12, gone.silentSeconds)
        assertTrue(gone.history.last().value.isNaN())

        // 历史也过期了：用选中时记下的那份
        tracker.onSnapshot(snapshot(80 * sec))
        val expired = tracker.state(true, controls, natural).detail!!
        assertEquals(d.address, expired.device.address)
        assertTrue(expired.history.isEmpty())

        // 不认识的地址、没有快照：没有详情
        assertNull(tracker.state(true, BleControls(selected = "nope"), natural).detail)
        tracker.reset()
        assertNull(tracker.state(true, controls, natural).detail)
        assertNull(tracker.state(true, controls, natural).scan)
    }

    @Test
    fun `state echoes the controls`() {
        val controls = BleControls(running = false, sort = BleSort.RECENT, filter = BleFilter(query = "x"))
        val state = BleScanTracker().state(false, controls, natural)
        assertFalse(state.present)
        assertFalse(state.running)
        assertEquals(BleSort.RECENT, state.sort)
        assertEquals("x", state.filter.query)
        assertNull(state.scan)
        assertTrue(state.rows.isEmpty())
    }

    @Test
    fun `the scan toggle is off only while a running scan is blocked`() {
        assertTrue(BleScanUiState(scan = BleScanState.SCANNING).canToggle)
        assertTrue(BleScanUiState(scan = null).canToggle)
        assertTrue(BleScanUiState(scan = BleScanState.FAILED).canToggle)
        assertFalse(BleScanUiState(scan = BleScanState.BLUETOOTH_OFF).canToggle)
        assertFalse(BleScanUiState(scan = BleScanState.LOCATION_OFF).canToggle)
        // 已经停下：总能继续
        assertTrue(BleScanUiState(running = false, scan = BleScanState.BLUETOOTH_OFF).canToggle)
        assertFalse(BleScanUiState(present = false).canToggle)
    }
    @Test
    fun `devices that cannot be recognised fold into one row`() {
        val more = device("00:00:00:00:E7:32", null, -84f)
        val tracker = BleScanTracker()
        tracker.onSnapshot(snapshot(10 * sec, *(all + more).toTypedArray()))
        val folded = tracker.state(true, BleControls(), natural)
        assertEquals(4, folded.rows.size)
        assertEquals(2, folded.unknownCount)
        assertTrue(folded.unknownRows.isEmpty())
        assertEquals(6, folded.matched)
        assertFalse(folded.capped)
        // 收着的也算在台数和柱子里
        assertEquals(6, folded.levels.size)
        val shown = tracker.state(true, BleControls(showUnknown = true), natural)
        assertEquals(listOf(unknown.address, more.address), shown.unknownRows.map { it.key })
        assertEquals(6, shown.shownRows)
        assertFalse(shown.capped)
        // 按地址尾搜索时直接列出来
        val searched = tracker.state(true, BleControls(filter = BleFilter(query = "E7:31")), natural)
        assertEquals(listOf(unknown.address), searched.rows.map { it.key })
        assertEquals(0, searched.unknownCount)
        // 一台也认不出时不是空表
        val lone = BleScanTracker().apply { onSnapshot(snapshot(10 * sec, unknown)) }.state(true, BleControls(), natural)
        assertTrue(lone.rows.isEmpty())
        assertNull(lone.emptyReason)
    }

    @Test
    fun `a nameless device is called by what it says it is`() {
        fun row(ad: BleAdData) = bleRow(device("00:00:00:00:3A:9F", null, -50f, ad = ad))
        // 自己报的种类在前，再写哪家的
        val watch = row(BleAdData(appearance = 0x00C1, manufacturerData = listOf(BleManufacturerData(0x027D, bytes(1)))))
        assertEquals("手表" to "华为", watch.brand to watch.maker)
        assertEquals("心率设备", row(BleAdData(serviceUuids = listOf(bleUuid16(0x180F), bleUuid16(0x180D)))).brand)
        // 只有分给公司的服务编号
        val member = row(BleAdData(serviceUuids = listOf(bleUuid16(0xFCF7))))
        assertEquals("荣耀" to null, member.brand to member.maker)
        assertTrue(row(BleAdData(flags = 6)).unknown)
        assertTrue(matchesFilter(device("a", null, -50f, ad = BleAdData(appearance = 0x00C1)), BleFilter(query = "手表")))
    }

    // ── 广播翻译接到页面上 ──

    private val airPodsAd = BleAdData(
        manufacturerData = listOf(
            BleManufacturerData(0x004C, bytes(0x07, 0x19, 0x01, 0x0E, 0x20, 0x2B, 0x99, 0x8F, 0x01, 0x00, 0x00, *IntArray(16))),
        ),
    )

    @Test
    fun `row brand prefers the translated name and carries at most two row facts`() {
        val row = bleRow(device("00:00:00:00:3A:9F", null, -50f, ad = airPodsAd))
        assertEquals("AirPods Pro", row.brand)
        assertEquals(listOf(FactLabel.LEFT, FactLabel.RIGHT), row.facts.map { it.label })
        assertEquals(FactValue.Level(90), row.facts[0].value)
        assertTrue(row.facts.size <= BLE_ROW_FACTS)
        // 认不出的仍然写公司名、信标类型；没有读数
        val plain = bleRow(device("00:00:00:00:3A:9F", null, -50f, ad = BleAdData(manufacturerData = listOf(BleManufacturerData(0x0075, bytes(1))))))
        assertEquals("Samsung", plain.brand)
        assertTrue(plain.facts.isEmpty())
        assertEquals(BRAND_IBEACON, bleRow(beacon).brand)
        assertNull(bleRow(band).brand)
    }

    @Test
    fun `row facts put a lone battery after the readings`() {
        val bthome = BleAdData(serviceData = listOf(BleServiceData(bleUuid16(0xFCD2), bytes(0x40, 0x01, 0x57, 0x02, 0xC4, 0x09, 0x03, 0xBF, 0x13))))
        val row = bleRow(device("00:00:00:00:3A:9F", null, -50f, ad = bthome))
        assertEquals(listOf(FactLabel.TEMPERATURE, FactLabel.HUMIDITY), row.facts.map { it.label })
        // 只有电量和一项读数时，电量还在，只是排到后面
        val two = BleAdData(serviceData = listOf(BleServiceData(bleUuid16(0xFCD2), bytes(0x40, 0x01, 0x57, 0x02, 0xC4, 0x09))))
        assertEquals(listOf(FactLabel.TEMPERATURE, FactLabel.BATTERY), bleRow(device("a", null, -50f, ad = two)).facts.map { it.label })
    }

    @Test
    fun `detail lists the translations`() {
        val detail = BleDetail(device("a", null, -50f, ad = airPodsAd), inRange = true, silentSeconds = 0, seenSeconds = 0, history = emptyList())
        assertEquals(listOf(BleKind.AIRPODS), detail.translations.map { it.kind })
        val none = BleDetail(band, inRange = true, silentSeconds = 0, seenSeconds = 0, history = emptyList())
        assertTrue(none.translations.isEmpty())
    }

    @Test
    fun `tracker applies the kind filter and counts stay unfiltered`() {
        val pods = device("00:00:00:00:AA:01", "耳机", -50f, ad = airPodsAd)
        val t = BleScanTracker()
        t.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, listOf(pods, band, tv), 10 * sec))
        val audio = t.state(true, BleControls(filter = BleFilter(group = BleKindGroup.AUDIO)), natural)
        assertEquals(listOf(pods.address), audio.rows.map { it.key })
        assertEquals(1, audio.matched)
        assertEquals(3, audio.total)
        assertEquals(BleKindGroup.AUDIO, audio.filter.group)
        val sensors = t.state(true, BleControls(filter = BleFilter(group = BleKindGroup.SENSOR)), natural)
        assertTrue(sensors.rows.isEmpty())
        assertEquals(3, sensors.total)
        // 回到「全部」
        assertEquals(3, t.state(true, BleControls(), natural).rows.size)
    }

    // ── 记着认出来的东西 ──

    @Test
    fun `a device is recognised again only when its broadcast changes`() {
        val known = BleIdentities()
        val pods = device("00:00:00:00:3A:9F", null, -50f, ad = airPodsAd)
        val first = known.of(pods)
        assertEquals("AirPods Pro", first.name)
        // 只是信号、时间变了：内容一样的广播不用重认，换了个对象也一样
        assertSame(first, known.of(pods.copy(rssiDbm = -60f, lastSeenNanos = 11 * sec, advertising = airPodsAd.copy())))
        // 名称、周期广播间隔、广播内容变了都要重认
        val renamed = known.of(pods.copy(name = "耳机"))
        assertNotSame(first, renamed)
        val periodic = known.of(pods.copy(name = "耳机", periodicIntervalMillis = 100))
        assertNotSame(renamed, periodic)
        val other = pods.copy(advertising = BleAdData(manufacturerData = listOf(BleManufacturerData(0x0075, bytes(1)))))
        assertEquals("Samsung", known.of(other).name)
        assertEquals(1, known.size)
    }

    @Test
    fun `a row keeps its object until something in it changes`() {
        val known = BleIdentities()
        val pods = device("00:00:00:00:3A:9F", null, -50f, ad = airPodsAd)
        val row = known.row(pods)
        assertEquals(bleRow(pods), row)
        // 取整后的信号没变：还是同一个对象
        assertSame(row, known.row(pods.copy(rssiDbm = -50.3f, lastSeenNanos = 11 * sec)))
        // 信号、能不能连接变了：和重新写一行一样
        val weaker = pods.copy(rssiDbm = -71f, connectable = false)
        assertEquals(bleRow(weaker), known.row(weaker))
        val renamed = weaker.copy(name = "耳机")
        assertEquals(bleRow(renamed), known.row(renamed))
    }

    @Test
    fun `devices that left are forgotten`() {
        val known = BleIdentities()
        all.forEach { known.row(it) }
        assertEquals(all.size, known.size)
        val row = known.row(tv)
        known.retain(listOf(tv))
        assertEquals(1, known.size)
        assertSame(row, known.row(tv))
        known.clear()
        assertEquals(0, known.size)
    }

    @Test
    fun `tracker hands out the same rows while nothing changed`() {
        val t = BleScanTracker()
        t.onSnapshot(snapshot(10 * sec, *all.toTypedArray()))
        val before = t.state(true, BleControls(), natural).rows
        // 一秒后只有电视的信号变了
        t.onSnapshot(snapshot(11 * sec, *all.map { it.copy(lastSeenNanos = 11 * sec, rssiDbm = if (it == tv) -72f else it.rssiDbm) }.toTypedArray()))
        val after = t.state(true, BleControls(), natural).rows
        assertEquals(before.map { it.key }, after.map { it.key })
        for ((old, new) in before.zip(after)) {
            if (new.key == tv.address) assertEquals(-72, new.rssiDbm) else assertSame(old, new)
        }
    }

    @Test
    fun `sorting by name falls back to pinyin`() {
        val t = BleScanTracker()
        t.onSnapshot(snapshot(10 * sec, band, earbuds, device("00:00:00:00:00:01", "电视", -90f)))
        assertEquals(listOf("电视", "耳机", "手环"), t.state(true, BleControls(sort = BleSort.NAME)).rows.map { it.name })
    }

    @Test
    fun `every kind filter option has a label`() {
        for (g in BLE_KIND_GROUPS) assertNotNull(groupRes(g))
        assertNull(rowLabelRes(FactLabel.STATE))
        assertEquals(dev.toolbox.R.string.blescan_tr_row_left, rowLabelRes(FactLabel.LEFT))
        assertEquals(labelRes(FactLabel.TEMPERATURE), rowLabelRes(FactLabel.TEMPERATURE))
    }

    // ── 广播音频 ──

    private val auracastAd = BleAdData(
        broadcastName = "Gate 12",
        serviceData = listOf(BleServiceData(bleUuid16(0x1852), bytes(0x56, 0x34, 0x12))),
    )

    @Test
    fun `broadcast audio row uses the short name and shows the broadcast name`() {
        val row = bleRow(device("00:00:00:00:00:AA", null, -60f, connectable = false, ad = auracastAd))
        assertEquals("广播音频", row.brand)
        assertEquals(listOf(FactLabel.BROADCAST_NAME), row.facts.map { it.label })
        assertEquals(FactValue.Text("Gate 12"), row.facts.single().value)
    }

    @Test
    fun `tracker carries whether the scan takes extended adverts`() {
        val t = BleScanTracker()
        assertNull(t.state(true, BleControls(), natural).extendedScan)
        t.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, listOf(band), 10 * sec, extendedScan = false))
        assertEquals(false, t.state(true, BleControls(), natural).extendedScan)
        t.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, listOf(band), 11 * sec, extendedScan = true))
        assertEquals(true, t.state(true, BleControls(), natural).extendedScan)
    }

    @Test
    fun `empty list reasons for the broadcast audio filter`() {
        val broadcast = BleFilter(group = BleKindGroup.BROADCAST_AUDIO)
        val scanning = BleScanUiState(scan = BleScanState.SCANNING, total = 3, filter = broadcast, extendedScan = true)
        assertEquals(BleEmpty.NO_BROADCAST, scanning.emptyReason)
        // 收不了扩展广播：不管附近有没有设备、叠没叠别的条件，都说本机收不了
        assertEquals(BleEmpty.BROADCAST_UNSUPPORTED, scanning.copy(extendedScan = false).emptyReason)
        assertEquals(BleEmpty.BROADCAST_UNSUPPORTED, scanning.copy(extendedScan = false, total = 0).emptyReason)
        assertEquals(
            BleEmpty.BROADCAST_UNSUPPORTED,
            scanning.copy(extendedScan = false, filter = broadcast.copy(connectableOnly = true)).emptyReason,
        )
        // 叠了别的条件：照常说「没有符合的」
        assertEquals(BleEmpty.NO_MATCH, scanning.copy(filter = broadcast.copy(query = "x")).emptyReason)
        // 搜索框里只有空格：筛选没生效，仍按只筛「广播音频」说
        assertEquals(BleEmpty.NO_BROADCAST, scanning.copy(filter = broadcast.copy(query = "  ")).emptyReason)
        // 还没收到任何广播：照常说「正在扫描」
        assertEquals(BleEmpty.NOTHING_YET, scanning.copy(total = 0).emptyReason)
        // 还不知道支不支持（null）时不下结论
        assertEquals(BleEmpty.NO_BROADCAST, scanning.copy(extendedScan = null).emptyReason)
        // 停下、等待、出错、刚开始仍然优先
        assertEquals(BleEmpty.STOPPED, scanning.copy(running = false, extendedScan = false).emptyReason)
        assertEquals(BleEmpty.WAITING, scanning.copy(scan = BleScanState.WAITING).emptyReason)
        assertEquals(BleEmpty.FAILED, scanning.copy(scan = BleScanState.FAILED).emptyReason)
        assertEquals(BleEmpty.STARTING, scanning.copy(scan = null).emptyReason)
        // 有行时不是空的
        assertNull(scanning.copy(rows = listOf(bleRow(band))).emptyReason)
    }

    @Test
    fun `empty list reasons without the broadcast filter are unchanged`() {
        val scanning = BleScanUiState(scan = BleScanState.SCANNING, extendedScan = false)
        assertEquals(BleEmpty.NOTHING_YET, scanning.emptyReason)
        assertEquals(BleEmpty.NO_MATCH, scanning.copy(total = 2).emptyReason)
        assertEquals(BleEmpty.NO_MATCH, scanning.copy(total = 2, filter = BleFilter(group = BleKindGroup.AUDIO)).emptyReason)
    }

    @Test
    fun `every broadcast audio label and code has text`() {
        assertEquals(dev.toolbox.R.string.blescan_aura_group, groupRes(BleKindGroup.BROADCAST_AUDIO))
        assertEquals(dev.toolbox.R.string.blescan_aura_name, labelRes(FactLabel.BROADCAST_NAME))
        assertEquals(dev.toolbox.R.string.blescan_tr_unknown, codeRes(dev.toolbox.feature.blescan.translate.ValueCode.UNKNOWN))
    }
}
