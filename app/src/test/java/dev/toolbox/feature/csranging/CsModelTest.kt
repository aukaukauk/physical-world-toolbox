package dev.toolbox.feature.csranging

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.bleUuid16
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CsModelTest {

    // ── 本机能不能测 ──

    @Test
    fun `support follows sdk then hardware`() {
        assertEquals(CsSupport.TOO_OLD, csSupport(35, true))
        assertEquals(CsSupport.TOO_OLD, csSupport(35, false))
        assertEquals(CsSupport.NO_HARDWARE, csSupport(36, false))
        assertEquals(CsSupport.CHECKING, csSupport(36, true))
    }

    @Test
    fun `availability values map to states`() {
        assertEquals(CsSupport.READY, csAvailability(3))
        assertEquals(CsSupport.BLUETOOTH_OFF, csAvailability(1))
        assertEquals(CsSupport.NO_HARDWARE, csAvailability(0))
        assertEquals(CsSupport.UNAVAILABLE, csAvailability(2))
        assertEquals(CsSupport.UNAVAILABLE, csAvailability(4))
        assertEquals(CsSupport.NO_HARDWARE, csAvailability(null))
        assertEquals(CsSupport.UNAVAILABLE, csAvailability(CS_AVAILABILITY_ERROR))
    }

    // ── 候选对端 ──

    private fun device(
        address: String,
        rssi: Float,
        uuids: List<String>,
        connectable: Boolean = true,
        name: String? = null,
    ) = BleDevice(
        address = address,
        name = name,
        rssiDbm = rssi,
        connectable = connectable,
        lastSeenNanos = 0L,
        advertising = BleAdData(serviceUuids = uuids),
    )

    private val ras = bleUuid16(0x185B)

    @Test
    fun `candidates drop non-connectable and unrelated devices`() {
        val list = csCandidates(
            listOf(
                device("AA:00:00:00:00:01", -40f, listOf(CS_MARKER_UUID), connectable = false),
                device("AA:00:00:00:00:02", -45f, listOf(bleUuid16(0x180F))),
                device("AA:00:00:00:00:03", -50f, emptyList()),
                device("AA:00:00:00:00:04", -60f, listOf(ras)),
            ),
        )
        assertEquals(listOf("AA:00:00:00:00:04"), list.map { it.address })
        assertFalse(list.single().marked)
        assertEquals("00:04", list.single().tail)
        assertEquals(-60, list.single().rssiDbm)
    }

    @Test
    fun `marked devices come first even when weaker, then by signal`() {
        val list = csCandidates(
            listOf(
                device("AA:00:00:00:00:01", -40f, listOf(ras)),
                device("AA:00:00:00:00:02", -80f, listOf(CS_MARKER_UUID)),
                device("AA:00:00:00:00:03", -55f, listOf(ras)),
                device("AA:00:00:00:00:04", -70f, listOf(bleUuid16(0x1800), CS_MARKER_UUID.uppercase())),
            ),
        )
        assertEquals(
            listOf("AA:00:00:00:00:04", "AA:00:00:00:00:02", "AA:00:00:00:00:01", "AA:00:00:00:00:03"),
            list.map { it.address },
        )
        assertEquals(listOf(true, true, false, false), list.map { it.marked })
    }

    @Test
    fun `candidates are capped at twenty`() {
        val many = (0 until 25).map { i -> device("AA:00:00:00:00:%02X".format(i), -40f - i, listOf(ras)) }
        val list = csCandidates(many)
        assertEquals(CS_CANDIDATE_LIMIT, list.size)
        assertEquals("AA:00:00:00:00:00", list.first().address)
        assertEquals("AA:00:00:00:00:13", list.last().address)
    }

    @Test
    fun `empty reason follows scan state`() {
        val one = listOf(CsCandidate("A", null, "A", -50, true))
        assertNull(csEmptyReason(CsPhase.SCANNING, BleScanState.SCANNING, one))
        assertEquals(CsEmptyReason.NOT_STARTED, csEmptyReason(CsPhase.IDLE, null, emptyList()))
        assertEquals(CsEmptyReason.STARTING, csEmptyReason(CsPhase.SCANNING, null, emptyList()))
        assertEquals(CsEmptyReason.SCANNING, csEmptyReason(CsPhase.SCANNING, BleScanState.SCANNING, emptyList()))
        assertEquals(CsEmptyReason.THROTTLED, csEmptyReason(CsPhase.SCANNING, BleScanState.WAITING, emptyList()))
        assertEquals(CsEmptyReason.FAILED, csEmptyReason(CsPhase.SCANNING, BleScanState.FAILED, emptyList()))
        assertEquals(CsEmptyReason.BLOCKED, csEmptyReason(CsPhase.SCANNING, BleScanState.LOCATION_OFF, emptyList()))
    }

    @Test
    fun `empty reason after picking names the current peer`() {
        for (phase in listOf(CsPhase.CONNECTING, CsPhase.BONDING, CsPhase.STARTING, CsPhase.RANGING, CsPhase.PEER_LOST)) {
            assertEquals(phase.name, CsEmptyReason.PICKED, csEmptyReason(phase, null, emptyList()))
        }
        assertEquals(CsEmptyReason.NOT_STARTED, csEmptyReason(CsPhase.FAILED, null, emptyList()))
        assertEquals("响应方不列候选", CsEmptyReason.NOT_STARTED, csEmptyReason(CsPhase.ADVERTISING, null, emptyList()))
    }

    // ── 会话归约 ──

    private fun reading(at: Long, meters: Double = 1.5) = CsEvent.Result(CsReading(meters, 2, at))

    private fun startingSession(): CsSession =
        CsSession().startScan().pick("AA:00:00:00:00:01").connected().bonded(BondResult.BONDED)

    @Test
    fun `initiator happy path goes step by step`() {
        var s = CsSession()
        s = s.startScan()
        assertEquals(CsPhase.SCANNING, s.phase)
        s = s.pick("AA:00:00:00:00:01")
        assertEquals(CsPhase.CONNECTING, s.phase)
        assertEquals("AA:00:00:00:00:01", s.peer)
        s = s.connected()
        assertEquals(CsPhase.BONDING, s.phase)
        s = s.bonded(BondResult.BONDED)
        assertEquals(CsPhase.STARTING, s.phase)
        s = s.on(CsEvent.Opened).on(CsEvent.Started)
        assertEquals("开始了也要等第一条读数", CsPhase.STARTING, s.phase)
        s = s.on(reading(10L))
        assertEquals(CsPhase.RANGING, s.phase)
        assertEquals(1.5, s.reading!!.meters!!, 0.0)
        assertNull(s.failure)
    }

    @Test
    fun `steps out of order are ignored`() {
        assertEquals(CsPhase.IDLE, CsSession().pick("A").phase)
        assertEquals(CsPhase.IDLE, CsSession().connected().phase)
        assertEquals(CsPhase.IDLE, CsSession().bonded(BondResult.BONDED).phase)
        assertEquals(CsPhase.IDLE, CsSession().on(reading(1L)).phase)
        val scanning = CsSession().startScan()
        assertEquals(scanning, scanning.startScan())
        assertEquals(scanning, scanning.advertise())
    }

    @Test
    fun `silence while ranging means peer lost and a new reading recovers`() {
        var s = startingSession().on(reading(1_000L))
        s = s.tick(1_000L + CS_PEER_LOST_NANOS)
        assertEquals("刚好 3 秒还不算", CsPhase.RANGING, s.phase)
        s = s.tick(1_000L + CS_PEER_LOST_NANOS + 1)
        assertEquals(CsPhase.PEER_LOST, s.phase)
        s = s.on(reading(5_000_000_000L, meters = 2.0))
        assertEquals(CsPhase.RANGING, s.phase)
        assertEquals(2.0, s.reading!!.meters!!, 0.0)
    }

    @Test
    fun `starting does not time out without a first reading`() {
        val s = startingSession().tick(Long.MAX_VALUE / 2)
        assertEquals(CsPhase.STARTING, s.phase)
    }

    @Test
    fun `stopped callback while ranging means peer lost`() {
        val s = startingSession().on(reading(1L)).on(CsEvent.Stopped)
        assertEquals(CsPhase.PEER_LOST, s.phase)
        assertEquals(CsPhase.STARTING, startingSession().on(CsEvent.Stopped).phase)
    }

    @Test
    fun `connect and bond failures`() {
        val connecting = CsSession().startScan().pick("A")
        assertEquals(CsFailure.CONNECT_FAILED, connecting.bonded(BondResult.CONNECT_FAILED).failure)
        val bonding = connecting.connected()
        val rejected = bonding.bonded(BondResult.REJECTED)
        assertEquals(CsPhase.FAILED, rejected.phase)
        assertEquals(CsFailure.BOND_REJECTED, rejected.failure)
        assertEquals(CsFailure.BOND_TIMEOUT, bonding.bonded(BondResult.TIMEOUT).failure)
        assertEquals(CsFailure.BOND_FAILED, bonding.bonded(BondResult.FAILED).failure)
        assertEquals(CsFailure.NO_PERMISSION, bonding.bonded(BondResult.NO_PERMISSION).failure)
    }

    @Test
    fun `a connect timeout counts as not connected and only a real cancel is passed on`() {
        assertEquals(BondResult.CONNECT_FAILED, connectFailureOf(timeout()))
        assertNull("点了停止：原样往外抛", connectFailureOf(CancellationException("停止")))
        assertEquals(BondResult.NO_PERMISSION, connectFailureOf(SecurityException("权限被收回")))
        assertEquals(BondResult.CONNECT_FAILED, connectFailureOf(IOException("状态码 133")))
    }

    private fun timeout(): TimeoutCancellationException = runBlocking {
        try {
            withTimeout(1) { awaitCancellation() }
        } catch (e: TimeoutCancellationException) {
            e
        }
    }

    @Test
    fun `session refused by the system`() {
        val s = startingSession().sessionUnavailable()
        assertEquals(CsPhase.FAILED, s.phase)
        assertEquals(CsFailure.SESSION_UNAVAILABLE, s.failure)
    }

    @Test
    fun `open failed and closed reasons`() {
        assertEquals(CsFailure.UNSUPPORTED, startingSession().on(CsEvent.OpenFailed(3)).failure)
        val closedAfterStart = startingSession().on(CsEvent.Started).on(CsEvent.Closed(3))
        assertEquals(CsPhase.FAILED, closedAfterStart.phase)
        assertEquals(CsFailure.UNSUPPORTED, closedAfterStart.failure)
        assertEquals(CsFailure.NO_PEERS, startingSession().on(CsEvent.Closed(5)).failure)
        assertEquals(CsFailure.REMOTE_ENDED, startingSession().on(reading(1L)).on(CsEvent.Closed(2)).failure)
        assertEquals(CsFailure.SYSTEM_POLICY, startingSession().on(CsEvent.Closed(4)).failure)
        assertEquals(CsFailure.UNKNOWN, startingSession().on(CsEvent.Closed(0)).failure)
        assertEquals(CsFailure.UNKNOWN, startingSession().on(CsEvent.Closed(99)).failure)
    }

    @Test
    fun `local close returns to idle without a failure and keeps the reading`() {
        val s = startingSession().on(reading(1L)).on(CsEvent.Closed(1))
        assertEquals(CsPhase.IDLE, s.phase)
        assertNull(s.failure)
        assertEquals(1.5, s.reading!!.meters!!, 0.0)
    }

    @Test
    fun `callbacks after stop are ignored`() {
        val stopped = startingSession().on(reading(1L)).stop()
        assertEquals(stopped, stopped.on(CsEvent.Closed(3)))
        assertEquals(stopped, stopped.on(reading(2L)))
        assertEquals(stopped, stopped.tick(Long.MAX_VALUE / 2))
    }

    @Test
    fun `stop keeps the last reading and clears the failure`() {
        val failed = startingSession().on(reading(7L, meters = 3.25)).on(CsEvent.Closed(2))
        assertEquals(CsPhase.FAILED, failed.phase)
        assertEquals("失败了不再算失败", failed, failed.fail(CsFailure.UNKNOWN))
        val stopped = failed.stop()
        assertEquals(CsPhase.IDLE, stopped.phase)
        assertNull(stopped.failure)
        assertEquals(3.25, stopped.reading!!.meters!!, 0.0)
        val again = stopped.startScan()
        assertEquals(CsPhase.SCANNING, again.phase)
        assertEquals(3.25, again.reading!!.meters!!, 0.0)
    }

    @Test
    fun `responder advertises and fails when the advertiser fails`() {
        val s = CsSession().advertise()
        assertEquals(CsPhase.ADVERTISING, s.phase)
        assertEquals(s, s.onAdvertiser(AdvertiserState.Starting))
        assertEquals(s, s.onAdvertiser(AdvertiserState.Advertising(0L, -7)))
        val failed = s.onAdvertiser(AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2))
        assertEquals(CsPhase.FAILED, failed.phase)
        assertEquals(CsFailure.ADVERTISE_FAILED, failed.failure)
        assertEquals(AdvertiseFailure.TOO_MANY, failed.advertiseFailure)
        assertEquals("被连上后系统暂停广播，照常算在进行中", s, s.onAdvertiser(AdvertiserState.Paused))
        val tooMany = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)
        assertEquals("没在广播时不理广播器", CsSession(), CsSession().onAdvertiser(tooMany))
        val scanning = CsSession().startScan()
        assertEquals("发起方不理广播器", scanning, scanning.onAdvertiser(tooMany))
        assertEquals(CsPhase.IDLE, s.stop().phase)
    }

    @Test
    fun `phase flags`() {
        assertFalse(CsPhase.IDLE.running)
        assertFalse(CsPhase.FAILED.running)
        assertTrue(CsPhase.SCANNING.running)
        assertTrue(CsPhase.ADVERTISING.running)
        assertFalse(CsPhase.BONDING.ranging)
        assertTrue(CsPhase.STARTING.ranging)
        assertTrue(CsPhase.PEER_LOST.ranging)
    }

    @Test
    fun `confidence levels`() {
        assertEquals(CsConfidence.LOW, csConfidence(0))
        assertEquals(CsConfidence.MEDIUM, csConfidence(1))
        assertEquals(CsConfidence.HIGH, csConfidence(2))
        assertNull(csConfidence(3))
        assertNull(csConfidence(null))
    }

    // ── 页面 ──

    @Test
    fun `panel order`() {
        val ready = CsUiState(support = CsSupport.READY)
        assertEquals(CsPanel.TOO_OLD, csPanel(CsUiState(support = CsSupport.TOO_OLD), null))
        assertEquals(CsPanel.NO_HARDWARE, csPanel(CsUiState(support = CsSupport.NO_HARDWARE), true))
        assertEquals(CsPanel.PROMPT, csPanel(ready, false))
        assertEquals(CsPanel.PROMPT, csPanel(ready, null))
        assertEquals(CsPanel.BLUETOOTH_OFF, csPanel(ready.copy(bluetoothOn = false), true))
        assertEquals(CsPanel.BLUETOOTH_OFF, csPanel(CsUiState(support = CsSupport.BLUETOOTH_OFF), true))
        assertEquals(CsPanel.UNAVAILABLE, csPanel(CsUiState(support = CsSupport.UNAVAILABLE), true))
        assertEquals(CsPanel.READING, csPanel(ready, true))
        assertEquals("还在问测距服务时照常显示读数区", CsPanel.READING, csPanel(CsUiState(), true))
    }

    @Test
    fun `toggle enabled`() {
        val ready = CsUiState(support = CsSupport.READY)
        assertTrue(csToggleEnabled(ready, true))
        assertFalse(csToggleEnabled(ready, false))
        assertFalse(csToggleEnabled(ready, null))
        assertFalse(csToggleEnabled(CsUiState(), true))
        assertFalse(csToggleEnabled(ready.copy(bluetoothOn = false), true))
        assertTrue("进行中总能停", csToggleEnabled(ready.copy(session = CsSession(phase = CsPhase.SCANNING), bluetoothOn = false), false))
    }

    @Test
    fun `signed dbm uses a real minus`() {
        assertEquals("−58", csSignedDbm(-58))
        assertEquals("0", csSignedDbm(0))
        assertEquals("4", csSignedDbm(4))
    }
}
