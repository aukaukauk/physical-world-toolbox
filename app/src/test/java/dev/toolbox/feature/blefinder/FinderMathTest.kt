package dev.toolbox.feature.blefinder

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderMathTest {

    private val sec = 1_000_000_000L

    private fun device(address: String, rssi: Float, lastSeen: Long, name: String? = null, ad: BleAdData? = null) =
        BleDevice(address, name, rssi, true, lastSeen, advertising = ad)

    private fun snapshot(now: Long, vararg devices: BleDevice, state: BleScanState = BleScanState.SCANNING) =
        BleScanSnapshot(state, devices.toList(), now)

    private fun bytes(vararg v: Int) = BleBytes(ByteArray(v.size) { v[it].toByte() })

    // ── 热度和间隔 ──

    @Test
    fun `heat maps minus 95 to 0 and minus 45 to 1 linearly and clamps`() {
        assertEquals(0f, heat(-95f), 1e-6f)
        assertEquals(0.5f, heat(-70f), 1e-6f)
        assertEquals(1f, heat(-45f), 1e-6f)
        assertEquals(0f, heat(-120f), 0f)
        assertEquals(1f, heat(-20f), 0f)
    }

    @Test
    fun `beep interval falls geometrically from 1600 to 120 ms`() {
        assertEquals(1600, beepIntervalMillis(0f))
        assertEquals(837, beepIntervalMillis(0.25f))
        assertEquals(438, beepIntervalMillis(0.5f))
        assertEquals(229, beepIntervalMillis(0.75f))
        assertEquals(120, beepIntervalMillis(1f))
        var last = Int.MAX_VALUE
        for (i in 0..100) {
            val v = beepIntervalMillis(i / 100f)
            assertTrue("heat ${i / 100f}", v <= last)
            last = v
        }
    }

    @Test
    fun `beep interval clamps heat outside 0 to 1`() {
        assertEquals(1600, beepIntervalMillis(-1f))
        assertEquals(120, beepIntervalMillis(2f))
    }

    // ── 振动间隔 ──

    @Test
    fun `fast beeps vibrate only every 250 ms or more`() {
        var last: Long? = null
        val vibrated = mutableListOf<Long>()
        for (t in 0L..2000L step 120L) {
            if (shouldVibrate(t, last)) {
                vibrated += t
                last = t
            }
        }
        assertEquals(0L, vibrated.first())
        vibrated.zipWithNext().forEach { (a, b) -> assertTrue("$a → $b", b - a >= VIBRATE_MIN_GAP_MILLIS) }
        assertEquals(listOf(0L, 360L, 720L, 1080L, 1440L, 1800L), vibrated)
    }

    @Test
    fun `slow beeps vibrate every time`() {
        var last: Long? = null
        var count = 0
        for (t in 0L..4000L step 400L) {
            if (shouldVibrate(t, last)) {
                count++
                last = t
            }
        }
        assertEquals(11, count)
    }

    // ── 趋势 ──

    private fun feed(tracker: TrendTracker, values: List<Float>, startSec: Int = 0): List<FinderTrend> =
        values.mapIndexed { i, v -> tracker.update(v, (startSec + i) * sec) }

    @Test
    fun `constant signal settles for six seconds then stays steady`() {
        val trends = feed(TrendTracker(), List(20) { -70f })
        assertTrue(trends.take(6).all { it == FinderTrend.SETTLING })
        assertTrue(trends.drop(6).all { it == FinderTrend.STEADY })
    }

    @Test
    fun `rising signal turns warmer and back to steady once it stops rising`() {
        val tracker = TrendTracker()
        val rising = feed(tracker, List(10) { -90f + 2f * it })
        assertTrue(FinderTrend.WARMER in rising)
        assertEquals(FinderTrend.WARMER, rising.last())
        val flat = feed(tracker, List(30) { -72f }, startSec = 10)
        assertEquals(FinderTrend.WARMER, flat.first())
        assertEquals(FinderTrend.STEADY, flat.last())
    }

    @Test
    fun `falling signal turns colder`() {
        val trends = feed(TrendTracker(), List(12) { -60f - 2f * it })
        assertEquals(FinderTrend.COLDER, trends.last())
        assertFalse(FinderTrend.WARMER in trends)
    }

    @Test
    fun `alternating three dB jitter stays steady in either phase`() {
        for (phase in 0..1) {
            val trends = feed(TrendTracker(), List(40) { -70f + if ((it + phase) % 2 == 0) 3f else -3f })
            assertTrue("phase $phase: $trends", trends.drop(6).all { it == FinderTrend.STEADY })
        }
    }

    @Test
    fun `trend thresholds have hysteresis`() {
        // 先跳到「在变近」，再让信号停在比慢线高约 2 dB 的位置：门槛是 4 dB，但已经在「变近」时要低于 1 dB 才退回
        val tracker = TrendTracker(settleNanos = 0L)
        tracker.update(-80f, 0L)
        assertEquals(FinderTrend.WARMER, tracker.update(-70f, sec))
        assertEquals(FinderTrend.WARMER, tracker.update(-76.1f, 2 * sec))
        // 同样的差值从「差不多」出发不会进「变近」
        val fresh = TrendTracker(settleNanos = 0L)
        fresh.update(-78.46f, 0L)
        assertEquals(FinderTrend.STEADY, fresh.update(-76.1f, sec))
    }

    // ── 跟着目标 ──

    @Test
    fun `missing target is silent and the silence counts up from the start`() {
        val tracker = FinderTracker()
        val a = tracker.onSnapshot(snapshot(100 * sec, device("BB", -60f, 100 * sec)), "AA")
        assertFalse(a.heard)
        assertNull(a.intervalMillis)
        assertNull(a.rssiDbm)
        assertEquals(0, a.silentSeconds)
        tracker.onSnapshot(snapshot(101 * sec), "AA")
        tracker.onSnapshot(snapshot(102 * sec), "AA")
        val b = tracker.onSnapshot(snapshot(103 * sec), "AA")
        assertEquals(3, b.silentSeconds)
        assertNull(b.device)
    }

    @Test
    fun `target last heard six seconds ago counts as not heard`() {
        val tracker = FinderTracker()
        val r = tracker.onSnapshot(snapshot(100 * sec, device("AA", -60f, 94 * sec)), "AA")
        assertFalse(r.heard)
        assertNull(r.intervalMillis)
        assertEquals(6, r.silentSeconds)
        assertNotNull(r.device)
    }

    @Test
    fun `target heard gives heat interval and comes back after a gap`() {
        val tracker = FinderTracker()
        val first = tracker.onSnapshot(snapshot(10 * sec, device("AA", -70f, 10 * sec)), "AA")
        assertTrue(first.heard)
        assertEquals(-70f, first.rssiDbm!!, 0f)
        assertEquals(0.5f, first.heat!!, 1e-6f)
        assertEquals(438, first.intervalMillis)
        assertEquals(FinderTrend.SETTLING, first.trend)
        // 不在表里但最后一条广播还在 5 秒内：照样算收得到
        val brief = tracker.onSnapshot(snapshot(12 * sec), "AA")
        assertTrue(brief.heard)
        assertEquals(-70f, brief.rssiDbm!!, 0f)
        for (t in 13..19) tracker.onSnapshot(snapshot(t * sec), "AA")
        val gone = tracker.onSnapshot(snapshot(20 * sec), "AA")
        assertFalse(gone.heard)
        assertEquals(10, gone.silentSeconds)
        val back = tracker.onSnapshot(snapshot(21 * sec, device("AA", -66f, 21 * sec)), "AA")
        assertTrue(back.heard)
        assertEquals(0, back.silentSeconds)
        assertNotNull(back.intervalMillis)
    }

    @Test
    fun `silence counts from when the scan came back, not from before it stopped`() {
        val tracker = FinderTracker()
        for (t in 1..10) tracker.onSnapshot(snapshot(t * sec, device("AA", -60f, t * sec)), "AA")
        // 中间扫描停过（退到后台）：两份快照隔了 40 秒，回来的第一份是空表
        val back = tracker.onSnapshot(snapshot(50 * sec), "AA")
        assertFalse(back.heard)
        assertEquals(0, back.silentSeconds)
        for (t in 51..59) tracker.onSnapshot(snapshot(t * sec), "AA")
        assertEquals(10, tracker.onSnapshot(snapshot(60 * sec), "AA").silentSeconds)
    }

    @Test
    fun `best only rises and near starts at minus 45`() {
        val tracker = FinderTracker()
        assertEquals(-70f, tracker.onSnapshot(snapshot(1 * sec, device("AA", -70f, 1 * sec)), "AA").bestDbm!!, 0f)
        assertEquals(-55f, tracker.onSnapshot(snapshot(2 * sec, device("AA", -55f, 2 * sec)), "AA").bestDbm!!, 0f)
        val weaker = tracker.onSnapshot(snapshot(3 * sec, device("AA", -80f, 3 * sec)), "AA")
        assertEquals(-55f, weaker.bestDbm!!, 0f)
        assertFalse(weaker.near)
        val close = tracker.onSnapshot(snapshot(4 * sec, device("AA", -40f, 4 * sec)), "AA")
        assertTrue(close.near)
        assertEquals(-40f, close.bestDbm!!, 0f)
        assertEquals(BEEP_FASTEST_MILLIS, close.intervalMillis)
    }

    @Test
    fun `nothing is heard while the scan is not running`() {
        val tracker = FinderTracker()
        val r = tracker.onSnapshot(snapshot(5 * sec, device("AA", -60f, 5 * sec), state = BleScanState.WAITING), "AA")
        assertFalse(r.heard)
        assertNull(r.intervalMillis)
    }

    @Test
    fun `history keeps one point per heard snapshot`() {
        val tracker = FinderTracker()
        tracker.onSnapshot(snapshot(1 * sec, device("AA", -70f, 1 * sec)), "AA")
        val r = tracker.onSnapshot(snapshot(2 * sec, device("AA", -68f, 2 * sec)), "AA")
        assertEquals(listOf(-70f, -68f), r.history.map { it.value })
    }

    // ── 换了地址的候选 ──

    private val band = device("AA", -60f, 0L, name = "Mi Band")

    @Test
    fun `one same-named device elsewhere is the candidate`() {
        val other = device("CC", -62f, sec, name = "Mi Band")
        assertEquals(other, sameLooking(band, snapshot(sec, other, device("DD", -70f, sec, name = "Watch"))))
    }

    @Test
    fun `two same-named devices give no candidate`() {
        val s = snapshot(sec, device("CC", -62f, sec, name = "Mi Band"), device("DD", -64f, sec, name = "Mi Band"))
        assertNull(sameLooking(band, s))
    }

    @Test
    fun `an unnamed target gives no candidate`() {
        val target = device("AA", -60f, 0L)
        assertNull(sameLooking(target, snapshot(sec, device("CC", -62f, sec))))
    }

    @Test
    fun `no candidate while the target is still in the table`() {
        val s = snapshot(sec, device("AA", -60f, sec, name = "Mi Band"), device("CC", -62f, sec, name = "Mi Band"))
        assertNull(sameLooking(band, s))
    }

    @Test
    fun `same name but a different recognised kind is not a candidate`() {
        val test = BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, bytes(1, 2, 3, 4))))
        val other = device("CC", -62f, sec, name = "Mi Band", ad = test)
        assertNull(sameLooking(band, snapshot(sec, other)))
    }

    @Test
    fun `test adverts with the same data are candidates even without a name`() {
        val ad = BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, bytes(9, 8, 7, 6))))
        val target = device("AA", -60f, 0L, ad = ad)
        val same = device("CC", -62f, sec, ad = ad)
        val different = device("DD", -62f, sec, ad = BleAdData(manufacturerData = listOf(BleManufacturerData(0xFFFF, bytes(1, 1, 1, 1)))))
        assertEquals(same, sameLooking(target, snapshot(sec, same, different)))
        assertNull(sameLooking(target, snapshot(sec, different)))
    }

    // ── 格式 ──

    @Test
    fun `formats dbm and seconds with the root locale`() {
        assertEquals("−52", FinderFormat.dbm(-52.4f))
        assertEquals("0", FinderFormat.dbm(-0.3f))
        assertEquals("0.4", FinderFormat.seconds(438))
        assertEquals("1.6", FinderFormat.seconds(1600))
        assertEquals("0.1", FinderFormat.seconds(120))
    }
}
