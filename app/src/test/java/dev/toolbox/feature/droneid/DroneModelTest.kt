package dev.toolbox.feature.droneid

import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SEC = 1_000_000_000L

private fun basicId(serial: String) = DroneMessage.BasicId(idType = 1, uaType = 2, id = serial)

private fun loc(lat: Double? = 31.2304, lon: Double? = 121.4737) = DroneMessage.Location(
    status = 2, heightAboveGround = false, directionDeg = 215.0, speedHorizontal = 10.0, speedVertical = 2.0,
    latitude = lat, longitude = lon, altitudeBaro = null, altitudeGeo = 110.0, height = 50.0, timestampSeconds = null,
)

private fun system(lat: Double? = 31.2314, lon: Double? = 121.4737) = DroneMessage.System(0, lat, lon, null, null)

class DroneTableTest {

    @Test
    fun `id then location from one address become one drone with both`() {
        val t = DroneTable()
        t.add("A", -70, 1 * SEC, false, listOf(basicId("S1")))
        t.add("A", -72, 2 * SEC, false, listOf(loc()))
        val rows = t.rows(2 * SEC)
        assertEquals(1, rows.size)
        assertEquals("S1", rows.single().basicId?.id)
        assertNotNull(rows.single().location)
        assertEquals(-72, rows.single().rssiDbm)
    }

    @Test
    fun `an empty decode does not create a drone`() {
        val t = DroneTable()
        t.add("A", -70, 1 * SEC, false, emptyList())
        assertEquals(0, t.size)
    }

    @Test
    fun `eleven seconds of silence is stale, ten is not`() {
        val t = DroneTable()
        t.add("A", -70, 0, false, listOf(loc()))
        assertFalse(t.rows(10 * SEC).single().stale)
        val row = t.rows(11 * SEC).single()
        assertTrue(row.stale)
        assertEquals(11, row.secondsAgo)
    }

    @Test
    fun `after 121 seconds the drone is removed`() {
        val t = DroneTable()
        t.add("A", -70, 0, false, listOf(loc()))
        t.prune(120 * SEC)
        assertEquals(1, t.size)
        t.prune(121 * SEC)
        assertEquals(0, t.size)
    }

    @Test
    fun `two addresses reporting the same serial merge into the newer`() {
        val t = DroneTable()
        t.add("OLD", -80, 1 * SEC, false, listOf(basicId("S1"), DroneMessage.OperatorId(0, "OP1")))
        t.add("NEW", -60, 5 * SEC, true, listOf(loc()))
        assertEquals(2, t.size)
        t.add("NEW", -61, 6 * SEC, true, listOf(basicId("S1")))
        val rows = t.rows(6 * SEC)
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals("NEW", row.key)
        assertEquals("OP1", row.operatorId?.id)
        assertNotNull(row.location)
        assertTrue(row.longRange)
    }

    @Test
    fun `an absorbed address keeps feeding the merged drone`() {
        val t = DroneTable()
        // 同一台发射端用两个地址：A 发蓝牙 4 广播，B 发长距离广播
        t.add("A", -70, 1 * SEC, false, listOf(basicId("S1")))
        t.add("B", -80, 2 * SEC, true, listOf(basicId("S1"), loc()))
        assertEquals(1, t.size)
        // A 之后不带编号的广播进合并后的那一项，不再多出一张「未报编号」的卡
        t.add("A", -71, 3 * SEC, false, listOf(loc()))
        assertEquals(1, t.size)
        val row = t.rows(3 * SEC).single()
        assertEquals("S1", row.basicId?.id)
        assertEquals(0, row.secondsAgo)
    }

    @Test
    fun `the long range tag and signal hold while both kinds of advert keep coming`() {
        val t = DroneTable()
        // 同一个地址轮流发：每秒一条长距离、四条蓝牙 4，谁最后到都不改标签和信号
        for (s in 0 until 5) {
            t.add("A", -60, s * SEC, true, listOf(loc()))
            for (k in 1..4) t.add("A", -70, s * SEC + k * SEC / 5, false, listOf(loc()))
            val row = t.rows(s * SEC + 4 * SEC / 5).single()
            assertTrue(row.longRange)
            assertEquals(-60, row.rssiDbm)
        }
        // 长距离停了 10 秒以上：回到蓝牙 4，信号也只看蓝牙 4 的
        for (s in 5..16) t.add("A", -70, s * SEC, false, listOf(loc()))
        val row = t.rows(16 * SEC).single()
        assertFalse(row.longRange)
        assertEquals(-70, row.rssiDbm)
    }

    @Test
    fun `live drones keep their order whichever was heard last`() {
        val t = DroneTable()
        t.add("A", -70, 1 * SEC, false, listOf(basicId("S1")))
        t.add("B", -70, 2 * SEC, false, listOf(basicId("S2")))
        for (s in 3..8) {
            val (first, second) = if (s % 2 == 0) "A" to "B" else "B" to "A"
            t.add(first, -70, s * SEC, false, listOf(loc()))
            t.add(second, -70, s * SEC + SEC / 2, false, listOf(loc()))
            assertEquals(listOf("A", "B"), t.rows(s * SEC + SEC / 2).map { it.key })
        }
        // 信号断了的沉到下面
        t.add("B", -70, 20 * SEC, false, listOf(loc()))
        assertEquals(listOf("B", "A"), t.rows(20 * SEC).map { it.key })
    }

    @Test
    fun `different serials stay apart`() {
        val t = DroneTable()
        t.add("A", -80, 1 * SEC, false, listOf(basicId("S1")))
        t.add("B", -80, 2 * SEC, false, listOf(basicId("S2")))
        assertEquals(2, t.size)
    }

    @Test
    fun `more than ten keeps the ten heard most recently`() {
        val t = DroneTable()
        for (i in 0 until 12) t.add("D$i", -70, i * SEC, false, listOf(loc()))
        val rows = t.rows(12 * SEC)
        assertEquals(10, rows.size)
        assertEquals((2..11).map { "D$it" }, rows.map { it.key })
    }

    @Test
    fun `serial number is preferred for the title over a session id`() {
        val t = DroneTable()
        t.add("A", -70, 1 * SEC, false, listOf(DroneMessage.BasicId(4, 2, "SESSION"), basicId("S1")))
        assertEquals("S1", t.rows(1 * SEC).single().basicId?.id)
    }

    @Test
    fun `an older callback does not overwrite signal and time`() {
        val t = DroneTable()
        t.add("A", -60, 5 * SEC, false, listOf(loc()))
        t.add("A", -90, 3 * SEC, true, listOf(basicId("S1")))
        val row = t.rows(5 * SEC).single()
        assertEquals(-60, row.rssiDbm)
        assertFalse(row.longRange)
        assertEquals("S1", row.basicId?.id)
    }
}

class DroneFormatTest {

    @Test
    fun `position has five decimals`() {
        assertEquals("31.23040, 121.47370", formatDronePosition(31.2304, 121.4737))
        assertEquals("−33.86000, 151.21000", formatDronePosition(-33.86, 151.21))
        assertNull(formatDronePosition(31.0, null))
    }

    @Test
    fun `vertical speed carries a sign and zero has none`() {
        assertEquals("−1.5 m/s", formatDroneVerticalSpeed(-1.5))
        assertEquals("+2.0 m/s", formatDroneVerticalSpeed(2.0))
        assertEquals("0.0 m/s", formatDroneVerticalSpeed(0.0))
        assertEquals("0.0 m/s", formatDroneVerticalSpeed(-0.01))
        assertNull(formatDroneVerticalSpeed(null))
    }

    @Test
    fun `heights speeds directions and signal`() {
        assertEquals("50 m", formatDroneMeters(50.4))
        assertEquals("−12 m", formatDroneMeters(-12.0))
        assertEquals("10.0 m/s", formatDroneSpeed(10.0))
        assertEquals("215°", formatDroneDirection(215.0))
        assertEquals("−78 dBm", formatDroneRssi(-78))
    }

    @Test
    fun `operator distance uses the two broadcast coordinates`() {
        val d = droneOperatorDistance(loc(), system())
        assertEquals(110.9, d!!, 0.5)
        assertEquals("111 m", formatDroneDistance(d))
        assertEquals("0 m", formatDroneDistance(droneOperatorDistance(loc(), system(31.2304, 121.4737))))
        assertEquals("1.5 km", formatDroneDistance(1_500.0))
        assertNull(droneOperatorDistance(loc(lat = null), system()))
        assertNull(droneOperatorDistance(loc(), system(lon = null)))
        assertNull(droneOperatorDistance(loc(), null))
        assertNull(formatDroneDistance(null))
    }
}

class DroneIdReducerTest {

    private fun advert(address: String, t: Long, frame: String = "0D 01 $LOCATION_HEX", longRange: Boolean = false) =
        DroneInput.Scan(BleServiceScan.Advert(address, -70, t, hexBytes(frame), longRange))

    private fun scanState(state: BleScanState, longRange: Boolean = false, code: Int? = null) =
        DroneInput.Scan(BleServiceScan.State(state, longRange, code))

    @Test
    fun `starts with no scan state and the starting chip`() {
        val s = DroneIdReducer().state()
        assertNull(s.scan)
        assertEquals(DroneChip.STARTING, s.chip)
        assertEquals(DroneLine.STARTING, s.line)
    }

    @Test
    fun `adverts do not emit, ticks do`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING, longRange = true))
        assertNull(r.reduce(advert("A", 1 * SEC)))
        val s = r.reduce(DroneInput.Tick(1 * SEC))!!
        assertEquals(1, s.drones.size)
        assertEquals(1, s.heardNow)
        assertEquals(DroneChip.LISTENING, s.chip)
        assertEquals(DroneLine.LONG_RANGE, s.line)
    }

    @Test
    fun `invalid frames never become drones`() {
        val r = DroneIdReducer()
        r.reduce(advert("A", 1 * SEC, frame = "0D 01 F2 18 01 $LOCATION_HEX"))
        assertTrue(r.reduce(DroneInput.Tick(1 * SEC))!!.drones.isEmpty())
    }

    @Test
    fun `legacy only line when long range is unavailable`() {
        val r = DroneIdReducer()
        assertEquals(DroneLine.LEGACY_ONLY, r.reduce(scanState(BleScanState.SCANNING))!!.line)
    }

    @Test
    fun `stale drones are not counted and old ones are dropped`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING))
        r.reduce(advert("A", 0))
        val stale = r.reduce(DroneInput.Tick(11 * SEC))!!
        assertEquals(1, stale.drones.size)
        assertEquals(0, stale.heardNow)
        assertTrue(r.reduce(DroneInput.Tick(121 * SEC))!!.drones.isEmpty())
    }

    @Test
    fun `stopping keeps the cards frozen and resuming starts over`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING))
        r.reduce(advert("A", 1 * SEC))
        r.reduce(DroneInput.Tick(2 * SEC))
        val stopped = r.reduce(DroneInput.Running(false))!!
        assertFalse(stopped.running)
        assertEquals(DroneChip.STOPPED, stopped.chip)
        assertEquals(DroneLine.STOPPED, stopped.line)
        assertEquals(1, stopped.drones.size)
        assertTrue(stopped.showsCount)
        assertTrue(stopped.canToggle)
        val resumed = r.reduce(DroneInput.Running(true))!!
        assertNull(resumed.scan)
        assertEquals(DroneChip.STARTING, resumed.chip)
        assertEquals(1, resumed.drones.size)
    }

    @Test
    fun `the same running value twice does nothing`() {
        assertNull(DroneIdReducer().reduce(DroneInput.Running(true)))
    }

    @Test
    fun `bluetooth off clears the drones and blocks the toggle`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING))
        r.reduce(advert("A", 1 * SEC))
        val off = r.reduce(scanState(BleScanState.BLUETOOTH_OFF))!!
        assertTrue(off.drones.isEmpty())
        assertTrue(off.blocked)
        assertFalse(off.canToggle)
        assertEquals(DroneChip.BLOCKED, off.chip)
    }

    @Test
    fun `waiting and failure keep the cards and say why`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING))
        r.reduce(advert("A", 1 * SEC))
        val waiting = r.reduce(scanState(BleScanState.WAITING))!!
        assertEquals(DroneChip.WAITING, waiting.chip)
        assertEquals(DroneLine.WAITING, waiting.line)
        assertEquals(1, waiting.drones.size)
        assertFalse(waiting.showsCount)
        val failed = r.reduce(scanState(BleScanState.FAILED, code = 2))!!
        assertEquals(DroneChip.FAILED, failed.chip)
        assertEquals(2, failed.failureCode)
        assertTrue(failed.canToggle)
    }

    @Test
    fun `reset clears everything`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING, longRange = true))
        r.reduce(advert("A", 1 * SEC))
        val s = r.reduce(DroneInput.Reset)!!
        assertTrue(s.drones.isEmpty())
        assertNull(s.scan)
        assertFalse(s.longRange)
    }

    @Test
    fun `an empty list says why it is empty`() {
        val r = DroneIdReducer()
        assertEquals(DroneEmpty.STARTING, r.state().empty)
        assertEquals(DroneEmpty.LISTENING, r.reduce(scanState(BleScanState.SCANNING))!!.empty)
        assertEquals(DroneEmpty.WAITING, r.reduce(scanState(BleScanState.WAITING))!!.empty)
        assertEquals(DroneEmpty.FAILED, r.reduce(scanState(BleScanState.FAILED, code = 2))!!.empty)
        assertEquals(DroneEmpty.STOPPED, r.reduce(DroneInput.Running(false))!!.empty)
        assertEquals(DroneEmpty.STARTING, r.reduce(DroneInput.Running(true))!!.empty)
    }

    @Test
    fun `a list with drones has no empty reason`() {
        val r = DroneIdReducer()
        r.reduce(scanState(BleScanState.SCANNING))
        r.reduce(advert("A", 1 * SEC))
        assertNull(r.reduce(DroneInput.Tick(1 * SEC))!!.empty)
        assertNull(r.reduce(DroneInput.Running(false))!!.empty)
        assertNull(r.reduce(scanState(BleScanState.WAITING))!!.empty)
    }

    @Test
    fun `absent hardware cannot toggle`() {
        assertFalse(DroneIdUiState(present = false).canToggle)
    }
}
