package dev.toolbox.feature.blescan.sim

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.GattHost
import dev.toolbox.core.bleperipheral.HostKey
import dev.toolbox.core.bleperipheral.HostService
import dev.toolbox.core.bleperipheral.HostState
import dev.toolbox.core.bleperipheral.HostStats
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.settings.MemoryToolOptions
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SimViewModelTest {
    private class FakeHost : GattHost {
        override val state = MutableStateFlow<HostState>(HostState.Closed)
        val opened = mutableListOf<List<HostService>>()
        val sent = mutableListOf<Pair<HostKey, String>>()
        var works = true
        override fun open(services: List<HostService>) {
            opened += services
            state.value = HostState.Opening
            state.value = if (works) HostState.Open() else HostState.Failed
        }

        override fun publish(key: HostKey, value: BleBytes, notify: Boolean) {
            if (notify) sent += key to value.hex()
        }

        override fun close() {
            state.value = HostState.Closed
        }
    }

    private class FakeAdvertiser : PeripheralAdvertiser {
        override val state = MutableStateFlow<AdvertiserState>(AdvertiserState.Idle)
        val specs = mutableListOf<AdvertiseSpec>()
        var failure: AdvertiseFailure? = null
        override fun start(spec: AdvertiseSpec) {
            specs += spec
            state.value = AdvertiserState.Starting
            state.value = failure?.let { AdvertiserState.Failed(it) } ?: AdvertiserState.Advertising(0, 0)
        }

        override fun update(data: BleAdData) = Unit
        override fun resume() = Unit
        override fun stop() {
            state.value = AdvertiserState.Idle
        }

        override fun onBluetoothOff() = Unit
    }

    private class FakeStore(var saved: List<SimCharacteristic>? = null) : SimStore {
        override fun load() = saved
        override fun save(items: List<SimCharacteristic>) {
            saved = items
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val host = FakeHost()
    private val advertiser = FakeAdvertiser()
    private val store = FakeStore()
    private var bluetooth = true

    private fun model() = SimViewModel(host, advertiser, store, present = true, bluetoothOn = { bluetooth }, io = dispatcher)
    private fun running() = model().apply {
        setPermission(true)
        toggle()
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `opens with the kind used last time and does not start by itself`() {
        val options = MemoryToolOptions()
        fun open() = SimViewModel(host, advertiser, store, present = true, bluetoothOn = { bluetooth }, io = dispatcher, options = options)
        open().run {
            setKind(SimKind.BATTERY)
            setWithName(true)
        }
        val state = open().state.value
        assertEquals(SimKind.BATTERY, state.config.kind)
        assertEquals(true, state.config.withName)
        assertEquals(false, state.running)
    }

    @Test
    fun `starts the server before advertising and stops both`() {
        val vm = model()
        vm.toggle()
        assertTrue(host.opened.isEmpty())
        vm.setPermission(true)
        vm.toggle()
        assertEquals(SimPhase.ON, vm.state.value.phase)
        assertEquals(1, advertiser.specs.size)
        vm.toggle()
        assertEquals(SimPhase.OFF, vm.state.value.phase)
        assertEquals(HostState.Closed, host.state.value)
        assertEquals(AdvertiserState.Idle, advertiser.state.value)
    }

    @Test
    fun `heart rate goes out every second, battery only when it changes`() {
        val vm = running()
        vm.tick()
        vm.stepHeart(1)
        assertEquals(listOf("00 48", "00 49"), host.sent.map { it.second })
        assertEquals(1, host.opened.size)
        vm.setKind(SimKind.BATTERY)
        assertEquals(2, host.opened.size)
        assertEquals(SimPhase.ON, vm.state.value.phase)
        host.sent.clear()
        vm.tick()
        assertTrue(host.sent.isEmpty())
        vm.stepBattery(-1)
        assertEquals(listOf("4F"), host.sent.map { it.second })
    }

    @Test
    fun `failures end the run and say why`() {
        advertiser.failure = AdvertiseFailure.TOO_LARGE
        val vm = running()
        assertEquals(SimPhase.OFF, vm.state.value.phase)
        assertEquals(AdvertiseFailure.TOO_LARGE, vm.state.value.failure)
        advertiser.failure = null
        host.works = false
        vm.toggle()
        assertEquals(AdvertiseFailure.INTERNAL, vm.state.value.failure)
        host.works = true
        vm.toggle()
        assertEquals(SimPhase.ON, vm.state.value.phase)
        bluetooth = false
        vm.tick()
        assertEquals(SimPhase.OFF, vm.state.value.phase)
    }

    @Test
    fun `values written by the other side show up and stay`() {
        val vm = running()
        vm.setKind(SimKind.CUSTOM)
        val written = BleBytes(byteArrayOf(9))
        host.state.value = HostState.Open(HostStats(devices = 1, writes = 1, written = mapOf(HostKey(0, 0) to written)))
        assertEquals(written, vm.state.value.config.custom[0].value)
        assertEquals(1, vm.state.value.stats.devices)
        // 自己再改值以后，对方那次旧的写入不会冲掉它
        val mine = vm.state.value.config.custom[0].copy(value = BleBytes(byteArrayOf(5)))
        vm.save(0, mine)
        host.state.value = HostState.Open(HostStats(devices = 1, reads = 1, writes = 1, written = mapOf(HostKey(0, 0) to written)))
        assertEquals(mine, vm.state.value.config.custom[0])
        assertEquals(1, vm.state.value.stats.reads)
    }

    @Test
    fun `custom services are saved and loaded`() {
        store.saved = listOf(SimCharacteristic(uuid16(0xFFE0), uuid16(0xFFE1)))
        val vm = model()
        assertEquals(store.saved, vm.state.value.config.custom)
        vm.save(1, SimCharacteristic(uuid16(0xFFE0), uuid16(0xFFE2)))
        assertEquals(2, store.saved?.size)
        assertEquals(1, vm.state.value.selected)
        vm.delete(1)
        vm.delete(0)
        assertTrue(store.saved!!.isEmpty())
        assertEquals(0, vm.state.value.selected)
    }

    @Test
    fun `advertising restarts after the system paused it and nobody is connected`() {
        val vm = running()
        advertiser.state.value = AdvertiserState.Paused
        host.state.value = HostState.Open(HostStats(devices = 1))
        repeat(3) { vm.tick() }
        assertEquals(1, advertiser.specs.size)
        host.state.value = HostState.Open(HostStats(devices = 0))
        repeat(2) { vm.tick() }
        assertEquals(2, advertiser.specs.size)
    }
}
