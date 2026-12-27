package dev.toolbox.feature.trackers

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.blescan.translate.AppleKind
import dev.toolbox.feature.blescan.translate.TrackerNetwork
import dev.toolbox.feature.blescan.translate.TrackerState
import dev.toolbox.feature.blescan.translate.appleAd
import dev.toolbox.feature.blescan.translate.serviceAd
import dev.toolbox.feature.blescan.translate.zeros
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerLogTest {

    private val sec = 1_000_000_000L
    private val min = 60 * sec

    /** 和主人分开的 AirTag（离线查找的完整帧，状态字节 0x10）。 */
    private val airTag = appleAd(0x12, 0x19, 0x10, *zeros(24))

    /** 离线的苹果手机、电脑（状态字节的设备类型为 0）。 */
    private val offlineIphone = appleAd(0x12, 0x19, 0x00, *zeros(24))

    /** 在主人身边的配件（短帧）。 */
    private val nearOwner = appleAd(0x12, 0x02, 0x24, 0x00)

    private val smartTagSeparated = serviceAd(0xFD5A, 0x13)
    private val tile = serviceAd(0xFEED, 0x01)
    private val ordinary = BleAdData(localName = "Mi Band")

    private fun device(address: String, ad: BleAdData, rssi: Float = -60f, t: Long = 0L) =
        BleDevice(address, null, rssi, true, t, advertising = ad)

    private fun snapshot(t: Long, vararg devices: BleDevice, state: BleScanState = BleScanState.SCANNING, failure: Int? = null) =
        BleScanSnapshot(state, devices.toList(), t, failure)

    /** 从 [from] 到 [to]（含）每 [step] 一份快照；[devices] 给出那一刻快照里有哪些。 */
    private fun TrackerLog.feed(from: Long, to: Long, step: Long = sec, devices: (Long) -> List<BleDevice>) {
        var t = from
        while (t <= to) {
            onSnapshot(BleScanSnapshot(BleScanState.SCANNING, devices(t), t))
            t += step
        }
    }

    private fun TrackerLog.rows() = state(present = true, running = true).let { it.separated + it.others }

    @Test
    fun `same address for eleven minutes is lingering from the tenth minute`() {
        val log = TrackerLog()
        log.feed(0, 9 * min + 59 * sec) { listOf(device("A", airTag)) }
        assertFalse(log.state(true, true).separated.single().lingering)
        log.feed(10 * min, 10 * min) { listOf(device("A", airTag)) }
        val row = log.state(true, true).separated.single()
        assertTrue(row.lingering)
        assertEquals(600, row.nearbySeconds)
        log.feed(10 * min + sec, 11 * min) { listOf(device("A", airTag)) }
        assertTrue(log.state(true, true).separated.single().lingering)
    }

    @Test
    fun `near owner is never lingering`() {
        val log = TrackerLog()
        log.feed(0, 20 * min, step = 10 * sec) { listOf(device("A", nearOwner)) }
        val state = log.state(true, true)
        assertTrue(state.separated.isEmpty())
        val row = state.others.single()
        assertEquals(TrackerState.NEAR_OWNER, row.sighting.state)
        assertFalse(row.lingering)
        assertEquals(0, state.separatedNow)
        assertEquals(1, state.nearby)
    }

    @Test
    fun `present in only half the snapshots is not lingering`() {
        val log = TrackerLog()
        var i = 0
        log.feed(0, 11 * min) { listOfNotNull(device("A", airTag).takeIf { i++ % 2 == 0 }) }
        // 最后一份（第 661 份，下标 660）里有它
        val row = log.state(true, true).separated.single()
        assertTrue(row.present)
        assertFalse(row.lingering)
    }

    @Test
    fun `offline apple devices go to the second card and never count`() {
        val log = TrackerLog()
        log.feed(0, 15 * min, step = 10 * sec) { listOf(device("P", offlineIphone)) }
        val state = log.state(true, true)
        assertTrue(state.separated.isEmpty())
        val row = state.others.single()
        assertEquals(AppleKind.DEVICE, row.sighting.appleKind)
        assertEquals(TrackerState.SEPARATED, row.sighting.state)
        assertFalse(row.lingering)
        assertEquals(0, state.separatedNow)
        assertEquals(1, state.nearby)
    }

    @Test
    fun `paused time does not count towards the duration`() {
        val log = TrackerLog()
        log.feed(0, 4 * min) { listOf(device("A", airTag)) }
        log.onPaused()
        // 停了 5 分钟再继续：9 分钟起接着扫，扫描着的时间到 14 分钟时只有 9 分钟
        log.feed(9 * min, 14 * min) { listOf(device("A", airTag)) }
        var row = log.state(true, true).separated.single()
        assertEquals(9 * 60, row.nearbySeconds)
        assertFalse(row.lingering)
        assertEquals(9 * 60, log.state(true, true).watchedSeconds)
        log.feed(14 * min + sec, 15 * min) { listOf(device("A", airTag)) }
        row = log.state(true, true).separated.single()
        assertEquals(10 * 60, row.nearbySeconds)
        assertTrue(row.lingering)
    }

    @Test
    fun `a long gap between snapshots counts as at most two seconds`() {
        val log = TrackerLog()
        log.onSnapshot(snapshot(0, device("A", airTag)))
        log.onSnapshot(snapshot(10 * min, device("A", airTag)))
        assertEquals(2, log.state(true, true).watchedSeconds)
    }

    @Test
    fun `gone for four minutes keeps the same item`() {
        val log = TrackerLog()
        log.feed(0, 2 * min) { listOf(device("A", airTag)) }
        log.feed(2 * min + sec, 6 * min) { emptyList() }
        val gone = log.state(true, true).separated.single()
        assertNull(gone.rssiDbm)
        assertEquals(4 * 60, gone.goneSeconds)
        assertEquals(0, log.state(true, true).separatedNow)
        log.feed(6 * min + sec, 7 * min) { listOf(device("A", airTag)) }
        val back = log.state(true, true).separated.single()
        assertNull(back.goneSeconds)
        // firstSeen 没变：在附近的时长从 0 分钟算起
        assertEquals(7 * 60, back.nearbySeconds)
    }

    @Test
    fun `gone for six minutes is dropped and comes back as a new item`() {
        val log = TrackerLog()
        log.feed(0, 2 * min) { listOf(device("A", airTag)) }
        log.feed(2 * min + sec, 8 * min) { emptyList() }
        assertEquals(0, log.size)
        log.feed(8 * min + sec, 9 * min) { listOf(device("A", airTag)) }
        // 8 分 01 秒第一次见到，到 9 分钟是 59 秒
        assertEquals(59, log.state(true, true).separated.single().nearbySeconds)
    }

    @Test
    fun `at most fifty items and the one not seen longest goes`() {
        val log = TrackerLog()
        for (i in 0..50) {
            log.onSnapshot(snapshot(i * sec, device("T%02d".format(i), tile)))
        }
        assertEquals(50, log.size)
        val addresses = log.rows().map { it.address }.toSet()
        assertFalse("T00" in addresses)
        assertTrue("T01" in addresses)
        assertTrue("T50" in addresses)
    }

    @Test
    fun `a crowd of offline apple devices does not push out a separated tracker`() {
        val log = TrackerLog()
        // 地铁里：55 台离线的苹果手机信号都比那个 AirTag 强，同一份快照里一起出现
        val crowd = (0 until 55).map { device("P%02d".format(it), offlineIphone, rssi = -40f - it * 0.5f) }
        for (i in 0..2) {
            log.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, crowd + device("TAG", airTag, rssi = -95f), i * sec))
            assertEquals(50, log.size)
            val state = log.state(true, true)
            assertEquals("TAG", state.separated.single().address)
            assertEquals(1, state.separatedNow)
        }
        assertEquals(2, log.state(true, true).separated.single().nearbySeconds)
    }

    @Test
    fun `counts are not capped with the table`() {
        val log = TrackerLog()
        // 人多的地方：一份快照里认出 70 个，表只记 50 个，数量照实说
        val crowd = (0 until 69).map { device("T%02d".format(it), tile, rssi = -40f - it * 0.5f) }
        for (i in 0..1) {
            log.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, crowd + device("TAG", airTag, rssi = -95f), i * sec))
            assertEquals(50, log.size)
            val state = log.state(true, true)
            assertEquals(70, state.nearby)
            assertEquals(69, state.othersTotal)
            assertEquals(1, state.separatedNow)
            assertEquals(TRACKER_OTHER_ROWS, state.others.size)
        }
    }

    @Test
    fun `capping drops second card items that are gone before present ones`() {
        val log = TrackerLog(maxItems = 3)
        log.onSnapshot(snapshot(0, device("S", airTag), device("G", tile, rssi = -40f)))
        log.onSnapshot(snapshot(sec, device("S", airTag), device("T1", tile, rssi = -90f), device("T2", tile, rssi = -80f)))
        // G 已经消失：信号再强也先删它
        assertEquals(listOf("S", "T2", "T1"), log.rows().map { it.address })
    }

    @Test
    fun `resuming after a stop does not mark the table gone while the scan refills`() {
        val log = TrackerLog()
        log.feed(0, 60 * sec) { listOf(device("A", airTag), device("B", airTag), device("T", tile)) }
        log.onPaused()
        // 数据源重新开始扫描时第一份是空表，接着各设备陆续回来
        log.onSnapshot(snapshot(200 * sec))
        var state = log.state(true, true)
        assertEquals(2, state.separatedNow)
        assertEquals(3, state.nearby)
        assertTrue((state.separated + state.others).all { it.goneSeconds == null && it.rssiDbm != null })
        log.feed(201 * sec, 209 * sec) { listOf(device("A", airTag)) }
        state = log.state(true, true)
        assertEquals(2, state.separatedNow)
        assertEquals(3, state.nearby)
        // 重新扫满 10 秒还没回来的才算消失
        log.feed(210 * sec, 210 * sec) { listOf(device("A", airTag)) }
        state = log.state(true, true)
        assertEquals(1, state.separatedNow)
        assertEquals(listOf("A", "B"), state.separated.map { it.address })
        assertNull(state.separated[0].goneSeconds)
        assertEquals(10, state.separated[1].goneSeconds)
        assertEquals(10, state.others.single().goneSeconds)
    }

    @Test
    fun `a gap in the snapshots is treated as a restart of the scan`() {
        val log = TrackerLog()
        log.feed(0, 60 * sec) { listOf(device("A", airTag)) }
        // 退到后台又回来：没有停止扫描，但数据源重新开始了，第一份是空表
        log.onSnapshot(snapshot(65 * sec))
        val row = log.state(true, true).separated.single()
        assertNull(row.goneSeconds)
        assertEquals(1, log.state(true, true).separatedNow)
    }

    @Test
    fun `cards are split and sorted`() {
        val log = TrackerLog()
        log.onSnapshot(snapshot(0, device("S1", airTag, rssi = -80f)))
        log.onSnapshot(
            snapshot(
                sec,
                device("S1", airTag, rssi = -80f),
                device("S2", smartTagSeparated, rssi = -50f),
                device("N1", nearOwner, rssi = -70f),
                device("T1", tile, rssi = -55f),
                device("P1", offlineIphone, rssi = -90f),
                device("X1", ordinary, rssi = -40f),
            ),
        )
        val state = log.state(true, true)
        // 第一张：待得最久的在最上，不按信号
        assertEquals(listOf("S1", "S2"), state.separated.map { it.address })
        assertEquals(TrackerNetwork.SAMSUNG_SMARTTAG, state.separated[1].sighting.network)
        // 第二张：信号强的在前；普通设备不进表
        assertEquals(listOf("T1", "N1", "P1"), state.others.map { it.address })
        assertEquals(3, state.othersTotal)
        assertEquals(2, state.separatedNow)
        assertEquals(5, state.nearby)
    }

    @Test
    fun `counts only include items still in the snapshot`() {
        val log = TrackerLog()
        log.onSnapshot(snapshot(0, device("S1", airTag), device("S2", airTag), device("T1", tile)))
        log.onSnapshot(snapshot(sec, device("S1", airTag)))
        val state = log.state(true, true)
        assertEquals(2, state.separated.size)
        assertEquals(1, state.separatedNow)
        assertEquals(1, state.nearby)
        // 消失的排在还在的后面
        assertEquals(listOf("T1"), state.others.map { it.address })
        assertEquals(1, state.others.single().goneSeconds)
    }

    @Test
    fun `second card is capped`() {
        val log = TrackerLog()
        val devices = (0 until 25).map { device("T%02d".format(it), tile, rssi = -40f - it) }
        log.onSnapshot(BleScanSnapshot(BleScanState.SCANNING, devices, 0))
        val state = log.state(true, true)
        assertEquals(TRACKER_OTHER_ROWS, state.others.size)
        assertEquals(25, state.othersTotal)
        assertEquals("T00", state.others.first().address)
    }

    @Test
    fun `second card keeps its order through small signal swaps`() {
        val log = TrackerLog()
        for (i in 0..9) {
            // 两台差 3 dB，每秒互相超过一次
            val (a, b) = if (i % 2 == 0) -60f to -63f else -63f to -60f
            log.onSnapshot(snapshot(i * sec, device("A", tile, rssi = a), device("B", nearOwner, rssi = b)))
            assertEquals(listOf("A", "B"), log.state(true, true).others.map { it.address })
        }
        // 差得够多才换
        log.onSnapshot(snapshot(10 * sec, device("A", tile, rssi = -70f), device("B", nearOwner, rssi = -60f)))
        assertEquals(listOf("B", "A"), log.state(true, true).others.map { it.address })
    }

    @Test
    fun `state changes follow the latest sighting`() {
        val log = TrackerLog()
        log.onSnapshot(snapshot(0, device("A", nearOwner)))
        assertEquals(1, log.state(true, true).others.size)
        log.onSnapshot(snapshot(sec, device("A", airTag)))
        val state = log.state(true, true)
        assertTrue(state.others.isEmpty())
        assertEquals(TrackerState.SEPARATED, state.separated.single().sighting.state)
    }

    @Test
    fun `replayed or older snapshots are ignored`() {
        val log = TrackerLog()
        log.onSnapshot(snapshot(5 * sec, device("A", airTag)))
        log.onSnapshot(snapshot(5 * sec, device("A", airTag), device("B", airTag)))
        log.onSnapshot(snapshot(4 * sec, device("C", airTag)))
        assertEquals(listOf("A"), log.rows().map { it.address })
    }

    @Test
    fun `non scanning snapshots freeze the table and the clock`() {
        val log = TrackerLog()
        log.feed(0, 60 * sec) { listOf(device("A", airTag)) }
        log.onSnapshot(snapshot(61 * sec, state = BleScanState.BLUETOOTH_OFF))
        val off = log.state(true, true)
        assertEquals(BleScanState.BLUETOOTH_OFF, off.scan)
        assertTrue(off.blocked)
        assertTrue(off.separated.single().present)
        assertEquals(60, off.watchedSeconds)
        log.onSnapshot(snapshot(62 * sec, state = BleScanState.FAILED, failure = 2))
        assertEquals(2, log.state(true, true).failureCode)
        // 重新开始：中断的时间不算
        log.onSnapshot(snapshot(120 * sec, device("A", airTag)))
        assertEquals(60, log.state(true, true).watchedSeconds)
    }

    @Test
    fun `reset clears everything`() {
        val log = TrackerLog()
        log.feed(0, 30 * sec) { listOf(device("A", airTag)) }
        log.reset()
        val state = log.state(true, true)
        assertEquals(0, log.size)
        assertNull(state.scan)
        assertEquals(0, state.watchedSeconds)
        // 时间戳也重新开始，比原来早的快照照样收
        log.onSnapshot(snapshot(sec, device("B", airTag)))
        assertEquals(listOf("B"), log.rows().map { it.address })
    }

    @Test
    fun `spans put separated trackers first and the longest within each kind first`() {
        val log = TrackerLog()
        log.feed(0, 2 * min) { t ->
            listOfNotNull(device("near", nearOwner), device("tag", airTag).takeIf { t >= min }, device("tile", tile).takeIf { t >= 90 * sec })
        }
        val spans = log.state(true, true).spans
        assertEquals(listOf(TrackerSpan(60, true), TrackerSpan(120, false), TrackerSpan(30, false)), spans)
        // 不在附近的不画，最多 TRACKER_SPANS 根
        log.feed(2 * min + sec, 3 * min) { (1..8).map { device("d$it", nearOwner) } }
        assertEquals(TRACKER_SPANS, log.state(true, true).spans.size)
        assertTrue(log.state(true, true).spans.none { it.separated })
    }

    @Test
    fun `span scale is the smallest step that fits`() {
        assertEquals(300, spanScaleSeconds(0))
        assertEquals(300, spanScaleSeconds(300))
        assertEquals(600, spanScaleSeconds(301))
        assertEquals(3600, spanScaleSeconds(42 * 60))
        assertEquals(40_000, spanScaleSeconds(40_000))
    }

    @Test
    fun `whole minutes and dbm text`() {
        assertEquals(0, wholeMinutes(59))
        assertEquals(1, wholeMinutes(60))
        assertEquals(12, wholeMinutes(12 * 60 + 59))
        assertEquals(0, wholeMinutes(-5))
        assertEquals("−61", trackerDbm(-61))
        assertEquals("0", trackerDbm(0))
    }
}
