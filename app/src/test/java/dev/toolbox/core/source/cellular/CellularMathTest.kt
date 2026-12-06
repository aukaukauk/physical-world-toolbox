package dev.toolbox.core.source.cellular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularMathTest {

    private val lte = CellSignal(CellRat.LTE, power = -97, quality = -11, sinr = 14)
    private val nr = CellSignal(CellRat.NR, power = -88, quality = -10, sinr = 20)

    // ── 无效值 ──

    @Test
    fun `unavailable and out of range values are dropped`() {
        assertNull(CellularMath.valid(CellularMath.UNAVAILABLE, CellularMath.LTE_RSRP))
        assertNull(CellularMath.valid(0, CellularMath.LTE_RSRP))
        assertNull(CellularMath.valid(-141, CellularMath.LTE_RSRP))
        assertEquals(-140, CellularMath.valid(-140, CellularMath.LTE_RSRP))
        assertEquals(-44, CellularMath.valid(-44, CellularMath.LTE_RSRP))
        assertNull(CellularMath.valid(504, CellularMath.LTE_PCI))
        assertEquals(1007, CellularMath.valid(1007, CellularMath.NR_PCI))
        assertEquals(0, CellularMath.valid(0, CellularMath.EARFCN))
    }

    // ── 数据卡 ──

    @Test
    fun `data subscription takes the first valid candidate in order`() {
        // 顺序：当前数据卡（通话时的临时切换也算）、默认数据卡、默认卡
        assertEquals(3, CellularMath.dataSubscription(listOf(3, 2, 1)))
        assertEquals(2, CellularMath.dataSubscription(listOf(-1, 2, 1)))
        // Android 10 没有 getActiveDataSubscriptionId（null），退到默认数据卡、默认卡
        assertEquals(2, CellularMath.dataSubscription(listOf(null, 2, 1)))
        assertEquals(1, CellularMath.dataSubscription(listOf(null, -1, 1)))
        assertEquals(0, CellularMath.dataSubscription(listOf(null, 0, 1)))
        assertEquals(CellularMath.INVALID_SUBSCRIPTION_ID, CellularMath.dataSubscription(listOf(null, -1, -1)))
        assertEquals(CellularMath.INVALID_SUBSCRIPTION_ID, CellularMath.dataSubscription(emptyList()))
    }

    // ── 主读数、制式 ──

    @Test
    fun `NSA uses the LTE anchor as primary, SA uses NR`() {
        assertEquals(lte, CellularMath.primary(listOf(nr, lte)))
        assertEquals(CellMode.NR_NSA, CellularMath.modeOf(listOf(nr, lte)))
        assertEquals(nr, CellularMath.primary(listOf(nr)))
        assertEquals(CellMode.NR_SA, CellularMath.modeOf(listOf(nr)))
        assertEquals(CellMode.LTE, CellularMath.modeOf(listOf(lte)))
        assertNull(CellularMath.primary(emptyList()))
        assertNull(CellularMath.modeOf(emptyList()))
    }

    @Test
    fun `a leg with a valid power wins over one without`() {
        val lteNoPower = CellSignal(CellRat.LTE, power = null, quality = -12)
        assertEquals(nr, CellularMath.primary(listOf(lteNoPower, nr)))
        // 都没有主读数时照样选一路（质量可能还有）
        assertEquals(lteNoPower, CellularMath.primary(listOf(CellSignal(CellRat.NR, null), lteNoPower)))
    }

    @Test
    fun `older RATs degrade to their own mode`() {
        val wcdma = CellSignal(CellRat.WCDMA, power = -85, quality = -8)
        val gsm = CellSignal(CellRat.GSM, power = -75)
        assertEquals(CellMode.WCDMA, CellularMath.modeOf(listOf(wcdma)))
        assertEquals(CellMode.GSM, CellularMath.modeOf(listOf(gsm)))
        assertEquals(CellMode.TDSCDMA, CellularMath.modeOf(listOf(CellSignal(CellRat.TDSCDMA, -90))))
        assertEquals(CellMode.CDMA, CellularMath.modeOf(listOf(CellSignal(CellRat.CDMA, -80))))
        assertEquals(wcdma, CellularMath.primary(listOf(gsm, wcdma)))
    }

    // ── 大状态 ──

    @Test
    fun `airplane beats everything, then no SIM`() {
        assertEquals(CellState.AIRPLANE, CellularMath.stateOf(true, true, true, CellularMath.SERVICE_IN, listOf(lte)))
        assertEquals(CellState.NO_SIM, CellularMath.stateOf(false, false, true, CellularMath.SERVICE_OUT, emptyList()))
        // 卡的状态还不确定时不说没有卡
        assertNull(CellularMath.stateOf(false, false, false, null, emptyList()))
    }

    @Test
    fun `valid signal or in-service means in service, otherwise no service`() {
        assertEquals(CellState.IN_SERVICE, CellularMath.stateOf(false, true, true, null, listOf(lte)))
        assertEquals(CellState.IN_SERVICE, CellularMath.stateOf(false, true, true, CellularMath.SERVICE_IN, emptyList()))
        assertEquals(CellState.NO_SERVICE, CellularMath.stateOf(false, true, true, CellularMath.SERVICE_OUT, emptyList()))
        assertEquals(
            CellState.NO_SERVICE,
            CellularMath.stateOf(false, true, true, CellularMath.SERVICE_EMERGENCY_ONLY, listOf(CellSignal(CellRat.LTE, null))),
        )
        assertEquals(CellState.NO_SERVICE, CellularMath.stateOf(false, true, true, CellularMath.SERVICE_POWER_OFF, emptyList()))
        assertNull(CellularMath.stateOf(false, true, true, null, emptyList()))
    }

    @Test
    fun `reading drops signals unless in service`() {
        val live = CellularMath.reading(CellState.IN_SERVICE, listOf(nr, lte), 1, 5L)
        assertEquals(CellularReading(CellState.IN_SERVICE, CellMode.NR_NSA, lte, 1, 5L, signals = listOf(nr, lte)), live)

        val unknown = CellularMath.reading(null, listOf(lte), null, 6L)
        assertEquals(lte, unknown.primary)

        val off = CellularMath.reading(CellState.NO_SERVICE, listOf(lte), 0, 7L)
        assertNull(off.primary)
        assertNull(off.mode)
        assertEquals(0, off.slotIndex)

        assertNull(CellularMath.reading(CellState.IN_SERVICE, listOf(lte), -1, 8L).slotIndex)
    }

    @Test
    fun `reading carries all signals and bandwidths only while in service`() {
        val live = CellularMath.reading(CellState.IN_SERVICE, listOf(lte, nr), 0, 5L, listOf(20_000, 100_000))
        assertEquals(listOf(lte, nr), live.signals)
        assertEquals(listOf(20_000, 100_000), live.cellBandwidthsKhz)

        // 范围外的带宽去掉
        val odd = CellularMath.reading(CellState.IN_SERVICE, listOf(lte), 0, 5L, listOf(0, 20_000, CellularMath.UNAVAILABLE))
        assertEquals(listOf(20_000), odd.cellBandwidthsKhz)

        val off = CellularMath.reading(CellState.NO_SERVICE, listOf(lte, nr), 0, 7L, listOf(20_000))
        assertTrue(off.signals.isEmpty())
        assertTrue(off.cellBandwidthsKhz.isEmpty())

        val airplane = CellularMath.reading(CellState.AIRPLANE, listOf(lte), 0, 7L, listOf(20_000))
        assertTrue(airplane.signals.isEmpty())
        assertTrue(airplane.cellBandwidthsKhz.isEmpty())
    }

    @Test
    fun `cqi takes the lower median of valid reports`() {
        assertEquals(7, CellularMath.cqiOf(listOf(7)))
        assertEquals(9, CellularMath.cqiOf(listOf(3, 9, 12)))
        assertNull(CellularMath.cqiOf(emptyList()))
        assertNull(CellularMath.cqiOf(listOf(16)))
        assertEquals(4, CellularMath.cqiOf(listOf(4, 16, 8)))
        assertEquals(5, CellularMath.cqiOf(listOf(12, 5, 0, 9)))
    }

    @Test
    fun `display registration failure maps to a reason`() {
        assertEquals(
            CellDisplayUnavailable.NEEDS_PHONE_PERMISSION,
            CellularMath.displayFailure(SecurityException("READ_PHONE_STATE")),
        )
        assertEquals(CellDisplayUnavailable.FAILED, CellularMath.displayFailure(IllegalStateException()))
        assertEquals(CellDisplayUnavailable.FAILED, CellularMath.displayFailure(IllegalArgumentException()))
    }

    // ── 信号的时间 ──

    @Test
    fun `a signal keeps the time stamped on it`() {
        val sec = 1_000_000_000L
        val now = 300 * sec
        // Android 11 起：系统缓存里来的旧信号保留原来的时间（4 分钟前），不当成刚收到
        assertEquals(60 * sec, CellularMath.signalNanos(stampMillis = 60_000L, cached = true, nowNanos = now))
        assertEquals(299 * sec, CellularMath.signalNanos(stampMillis = 299_000L, cached = false, nowNanos = now))
        // 时间戳比现在还晚：按现在
        assertEquals(now, CellularMath.signalNanos(stampMillis = 301_000L, cached = false, nowNanos = now))
    }

    @Test
    fun `without a stamp only a change callback counts as now`() {
        val now = 300_000_000_000L
        // Android 10：刚变了才报的按现在，缓存里来的不知道多旧
        assertEquals(now, CellularMath.signalNanos(stampMillis = null, cached = false, nowNanos = now))
        assertEquals(CellularMath.SIGNAL_TIME_UNKNOWN, CellularMath.signalNanos(stampMillis = null, cached = true, nowNanos = now))
        // 时间戳是 0 当作没有
        assertEquals(CellularMath.SIGNAL_TIME_UNKNOWN, CellularMath.signalNanos(stampMillis = 0L, cached = true, nowNanos = now))
        assertEquals(now, CellularMath.signalNanos(stampMillis = 0L, cached = false, nowNanos = now))
    }

    // ── 小区身份 ──

    private val anchor = CellIdentityInfo(CellRat.LTE, true, listOf(3), pci = 214, channel = 1650, bandwidthKhz = 20_000)
    private val nrLeg = CellIdentityInfo(CellRat.NR, true, listOf(78), pci = 500, channel = 636_666)
    private val neighbours = listOf(
        CellIdentityInfo(CellRat.LTE, false, pci = 87),
        CellIdentityInfo(CellRat.LTE, false, pci = 301),
        CellIdentityInfo(CellRat.NR, false, pci = 12),
    )

    @Test
    fun `serving cell matches the primary RAT, neighbours are the unregistered ones`() {
        val cells = listOf(nrLeg) + neighbours + anchor
        assertEquals(anchor, CellularMath.servingCell(cells, CellRat.LTE))
        assertEquals(nrLeg, CellularMath.servingCell(cells, CellRat.NR))
        assertEquals(nrLeg, CellularMath.servingCell(cells, CellRat.GSM))
        assertNull(CellularMath.servingCell(neighbours, CellRat.LTE))
        assertEquals(3, CellularMath.neighborCount(cells))
        assertEquals(0, CellularMath.neighborCount(emptyList()))
    }

    @Test
    fun `band labels`() {
        assertEquals("B3", CellularMath.bandLabel(anchor))
        assertEquals("n78", CellularMath.bandLabel(nrLeg))
        assertEquals("B3/B66", CellularMath.bandLabel(anchor.copy(bands = listOf(3, 66, 3))))
        // 系统没报告频段时 LTE 按 EARFCN 推，NR 不推
        assertEquals("B3", CellularMath.bandLabel(anchor.copy(bands = emptyList())))
        assertEquals("B41", CellularMath.bandLabel(anchor.copy(bands = emptyList(), channel = 40_936)))
        assertNull(CellularMath.bandLabel(nrLeg.copy(bands = emptyList())))
        assertNull(CellularMath.bandLabel(anchor.copy(bands = emptyList(), channel = null)))
        assertNull(CellularMath.bandLabel(CellIdentityInfo(CellRat.WCDMA, true, listOf(1), channel = 10_713)))
    }

    @Test
    fun `lte band from earfcn`() {
        assertEquals(1, CellularMath.lteBandOf(100))
        assertEquals(3, CellularMath.lteBandOf(1650))
        assertEquals(8, CellularMath.lteBandOf(3590))
        assertEquals(38, CellularMath.lteBandOf(37_900))
        assertEquals(39, CellularMath.lteBandOf(38_400))
        assertEquals(40, CellularMath.lteBandOf(39_000))
        assertEquals(66, CellularMath.lteBandOf(66_786))
        assertNull(CellularMath.lteBandOf(15_000))
        assertNull(CellularMath.lteBandOf(-1))
    }

    @Test
    fun `bandwidth in MHz`() {
        assertEquals("20", CellularMath.bandwidthMhz(20_000))
        assertEquals("1.4", CellularMath.bandwidthMhz(1_400))
        assertEquals("3", CellularMath.bandwidthMhz(3_000))
        assertNull(CellularMath.bandwidthMhz(CellularMath.UNAVAILABLE))
        assertNull(CellularMath.bandwidthMhz(0))
        assertNull(CellularMath.bandwidthMhz(null))
    }
}
