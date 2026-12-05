package dev.toolbox.feature.csranging

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CsRangingViewModelTest {

    /** 记下调用的假测距端；连接和配对的结果由测试手动给。 */
    private class FakePort : CsPort {
        val emitter = MutableSharedFlow<CsEvent>(extraBufferCapacity = 16)
        override val events: Flow<CsEvent> = emitter
        var watches = 0
        var unwatches = 0
        var stops = 0
        val ranged = mutableListOf<String>()
        val bondRequests = mutableListOf<String>()
        var connect = CompletableDeferred<Boolean>()
        var bond = CompletableDeferred<BondResult>()
        var startResult = true
        var cancelled = 0

        override fun watchAvailability() {
            watches++
        }

        override fun unwatchAvailability() {
            unwatches++
        }

        override suspend fun connectAndBond(address: String, onConnected: () -> Unit): BondResult {
            bondRequests += address
            try {
                if (!connect.await()) return BondResult.CONNECT_FAILED
                onConnected()
                return bond.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
        }

        override fun startRanging(address: String): Boolean {
            ranged += address
            return startResult
        }

        override fun stop() {
            stops++
        }

        fun send(event: CsEvent) = check(emitter.tryEmit(event))
    }

    private class FakeAdvertiser : PeripheralAdvertiser {
        val mutable = MutableStateFlow<AdvertiserState>(AdvertiserState.Idle)
        override val state: StateFlow<AdvertiserState> = mutable
        val started = mutableListOf<AdvertiseSpec>()
        var stops = 0
        var bluetoothOffs = 0
        var startResult: AdvertiserState = AdvertiserState.Advertising(sinceMillis = 0L, txPowerDbm = -7)

        override fun start(spec: AdvertiseSpec) {
            started += spec
            mutable.value = startResult
        }

        override fun update(data: BleAdData) = Unit

        override fun resume() = Unit

        override fun stop() {
            stops++
            mutable.value = AdvertiserState.Idle
        }

        override fun onBluetoothOff() {
            bluetoothOffs++
            mutable.value = AdvertiserState.Idle
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val advertiser = FakeAdvertiser()
    private val port = FakePort()
    private var created = 0
    private var bluetooth = true
    private var now = 1_000_000_000L
    private val scanFlow = MutableSharedFlow<BleScanSnapshot>(replay = 1)
    private var scanSubscriptions = 0
    private var scanActive = 0
    private val scans: Flow<BleScanSnapshot> = scanFlow
        .onStart { scanSubscriptions++; scanActive++ }
        .onCompletion { scanActive-- }

    private val peer = "00:11:22:33:3A:9F"

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun newViewModel(sdkInt: Int = 36, hasFeature: Boolean = true) = CsRangingViewModel(
        hasFeature = hasFeature,
        createPort = {
            created++
            port
        },
        advertiser = advertiser,
        scans = scans,
        bluetoothOn = { bluetooth },
        sdkInt = sdkInt,
        nanos = { now },
    )

    /** 收集着状态、已激活、测距服务说可用。 */
    private fun TestScope.readyViewModel(): CsRangingViewModel {
        val vm = newViewModel()
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.setActive(true)
        port.send(CsEvent.Availability(3))
        return vm
    }

    private fun snapshot(vararg devices: BleDevice) = BleScanSnapshot(BleScanState.SCANNING, devices.toList(), now)

    private fun marked(address: String = peer, rssi: Float = -60f) = BleDevice(
        address = address,
        name = "Pixel",
        rssiDbm = rssi,
        connectable = true,
        lastSeenNanos = now,
        advertising = BleAdData(serviceUuids = listOf(CS_MARKER_UUID)),
    )

    private fun result(meters: Double = 1.8) = CsEvent.Result(CsReading(meters, 2, now))

    // ── 不能测的机器 ──

    @Test
    fun `android 15 never builds the port`() {
        val vm = newViewModel(sdkInt = 35)
        assertEquals(CsSupport.TOO_OLD, vm.state.value.support)
        assertFalse(vm.usable)
        vm.setActive(true)
        vm.toggle()
        assertEquals(0, created)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `no channel sounding feature never builds the port`() {
        val vm = newViewModel(hasFeature = false)
        assertEquals(CsSupport.NO_HARDWARE, vm.state.value.support)
        assertFalse(vm.usable)
        vm.setActive(true)
        vm.toggle()
        assertEquals(0, created)
        assertTrue(advertiser.started.isEmpty())
    }

    @Test
    fun `supported device waits for activation before watching availability`() = runTest(dispatcher) {
        val vm = newViewModel()
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertTrue(vm.usable)
        assertEquals(CsSupport.CHECKING, vm.state.value.support)
        assertEquals(0, created)
        vm.toggle()
        assertFalse("没激活不能开始", vm.state.value.running)
        vm.setActive(true)
        assertEquals(1, created)
        assertEquals(1, port.watches)
        assertEquals(CsSupport.CHECKING, vm.state.value.support)
        vm.toggle()
        assertFalse("还没问到可用性不能开始", vm.state.value.running)
        port.send(CsEvent.Availability(3))
        assertEquals(CsSupport.READY, vm.state.value.support)
        vm.setActive(false)
        vm.setActive(true)
        assertEquals("端口只建一次", 1, created)
        assertEquals(1, port.unwatches)
        assertEquals(2, port.watches)
    }

    @Test
    fun `availability changes are reflected and stop a running session`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        assertEquals(CsPhase.SCANNING, vm.state.value.phase)
        port.send(CsEvent.Availability(1))
        assertEquals(CsSupport.BLUETOOTH_OFF, vm.state.value.support)
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        port.send(CsEvent.Availability(2))
        assertEquals(CsSupport.UNAVAILABLE, vm.state.value.support)
        vm.retry()
        assertEquals(CsSupport.CHECKING, vm.state.value.support)
        assertEquals(2, port.watches)
        port.send(CsEvent.Availability(3))
        assertEquals(CsSupport.READY, vm.state.value.support)
    }

    // ── 发起方 ──

    @Test
    fun `initiator scans connects bonds and ranges`() = runTest(dispatcher) {
        val vm = readyViewModel()
        assertEquals("不找对端时不扫描", 0, scanSubscriptions)
        vm.toggle()
        assertEquals(CsPhase.SCANNING, vm.state.value.phase)
        assertEquals(1, scanActive)
        scanFlow.emit(snapshot(marked(), marked("00:11:22:33:00:01", -40f).copy(advertising = null)))
        assertEquals(listOf(peer), vm.state.value.candidates.map { it.address })
        assertEquals(BleScanState.SCANNING, vm.state.value.scan)

        vm.pick(vm.state.value.candidates.single())
        assertEquals(CsPhase.CONNECTING, vm.state.value.phase)
        assertEquals("点了以后停扫描", 0, scanActive)
        assertEquals(listOf(peer), port.bondRequests)

        port.connect.complete(true)
        assertEquals(CsPhase.BONDING, vm.state.value.phase)
        port.bond.complete(BondResult.BONDED)
        assertEquals(CsPhase.STARTING, vm.state.value.phase)
        assertEquals(listOf(peer), port.ranged)

        port.send(CsEvent.Opened)
        port.send(CsEvent.Started)
        assertEquals(CsPhase.STARTING, vm.state.value.phase)
        port.send(result())
        assertEquals(CsPhase.RANGING, vm.state.value.phase)
        assertEquals(1.8, vm.state.value.session.reading!!.meters!!, 0.0)

        // 3 秒多没有新读数
        now += CS_PEER_LOST_NANOS + 1
        advanceTimeBy(CsRangingViewModel.TICK_MILLIS + 1)
        runCurrent()
        assertEquals(CsPhase.PEER_LOST, vm.state.value.phase)
        assertTrue(vm.state.value.ageNanos!! > CS_PEER_LOST_NANOS)
        port.send(result(2.4))
        assertEquals(CsPhase.RANGING, vm.state.value.phase)

        vm.toggle()
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        assertEquals(1, port.stops)
        assertEquals("停止后保留最后一次读数", 2.4, vm.state.value.session.reading!!.meters!!, 0.0)
        assertNull(vm.state.value.rateHz)
    }

    @Test
    fun `pick is ignored unless scanning`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        assertTrue(port.bondRequests.isEmpty())
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
    }

    @Test
    fun `connect failure fails and releases`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(false)
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
        assertEquals(CsFailure.CONNECT_FAILED, vm.state.value.session.failure)
        assertEquals(1, port.stops)
        assertTrue(port.ranged.isEmpty())
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `rejected bond fails without ranging`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(true)
        port.bond.complete(BondResult.REJECTED)
        assertEquals(CsFailure.BOND_REJECTED, vm.state.value.session.failure)
        assertTrue(port.ranged.isEmpty())
        assertEquals(1, port.stops)
    }

    @Test
    fun `session refused fails`() = runTest(dispatcher) {
        port.startResult = false
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(true)
        port.bond.complete(BondResult.BONDED)
        assertEquals(CsFailure.SESSION_UNAVAILABLE, vm.state.value.session.failure)
        assertEquals(1, port.stops)
    }

    @Test
    fun `session closed by the system releases the link`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(true)
        port.bond.complete(BondResult.BONDED)
        port.send(CsEvent.Started)
        port.send(CsEvent.Closed(3))
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
        assertEquals(CsFailure.UNSUPPORTED, vm.state.value.session.failure)
        assertEquals(1, port.stops)
        // 自己停的那次关闭回调晚到，不改状态
        port.send(CsEvent.Closed(1))
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
    }

    @Test
    fun `stopping while bonding cancels the attempt`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(true)
        assertEquals(CsPhase.BONDING, vm.state.value.phase)
        vm.stop()
        runCurrent()
        assertEquals(1, port.cancelled)
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        port.bond.complete(BondResult.BONDED)
        assertTrue("取消以后不再开会话", port.ranged.isEmpty())
    }

    @Test
    fun `bluetooth turned off while ranging stops everything`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        vm.pick(CsCandidate(peer, null, "3A:9F", -50, true))
        port.connect.complete(true)
        port.bond.complete(BondResult.BONDED)
        port.send(result())
        bluetooth = false
        advanceTimeBy(CsRangingViewModel.BLUETOOTH_POLL_MILLIS + 1)
        runCurrent()
        assertFalse(vm.state.value.bluetoothOn)
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        assertEquals(1, port.stops)
        vm.toggle()
        assertFalse("蓝牙关着不能开始", vm.state.value.running)
    }

    @Test
    fun `deactivating stops and unwatches`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.toggle()
        assertEquals(1, scanActive)
        vm.setActive(false)
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        assertEquals(0, scanActive)
        assertEquals(1, port.unwatches)
        vm.toggle()
        assertFalse(vm.state.value.running)
    }

    // ── 响应方 ──

    @Test
    fun `responder advertises the marker and stops`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.selectRole(CsRole.RESPONDER)
        vm.toggle()
        assertEquals(CsPhase.ADVERTISING, vm.state.value.phase)
        val spec = advertiser.started.single()
        assertTrue(spec.connectable)
        assertEquals(listOf(CS_MARKER_UUID), spec.data.serviceUuids)
        assertEquals("响应方不扫描", 0, scanSubscriptions)
        assertTrue("响应方不调测距接口", port.bondRequests.isEmpty() && port.ranged.isEmpty())
        vm.selectRole(CsRole.INITIATOR)
        assertEquals("进行中不能换角色", CsRole.RESPONDER, vm.state.value.role)
        vm.toggle()
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        assertEquals(1, advertiser.stops)
    }

    @Test
    fun `responder fails when the advertisement does not start`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)
        val vm = readyViewModel()
        vm.selectRole(CsRole.RESPONDER)
        vm.toggle()
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
        assertEquals(CsFailure.ADVERTISE_FAILED, vm.state.value.session.failure)
        assertEquals(AdvertiseFailure.UNSUPPORTED, vm.state.value.session.advertiseFailure)
        vm.stop()
        assertEquals("失败的广播不用再停", 0, advertiser.stops)
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
    }

    @Test
    fun `responder fails again when the advertisement fails the same way twice`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED)
        val vm = readyViewModel()
        vm.selectRole(CsRole.RESPONDER)
        vm.toggle()
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
        // 第二次失败的值和第一次相等，广播器的状态流不会再发
        vm.toggle()
        assertEquals(2, advertiser.started.size)
        assertEquals(CsPhase.FAILED, vm.state.value.phase)
        assertEquals(CsFailure.ADVERTISE_FAILED, vm.state.value.session.failure)
        assertEquals(AdvertiseFailure.UNSUPPORTED, vm.state.value.session.advertiseFailure)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `responder keeps going when the system pauses the advertisement`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.selectRole(CsRole.RESPONDER)
        vm.toggle()
        advertiser.mutable.value = AdvertiserState.Paused
        assertEquals(CsPhase.ADVERTISING, vm.state.value.phase)
        assertTrue(vm.state.value.running)
        assertNull(vm.state.value.session.failure)
        vm.toggle()
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
        assertEquals("暂停的广播组也要停掉", 1, advertiser.stops)
    }

    @Test
    fun `bluetooth off resets the responder advertisement`() = runTest(dispatcher) {
        val vm = readyViewModel()
        vm.selectRole(CsRole.RESPONDER)
        vm.toggle()
        bluetooth = false
        advanceTimeBy(CsRangingViewModel.BLUETOOTH_POLL_MILLIS + 1)
        runCurrent()
        assertEquals(1, advertiser.bluetoothOffs)
        assertEquals(CsPhase.IDLE, vm.state.value.phase)
    }
}
