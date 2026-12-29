package dev.toolbox.core.source.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleDevicesTest {

    private val second = 1_000_000_000L

    private fun advert(
        address: String,
        rssi: Int,
        t: Long,
        name: String? = null,
        connectable: Boolean = false,
    ) = BleAdvert(address, name, rssi, connectable, t)

    // ── 地址尾 ──

    @Test
    fun `address tail is the last two octets in upper case`() {
        assertEquals("3A:9F", macTail("12:34:56:78:3a:9f"))
        assertEquals("C1:07", macTail(" AA:BB:CC:DD:C1:07 "))
        // 不是 XX:XX 格式的只取最后五个字符，太短的原样
        assertEquals("BCDEF", macTail("abcdef"))
        assertEquals("AB", macTail("ab"))
    }

    // ── RSSI 平滑 ──

    @Test
    fun `smoothing starts from the first value and follows time`() {
        assertEquals(-60f, smoothRssi(null, -60, 0L), 0f)
        // 一个时间常数后走了约 63%
        assertEquals(-60f + 20f * 0.632f, smoothRssi(-60f, -40, BLE_RSSI_TAU_NANOS), 0.05f)
        // 同一时刻（或时间倒退）不动
        assertEquals(-60f, smoothRssi(-60f, -40, 0L), 0f)
        assertEquals(-60f, smoothRssi(-60f, -40, -5 * second), 0f)
        // 很久以后基本等于新值
        assertEquals(-40f, smoothRssi(-60f, -40, 30 * second), 0.01f)
    }

    // ── 排序 ──

    @Test
    fun `devices are ranked by signal then address`() {
        val a = BleDevice("A", null, -70f, false, 0L)
        val b = BleDevice("B", null, -50f, false, 0L)
        val c = BleDevice("C", null, -70f, false, 0L)
        assertEquals(listOf("B", "A", "C"), rankByRssi(listOf(c, a, b)).map { it.address })
    }

    // ── 设备表 ──

    @Test
    fun `adverts from one address merge into one device`() {
        val table = BleDeviceTable()
        table.add(advert("X", -60, 0L, name = "手环"))
        table.add(advert("X", -60, second))
        table.add(advert("Y", -80, second))
        assertEquals(2, table.size)
        val devices = table.snapshot(second)
        assertEquals(listOf("X", "Y"), devices.map { it.address })
        // 扫描响应里没有名称：保留以前收到的
        assertEquals("手环", devices[0].name)
        assertNull(devices[1].name)
        assertEquals(second, devices[0].lastSeenNanos)
    }

    @Test
    fun `blank names do not replace a known name`() {
        val table = BleDeviceTable()
        table.add(advert("X", -60, 0L, name = "  "))
        assertNull(table.snapshot(0L).single().name)
        table.add(advert("X", -60, 1L, name = "键盘"))
        table.add(advert("X", -60, 2L, name = ""))
        assertEquals("键盘", table.snapshot(2L).single().name)
    }

    @Test
    fun `devices silent for longer than the ttl are dropped`() {
        val table = BleDeviceTable(ttlNanos = 10 * second)
        table.add(advert("old", -50, 0L))
        table.add(advert("new", -70, 5 * second))
        table.prune(10 * second)
        assertEquals(2, table.size)
        table.prune(11 * second)
        assertEquals(listOf("new"), table.snapshot(11 * second).map { it.address })
        table.clear()
        assertEquals(0, table.size)
    }

    @Test
    fun `connectable means a connectable advert within the ttl`() {
        val table = BleDeviceTable(ttlNanos = 10 * second)
        table.add(advert("X", -60, 0L, connectable = true))
        table.add(advert("X", -60, 8 * second, connectable = false))
        assertTrue(table.snapshot(8 * second).single().connectable)
        table.add(advert("X", -60, 12 * second, connectable = false))
        assertFalse(table.snapshot(12 * second).single().connectable)
    }

    @Test
    fun `rssi in the table is smoothed`() {
        val table = BleDeviceTable()
        table.add(advert("X", -80, 0L))
        table.add(advert("X", -40, 100_000_000L))
        val rssi = table.snapshot(100_000_000L).single().rssiDbm
        assertTrue("$rssi", rssi < -70f && rssi > -80f)
    }

    // ── 开始扫描的次数 ──

    @Test
    fun `five starts per window then wait until the oldest one leaves`() {
        val budget = ScanStartBudget(maxStarts = 5, windowMillis = 31_000L)
        repeat(5) { i ->
            assertEquals(0L, budget.waitMillis(i * 1_000L))
            budget.record(i * 1_000L)
        }
        // 第六次：等到第一次（0 ms）满 31 秒
        assertEquals(26_000L, budget.waitMillis(5_000L))
        assertEquals(1L, budget.waitMillis(30_999L))
        assertEquals(0L, budget.waitMillis(31_000L))
        budget.record(31_000L)
        // 第二次（1 s）还在窗口里，窗口里又是五次
        assertEquals(1_000L, budget.waitMillis(31_000L))
    }

    // ── 开久了重开 ──

    @Test
    fun `a scan is renewed after three minutes, counted from its own start`() {
        val budget = ScanStartBudget()
        val renew = ScanStartBudget.SCAN_RENEW_MILLIS
        budget.record(7_000L)
        assertFalse(budget.shouldRenew(7_000L, 7_000L))
        assertFalse(budget.shouldRenew(7_000L, 7_000L + renew - 1))
        assertTrue(budget.shouldRenew(7_000L, 7_000L + renew))
        // 重开以后从头算
        assertFalse(budget.shouldRenew(7_000L + renew, 7_000L + renew + 1_000L))
    }

    @Test
    fun `renewal waits while the start limit is used up`() {
        val budget = ScanStartBudget(maxStarts = 2, windowMillis = 31_000L)
        val renew = ScanStartBudget.SCAN_RENEW_MILLIS
        budget.record(renew - 2_000L)
        budget.record(renew - 1_000L)
        // 现在停掉就开不起来：接着扫，等最早的那次出了窗口
        assertFalse(budget.shouldRenew(0L, renew))
        assertFalse(budget.shouldRenew(0L, renew + 28_999L))
        assertTrue(budget.shouldRenew(0L, renew + 29_000L))
    }

    @Test
    fun `scanning for hours never nears the system time limit or the start limit`() {
        val budget = ScanStartBudget()
        var started = 0L
        var longest = 0L
        budget.record(started)
        // 和扫描时一样每秒看一次，连着扫三小时
        for (now in 1_000L..3 * 3_600_000L step 1_000L) {
            longest = maxOf(longest, now - started)
            if (!budget.shouldRenew(started, now)) continue
            assertEquals(0L, budget.waitMillis(now))
            budget.record(now)
            started = now
        }
        // 系统的时限见过最短的是 5 分钟，每次都离它一分钟以上（重开的次数用完时最多再等半分钟）
        assertTrue("$longest", longest + ScanStartBudget.SCAN_START_WINDOW_MILLIS <= 4 * 60_000L)
        assertEquals(3 * 3_600_000L, started)
    }

    // ── 扩展广播、周期广播 ──

    @Test
    fun `periodic interval converts from 1250 microsecond units`() {
        assertEquals(100, periodicIntervalMillis(80))
        assertEquals(8, periodicIntervalMillis(6))
        assertNull(periodicIntervalMillis(0))
        assertNull(periodicIntervalMillis(-1))
    }

    @Test
    fun `extended stays true until the device leaves the table`() {
        val table = BleDeviceTable()
        table.add(BleAdvert("X", null, -60, false, 0L, extended = true, periodicIntervalMillis = 100))
        // 之后只收到旧式广播、不带周期间隔：两项都记着
        table.add(BleAdvert("X", null, -60, false, second))
        val d = table.snapshot(second).single()
        assertTrue(d.extended)
        assertEquals(100, d.periodicIntervalMillis)
        // 周期间隔换成最近报出的那个
        table.add(BleAdvert("X", null, -60, false, 2 * second, extended = true, periodicIntervalMillis = 50))
        assertEquals(50, table.snapshot(2 * second).single().periodicIntervalMillis)
        // 消失后再出现，从头记
        table.prune(2 * second + BLE_DEVICE_TTL_NANOS + 1)
        table.add(BleAdvert("X", null, -60, false, 20 * second))
        val again = table.snapshot(20 * second).single()
        assertFalse(again.extended)
        assertNull(again.periodicIntervalMillis)
        // 只发旧式广播的设备
        table.add(advert("Y", -70, 20 * second))
        assertFalse(table.snapshot(20 * second).first { it.address == "Y" }.extended)
    }

    @Test
    fun `a scan the system stopped with the screen off is paused until it has had time to resume`() {
        val pause = ScreenOffPause()
        fun at(second: Double, heard: Boolean, dark: Boolean) = pause.paused((second * 1e9).toLong(), heard) { dark }
        // 亮着屏，附近没有设备：是真的没有
        assertFalse(at(0.0, heard = false, dark = false))
        // 熄屏了还收得到：没停
        assertFalse(at(1.0, heard = true, dark = true))
        // 收不到了
        assertTrue(at(2.0, heard = false, dark = true))
        assertTrue(at(600.0, heard = false, dark = true))
        // 刚亮屏，还没收到第一条
        assertTrue(at(601.0, heard = false, dark = false))
        assertTrue(at(602.0, heard = false, dark = false))
        assertFalse(at(603.0, heard = false, dark = false))
        // 一收到就算恢复了
        assertTrue(at(700.0, heard = false, dark = true))
        assertFalse(at(701.0, heard = true, dark = false))
    }
}

class ExtendedScanChoiceTest {

    @Test
    fun `extended scan follows the switch and the hardware`() {
        val on = ExtendedScanChoice(enabled = true)
        assertTrue(on.wants(supported = true))
        assertFalse(on.wants(supported = false))
        assertEquals(true, on.report(true))
        assertEquals(false, on.report(false))
    }

    @Test
    fun `switch off reports no conclusion instead of unsupported`() {
        val off = ExtendedScanChoice(enabled = false)
        assertFalse(off.wants(supported = true))
        assertNull(off.report(false))
    }

    @Test
    fun `falls back to legacy after the system rejects extended scanning`() {
        val choice = ExtendedScanChoice(enabled = true)
        // 别的错误、或被拒的本来就是旧式扫描：不改
        choice.onStartFailed(featureUnsupported = false, wasExtended = true)
        assertTrue(choice.wants(supported = true))
        choice.onStartFailed(featureUnsupported = true, wasExtended = false)
        assertTrue(choice.wants(supported = true))
        // 扩展扫描被回「功能不支持」：下次改用旧式，快照说收不了
        choice.onStartFailed(featureUnsupported = true, wasExtended = true)
        assertFalse(choice.wants(supported = true))
        assertEquals(false, choice.report(false))
    }

    @Test
    fun `only the fallback to legacy may restart at once`() {
        val choice = ExtendedScanChoice(enabled = true)
        // 别的错误、旧式扫描也被拒：当作出错，等一会儿再试
        assertFalse(choice.onStartFailed(featureUnsupported = false, wasExtended = true))
        assertFalse(choice.onStartFailed(featureUnsupported = true, wasExtended = false))
        // 扩展扫描被拒：改用旧式扫描，马上再开，不用先显示出错
        assertTrue(choice.onStartFailed(featureUnsupported = true, wasExtended = true))
        assertFalse(choice.wants(supported = true))
        // 改用旧式以后再被拒，就是真的出错了
        assertFalse(choice.onStartFailed(featureUnsupported = true, wasExtended = choice.wants(supported = true)))
    }

    @Test
    fun `packets are kept per device, newest last, sharing equal bytes`() {
        val table = BleDeviceTable()
        val a = BleBytes(byteArrayOf(2, 1, 6))
        repeat(BLE_PACKETS_KEPT + 5) { i ->
            table.add(BleAdvert("X", null, -60 - i % 3, true, i * 1_000_000L, raw = BleBytes(byteArrayOf(2, 1, 6))))
        }
        val packets = table.packets("X")
        assertEquals(BLE_PACKETS_KEPT, packets.size)
        assertEquals((BLE_PACKETS_KEPT + 4) * 1_000_000L, packets.last().timeNanos)
        assertEquals(a, packets.last().data)
        assertTrue(packets.all { it.data === packets.first().data })
        assertTrue(table.packets("Y").isEmpty())
    }

    @Test
    fun `padding after the last segment is cut off`() {
        assertEquals("02 01 06", BleBytes(trimAdvertising(byteArrayOf(2, 1, 6, 0, 0, 0))).hex())
        assertEquals("", BleBytes(trimAdvertising(ByteArray(31))).hex())
        // 长度写得比剩下的还长：原样留着
        assertEquals("09 01 06", BleBytes(trimAdvertising(byteArrayOf(9, 1, 6))).hex())
    }
}
