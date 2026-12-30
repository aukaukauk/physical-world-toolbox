package dev.toolbox.feature.blescan.sim

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.GattHost
import dev.toolbox.core.bleperipheral.GattHostTable
import dev.toolbox.core.bleperipheral.HostKey
import dev.toolbox.core.bleperipheral.HostService
import dev.toolbox.core.bleperipheral.HostState
import dev.toolbox.core.bleperipheral.HostStats
import dev.toolbox.core.bleperipheral.HostWrite
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.settings.MemoryToolOptions
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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

        /** 对方现在来读，会读到什么。 */
        val values = mutableMapOf<HostKey, String>()
        var works = true

        /** 上一轮还没关好：停在 Opening，由测试接着往下走。 */
        var waits = false
        override fun open(services: List<HostService>) {
            opened += services
            values.clear()
            services.forEachIndexed { s, item -> item.characteristics.forEachIndexed { c, ch -> values[HostKey(s, c)] = ch.value.hex() } }
            state.value = HostState.Opening
            if (waits) return
            state.value = if (works) HostState.Open() else HostState.Failed
        }

        override fun publish(key: HostKey, value: BleBytes, notify: Boolean) {
            // 真的也是这样：没开好时什么也不做
            if (state.value !is HostState.Open) return
            values[key] = value.hex()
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
    fun `starting right after stopping advertises only once the server is open`() {
        val vm = running()
        host.state.value = HostState.Open(HostStats(devices = 1))
        vm.toggle()
        // 停下以后马上不算「已连接」，不等对方真的断开
        assertEquals(0, vm.state.value.stats.devices)
        host.waits = true
        vm.toggle()
        repeat(3) { vm.tick() }
        assertEquals(SimPhase.STARTING, vm.state.value.phase)
        assertEquals(1, advertiser.specs.size)
        host.state.value = HostState.Open()
        assertEquals(SimPhase.ON, vm.state.value.phase)
        assertEquals(2, advertiser.specs.size)
        vm.toggle()
        // 再开一次，还在等的时候点了停止
        vm.toggle()
        assertEquals(SimPhase.STARTING, vm.state.value.phase)
        vm.toggle()
        assertEquals(SimPhase.OFF, vm.state.value.phase)
        assertEquals(HostState.Closed, host.state.value)
        assertEquals(2, advertiser.specs.size)
    }

    /** 电量、自定义的值只在变了时才发，等着的时候改的要是丢了，对方会一直读到旧的。 */
    @Test
    fun `values changed while the last server is still closing are not lost`() {
        val vm = running()
        host.waits = true
        vm.setKind(SimKind.BATTERY)
        vm.stepBattery(-2)
        assertEquals("50", host.values[HostKey(0, 0)])
        host.state.value = HostState.Open()
        assertEquals("4E", host.values[HostKey(0, 0)])
        assertTrue(host.sent.isEmpty())
        vm.setKind(SimKind.CUSTOM)
        val item = vm.state.value.config.custom[0]
        vm.save(0, item.copy(value = BleBytes(byteArrayOf(0x55))))
        host.state.value = HostState.Open()
        assertEquals("55", host.values[HostKey(0, 0)])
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
        host.state.value = HostState.Open(HostStats(devices = 1, writes = 1, written = HostWrite(HostKey(0, 0), 1, written)))
        assertEquals(written, vm.state.value.config.custom[0].value)
        assertEquals(1, vm.state.value.stats.devices)
        // 自己再改值以后，对方那次旧的写入不会冲掉它
        val mine = vm.state.value.config.custom[0].copy(value = BleBytes(byteArrayOf(5)))
        vm.save(0, mine)
        host.state.value = HostState.Open(HostStats(devices = 1, reads = 1, writes = 1, written = HostWrite(HostKey(0, 0), 1, written)))
        assertEquals(mine, vm.state.value.config.custom[0])
        assertEquals(1, vm.state.value.stats.reads)
    }

    @Test
    fun `only custom service editing and start wait for saved characteristics`() {
        val disk = StandardTestDispatcher(dispatcher.scheduler)
        val first = SimCharacteristic(uuid16(0xFFE0), uuid16(0xFFE1))
        store.saved = listOf(first, first.copy(uuid = uuid16(0xFFE2)))
        val vm = SimViewModel(host, advertiser, store, true, { true }, disk)
        vm.setKind(SimKind.CUSTOM)
        vm.setPermission(true)
        vm.toggle()
        vm.delete(0)
        vm.save(1, first)
        assertTrue(host.opened.isEmpty())
        assertTrue(advertiser.specs.isEmpty())
        assertTrue(!vm.state.value.customReady)
        vm.setKind(SimKind.HEART)
        vm.toggle()
        assertTrue(vm.state.value.running)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.customReady)
        assertEquals(2, vm.state.value.config.custom.size)
        assertEquals(store.saved, vm.state.value.config.custom)
        vm.setKind(SimKind.CUSTOM)
        assertEquals(uuid16(0xFFE0), host.opened.last().single().uuid)
        assertEquals(2, host.opened.last().single().characteristics.size)
    }

    @Test
    fun `deleting the final custom characteristic ends advertising`() {
        val vm = running()
        vm.setKind(SimKind.CUSTOM)
        val opens = host.opened.size
        vm.delete(0)
        assertEquals(SimPhase.OFF, vm.state.value.phase)
        assertEquals(HostState.Closed, host.state.value)
        assertEquals(AdvertiserState.Idle, advertiser.state.value)
        vm.toggle()
        assertEquals(opens, host.opened.size)
    }

    @Test
    fun `same payload written again after local edit is a new change for only that characteristic`() {
        val other = DEFAULT_CUSTOM.single().copy(uuid = uuid16(0xFFF2))
        store.saved = DEFAULT_CUSTOM + other
        val vm = running()
        vm.setKind(SimKind.CUSTOM)
        val t = GattHostTable(host.opened.last())
        fun write(i: Int) {
            t.write("A", HostKey(0, i), BleBytes(byteArrayOf(9)), 0, false)
            host.state.value = HostState.Open(t.stats)
        }
        write(0)
        write(1)
        val edit = vm.state.value.config.custom[0].copy(value = BleBytes(byteArrayOf(5)))
        vm.save(0, edit)
        t.set(HostKey(0, 0), edit.value, false)
        write(1)
        assertEquals(edit.value, vm.state.value.config.custom[0].value)
        write(0)
        assertEquals(BleBytes(byteArrayOf(9)), vm.state.value.config.custom[0].value)
        assertEquals(t.value(HostKey(0, 0)), vm.state.value.config.custom[0].value)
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
