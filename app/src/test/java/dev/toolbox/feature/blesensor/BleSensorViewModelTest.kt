package dev.toolbox.feature.blesensor

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.bleperipheral.toByteArray
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.bleUuid16
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class BleSensorViewModelTest {

    /** 广播器和服务端共用的调用记录，用来看先后。 */
    private val calls = mutableListOf<String>()

    private inner class FakeAdvertiser : PeripheralAdvertiser {
        val mutable = MutableStateFlow<AdvertiserState>(AdvertiserState.Idle)
        override val state: StateFlow<AdvertiserState> = mutable
        val started = mutableListOf<AdvertiseSpec>()
        val updates = mutableListOf<BleAdData>()
        var resumes = 0

        /** 为 false 时模拟广播组已被系统收回：恢复请求没有效果。 */
        var resumeWorks = true
        var startResult: AdvertiserState = AdvertiserState.Advertising(sinceMillis = 0, txPowerDbm = -7)

        override fun start(spec: AdvertiseSpec) {
            calls += "advertise"
            started += spec
            mutable.value = startResult
        }

        override fun update(data: BleAdData) {
            updates += data
        }

        override fun resume() {
            resumes++
            if (resumeWorks) mutable.value = AdvertiserState.Advertising(0, -7)
        }

        override fun stop() {
            calls += "stop advertising"
            mutable.value = AdvertiserState.Idle
        }

        override fun onBluetoothOff() {
            calls += "advertiser bluetooth off"
            mutable.value = AdvertiserState.Idle
        }
    }

    private inner class FakeServer : SensorServer {
        val mutable = MutableStateFlow<ServerState>(ServerState.Closed)
        override val state: StateFlow<ServerState> = mutable
        val opened = mutableListOf<Pair<Boolean, Boolean>>()
        val published = mutableListOf<Triple<Double?, Double?, Long>>()
        var openResult: ServerState = ServerState.Open()

        override fun open(hasPressure: Boolean, hasLight: Boolean) {
            calls += "open server"
            opened += hasPressure to hasLight
            mutable.value = openResult
        }

        override fun publish(pressureHpa: Double?, lux: Double?, tick: Long) {
            published += Triple(pressureHpa, lux, tick)
        }

        override fun close() {
            calls += "close server"
            mutable.value = ServerState.Closed
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val advertiser = FakeAdvertiser()
    private val server = FakeServer()
    private val pressure = MutableSharedFlow<SensorSample>(replay = 1)
    private val light = MutableSharedFlow<SensorSample>(replay = 1)
    private val battery = MutableSharedFlow<Int?>(replay = 1)
    private val ticks = MutableSharedFlow<Unit>()
    private var bluetooth = true
    private var now = 1_000L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(hasPressure: Boolean = true, hasLight: Boolean = true): BleSensorViewModel {
        val vm = BleSensorViewModel(
            pressure = if (hasPressure) pressure else null,
            light = if (hasLight) light else null,
            battery = battery,
            advertiser = advertiser,
            server = server,
            hasBle = true,
            bluetoothOn = { bluetooth },
            ticks = ticks,
            nanos = { now },
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.setPermissionReady(true)
        vm.setActive(true)
        return vm
    }

    private fun BleAdData.btHome(): BtHomeReadings? = decodeBtHome(serviceData.single().data.toByteArray())

    @Test
    fun `start opens the server first and then sends a connectable advertisement with the service uuid`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        assertEquals(listOf("open server", "advertise"), calls)
        assertEquals(listOf(true to true), server.opened)
        val spec = advertiser.started.single()
        assertTrue(spec.connectable)
        assertEquals(listOf(bleUuid16(0x181AL)), spec.data.serviceUuids)
        assertEquals(bleUuid16(0xFCD2L), spec.data.serviceData.single().uuid)
        assertEquals(0, spec.data.btHome()!!.packetId)
        val state = vm.state.value
        assertTrue(state.running)
        assertTrue(state.advertising)
        assertTrue(state.connectable)
        assertEquals(0, state.packetId)
    }

    @Test
    fun `advertising waits while the server is still adding its service`() = runTest(dispatcher) {
        server.openResult = ServerState.Opening
        val vm = viewModel()
        vm.toggle()
        assertTrue(advertiser.started.isEmpty())
        assertTrue(vm.state.value.starting)
        server.mutable.value = ServerState.Open()
        assertEquals(1, advertiser.started.size)
        assertTrue(advertiser.started.single().connectable)
        // 读数设备变化时不会再开一次
        server.mutable.value = ServerState.Open(listOf("A"))
        assertEquals(1, advertiser.started.size)
    }

    @Test
    fun `a failed server falls back to a non-connectable BTHome advertisement`() = runTest(dispatcher) {
        server.openResult = ServerState.Failed
        val vm = viewModel()
        vm.toggle()
        val spec = advertiser.started.single()
        assertFalse(spec.connectable)
        assertTrue(spec.data.serviceUuids.isEmpty())
        assertEquals(1, spec.data.serviceData.size)
        assertTrue(vm.state.value.serverFailed)
        assertFalse(vm.state.value.connectable)
        assertTrue(vm.state.value.running)
    }

    @Test
    fun `a tick with unchanged readings does not update the advertisement`() = runTest(dispatcher) {
        val vm = viewModel()
        light.emit(SensorSample(320f, 2_000))
        battery.emit(86)
        vm.toggle()
        ticks.emit(Unit)
        ticks.emit(Unit)
        assertTrue(advertiser.updates.isEmpty())
        assertEquals(0, vm.state.value.updates)

        light.emit(SensorSample(330f, 3_000))
        ticks.emit(Unit)
        val update = advertiser.updates.single()
        assertEquals(BtHomeReadings(1, 86, null, 330.0), update.btHome())
        assertEquals(listOf(bleUuid16(0x181AL)), update.serviceUuids)
        assertEquals(1, vm.state.value.packetId)
        assertEquals(1, vm.state.value.updates)
    }

    @Test
    fun `pressure is averaged over each second and the replayed old sample is dropped`() = runTest(dispatcher) {
        pressure.emit(SensorSample(990f, 500))
        val vm = viewModel()
        ticks.emit(Unit)
        assertNull(vm.state.value.pressureHpa)
        pressure.emit(SensorSample(1000f, 1_100))
        pressure.emit(SensorSample(1002f, 1_200))
        ticks.emit(Unit)
        assertEquals(1001.0, vm.state.value.pressureHpa!!, 1e-6)
        // 这一秒没有样本时沿用上一秒
        ticks.emit(Unit)
        assertEquals(1001.0, vm.state.value.pressureHpa!!, 1e-6)
    }

    @Test
    fun `readings are not subscribed while inactive`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(false)
        light.emit(SensorSample(320f, 2_000))
        assertNull(vm.state.value.lux)
        vm.setActive(true)
        // 光线变了才报，订阅时重放的那一条就是当前值
        assertEquals(320.0, vm.state.value.lux!!, 1e-6)
    }

    @Test
    fun `ticks publish readings to the server only while running`() = runTest(dispatcher) {
        val vm = viewModel()
        light.emit(SensorSample(50f, 2_000))
        ticks.emit(Unit)
        assertTrue(server.published.isEmpty())
        vm.toggle()
        ticks.emit(Unit)
        ticks.emit(Unit)
        assertEquals(listOf(Triple(null, 50.0, 2L), Triple(null, 50.0, 3L)), server.published)
    }

    @Test
    fun `no update is sent before the advertisement has started`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Starting
        val vm = viewModel()
        vm.toggle()
        light.emit(SensorSample(70f, 2_000))
        ticks.emit(Unit)
        assertTrue(advertiser.updates.isEmpty())
        advertiser.mutable.value = AdvertiserState.Advertising(0, -7)
        ticks.emit(Unit)
        assertEquals(70.0, advertiser.updates.single().btHome()!!.lux!!, 1e-6)
        assertTrue(vm.state.value.advertising)
    }

    @Test
    fun `bluetooth turned off stops both sides`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        calls.clear()
        bluetooth = false
        advanceTimeBy(BleSensorViewModel.BLUETOOTH_POLL_MILLIS + 1)
        runCurrent()
        assertEquals(listOf("advertiser bluetooth off", "close server"), calls)
        assertFalse(vm.state.value.running)
        assertFalse(vm.state.value.bluetoothOn)
        assertEquals(ServerState.Closed, vm.state.value.server)
    }

    @Test
    fun `bluetooth off or no permission does not start`() = runTest(dispatcher) {
        bluetooth = false
        val off = viewModel()
        off.toggle()
        bluetooth = true
        val noPermission = viewModel()
        noPermission.setPermissionReady(false)
        noPermission.toggle()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `stop stops advertising before closing the server and is idempotent`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.stop()
        assertTrue(calls.isEmpty())
        vm.toggle()
        calls.clear()
        vm.toggle()
        vm.stop()
        assertEquals(listOf("stop advertising", "close server"), calls)
        val state = vm.state.value
        assertFalse(state.running)
        assertNull(state.packetId)
        assertNull(state.sentPayload)
    }

    @Test
    fun `losing the permission stops`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        vm.setPermissionReady(false)
        assertFalse(vm.state.value.running)
        assertEquals(ServerState.Closed, server.mutable.value)
    }

    @Test
    fun `an advertising failure ends the session and keeps the reason`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)
        val vm = viewModel()
        vm.toggle()
        val state = vm.state.value
        assertFalse(state.running)
        assertEquals(ServerState.Closed, state.server)
        assertEquals(AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2), state.advertiser)
        assertEquals(BleSensorChip.FAILED, bleSensorChip(state))

        // 再开始时先清掉上一轮的失败
        advertiser.startResult = AdvertiserState.Advertising(0, -7)
        vm.toggle()
        assertTrue(vm.state.value.advertising)
        assertEquals(2, advertiser.started.size)
    }

    @Test
    fun `an unsupported chip blocks further starts`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)
        val vm = viewModel()
        vm.toggle()
        assertTrue(vm.state.value.advertiserUnsupported)
        vm.toggle()
        assertEquals(1, advertiser.started.size)
    }

    @Test
    fun `the paused advertisement resumes when the last reader disconnects`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        server.mutable.value = ServerState.Open(listOf("A", "B"))
        advertiser.mutable.value = AdvertiserState.Paused
        assertTrue(vm.state.value.paused)
        server.mutable.value = ServerState.Open(listOf("B"))
        assertEquals(0, advertiser.resumes)
        server.mutable.value = ServerState.Open(emptyList())
        assertEquals(1, advertiser.resumes)
        assertTrue(vm.state.value.advertising)
    }

    @Test
    fun `a reclaimed advertisement is restarted once with the last contents when resuming does nothing`() = runTest(dispatcher) {
        advertiser.resumeWorks = false
        val vm = viewModel()
        vm.toggle()
        val first = advertiser.started.single()
        server.mutable.value = ServerState.Open(listOf("A"))
        advertiser.mutable.value = AdvertiserState.Paused
        server.mutable.value = ServerState.Open(emptyList())
        assertEquals(1, advertiser.resumes)
        // 恢复后不满一秒不重开
        ticks.emit(Unit)
        assertEquals(1, advertiser.started.size)
        ticks.emit(Unit)
        assertEquals(2, advertiser.started.size)
        assertEquals(first, advertiser.started.last())
        assertTrue(vm.state.value.advertising)
        // 只试一次
        advertiser.mutable.value = AdvertiserState.Paused
        ticks.emit(Unit)
        ticks.emit(Unit)
        assertEquals(2, advertiser.started.size)
    }

    @Test
    fun `a resumed advertisement is not restarted`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        server.mutable.value = ServerState.Open(listOf("A"))
        advertiser.mutable.value = AdvertiserState.Paused
        server.mutable.value = ServerState.Open(emptyList())
        ticks.emit(Unit)
        ticks.emit(Unit)
        ticks.emit(Unit)
        assertEquals(1, advertiser.started.size)
        assertTrue(vm.state.value.advertising)
    }

    @Test
    fun `stopping while the server is still opening does not advertise once it opens`() = runTest(dispatcher) {
        server.openResult = ServerState.Opening
        val vm = viewModel()
        vm.toggle()
        vm.toggle()
        server.mutable.value = ServerState.Open()
        assertTrue(advertiser.started.isEmpty())
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `stopping while the advertisement is starting sends no updates once it reports advertising`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Starting
        val vm = viewModel()
        vm.toggle()
        vm.toggle()
        advertiser.mutable.value = AdvertiserState.Advertising(0, -7)
        light.emit(SensorSample(70f, 2_000))
        ticks.emit(Unit)
        assertFalse(vm.state.value.running)
        assertTrue(advertiser.updates.isEmpty())
        assertEquals(1, advertiser.started.size)
    }

    @Test
    fun `contents still update while paused`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        advertiser.mutable.value = AdvertiserState.Paused
        light.emit(SensorSample(9f, 2_000))
        ticks.emit(Unit)
        assertEquals(1, advertiser.updates.size)
        assertEquals(1, vm.state.value.updates)
    }

    @Test
    fun `without a barometer the server has no pressure characteristic and the hero is lux`() = runTest(dispatcher) {
        val vm = viewModel(hasPressure = false)
        assertFalse(vm.state.value.heroIsPressure)
        assertTrue(vm.state.value.present)
        vm.toggle()
        assertEquals(listOf(false to true), server.opened)
    }

    @Test
    fun `a phone with neither sensor is not present and does not start`() = runTest(dispatcher) {
        val vm = viewModel(hasPressure = false, hasLight = false)
        assertFalse(vm.state.value.present)
        vm.toggle()
        assertTrue(calls.isEmpty())
    }
}
