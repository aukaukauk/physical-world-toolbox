package dev.toolbox.feature.blescan.classic

import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BtClassicViewModelTest {

    /** 记下调用的假蓝牙；系统广播由测试手动发。 */
    private class FakeLink : BtClassicLink {
        val emitter = MutableSharedFlow<BtEvent>(extraBufferCapacity = 64)
        var subscribers = 0
        override val events: Flow<BtEvent> = emitter.onStart { subscribers++ }.onCompletion { subscribers-- }
        var on = true
        var startResult = true
        var starts = 0
        var stops = 0
        var bondedList: List<BtSighting>? = null
        var bondedReads = 0
        val fetched = mutableListOf<String>()

        override fun bluetoothOn(): Boolean = on

        override fun start(): Boolean {
            starts++
            return startResult
        }

        override fun stop() {
            stops++
        }

        override fun bonded(): List<BtSighting>? {
            bondedReads++
            return bondedList
        }

        override fun fetchUuids(address: String): Boolean {
            fetched += address
            return true
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val link = FakeLink()

    private val speaker = "00:11:22:33:3A:9F"
    private val car = "00:11:22:33:C0:41"
    private val phone = "00:11:22:33:12:6C"
    private val gap = BtClassicViewModel.ROUND_GAP_MILLIS
    private val timeout = BtClassicViewModel.ROUND_TIMEOUT_MILLIS

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.collect(vm: BtClassicViewModel): Job {
        val job = backgroundScope.launch { vm.state.collect { } }
        runCurrent()
        return job
    }

    /** 页面开着、「附近设备」权限到位的 ViewModel。 */
    private fun TestScope.ready(connect: Boolean = false): BtClassicViewModel {
        val vm = BtClassicViewModel(link)
        collect(vm)
        vm.setPermissions(scan = true, connect = connect)
        runCurrent()
        return vm
    }

    private fun TestScope.send(event: BtEvent) {
        check(link.emitter.tryEmit(event))
        runCurrent()
    }

    private fun TestScope.found(address: String, name: String? = null, rssi: Int? = null, cod: Int? = null) =
        send(BtEvent.Found(BtSighting(address, name, cod = cod, rssiDbm = rssi)))

    @Test
    fun `no classic bluetooth is unsupported on the first frame`() = runTest {
        val vm = BtClassicViewModel(null)
        assertFalse(vm.state.value.present)
        collect(vm)
        vm.setPermissions(scan = true, connect = true)
        vm.toggle()
        runCurrent()
        assertFalse(vm.state.value.present)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `bluetooth off on the first frame and start does nothing`() = runTest {
        link.on = false
        val vm = BtClassicViewModel(link)
        assertFalse(vm.state.value.bluetoothOn)
        collect(vm)
        vm.setPermissions(scan = true, connect = false)
        vm.toggle()
        runCurrent()
        assertEquals(0, link.starts)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `starting again while running keeps the same round`() = runTest {
        val vm = BtClassicViewModel(link)
        collect(vm)
        vm.setPermissions(scan = true, connect = false)
        vm.start()
        vm.start()
        runCurrent()
        assertEquals(1, link.starts)
        assertTrue(vm.state.value.running)
    }

    @Test
    fun `nothing is scanned until the user starts`() = runTest {
        val vm = ready()
        advanceTimeBy(60_000)
        assertEquals(1, link.subscribers)
        assertEquals(0, link.starts)
        val state = vm.state.value
        assertFalse(state.running)
        assertFalse(state.counted)
        assertEquals(0, state.round)
        assertTrue(state.rows.isEmpty())
    }

    @Test
    fun `start without the scan permission does nothing`() = runTest {
        val vm = BtClassicViewModel(link)
        collect(vm)
        vm.toggle()
        runCurrent()
        assertEquals(0, link.starts)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `found devices are listed strongest first`() = runTest {
        val vm = ready()
        vm.toggle()
        runCurrent()
        assertEquals(1, link.starts)
        assertTrue(vm.state.value.running)
        assertEquals(1, vm.state.value.round)
        assertFalse(vm.state.value.counted)

        found(car, "车载蓝牙", rssi = -67, cod = 0x200408)
        found(speaker, "客厅音箱", rssi = -52, cod = 0x240414)
        // 同一台再报一次：还是一行，信号换成新的
        found(car, rssi = -70)
        val state = vm.state.value
        assertTrue(state.counted)
        assertEquals(2, state.nearby)
        assertEquals(-52, state.rows.first().rssiDbm)
        assertEquals(listOf(speaker, car), state.rows.map { it.key })
        assertEquals(listOf(-52, -70), state.rows.map { it.rssiDbm })
        assertEquals("车载蓝牙", state.rows[1].name)
        assertEquals(BtKind.HANDSFREE, state.rows[1].kind)
        // 没有连接权限：不知道配对了几台
        assertEquals(0, state.rows.count { it.bonded })
    }

    @Test
    fun `a finished round starts the next one and stale devices drop out a round later`() = runTest {
        val vm = ready()
        vm.toggle()
        found(car, rssi = -67)
        send(BtEvent.DiscoveryFinished)
        // 隔一会儿才开下一轮
        assertEquals(1, link.starts)
        advanceTimeBy(gap + 1)
        assertEquals(2, link.starts)
        assertEquals(2, vm.state.value.round)
        // 上一轮见到的还算在附近
        assertEquals(1, vm.state.value.nearby)

        send(BtEvent.DiscoveryFinished)
        advanceTimeBy(gap + 1)
        assertEquals(3, vm.state.value.round)
        assertEquals(0, vm.state.value.nearby)
        assertTrue(vm.state.value.rows.isEmpty())
        // 跑完过一轮：台数是 0，不是「—」
        assertTrue(vm.state.value.counted)
        assertTrue(vm.state.value.running)
    }

    @Test
    fun `a round the system never ends is cancelled after the timeout`() = runTest {
        val vm = ready()
        vm.toggle()
        advanceTimeBy(timeout - 1)
        assertEquals(0, link.stops)
        advanceTimeBy(2)
        assertEquals(1, link.stops)
        advanceTimeBy(gap + 1)
        assertEquals(2, link.starts)
        assertEquals(2, vm.state.value.round)
        assertTrue(vm.state.value.running)
    }

    @Test
    fun `a refused start stops with a failure and the next start clears it`() = runTest {
        val vm = ready()
        link.startResult = false
        vm.toggle()
        runCurrent()
        assertFalse(vm.state.value.running)
        assertTrue(vm.state.value.failed)
        assertEquals(0, vm.state.value.round)

        link.startResult = true
        vm.toggle()
        runCurrent()
        assertTrue(vm.state.value.running)
        assertFalse(vm.state.value.failed)
        assertEquals(1, vm.state.value.round)
    }

    @Test
    fun `stop cancels discovery, keeps the list and starts no more rounds`() = runTest {
        val vm = ready()
        vm.toggle()
        found(car, rssi = -67)
        vm.toggle()
        runCurrent()
        assertEquals(1, link.stops)
        assertFalse(vm.state.value.running)
        assertEquals(listOf(car), vm.state.value.rows.map { it.key })
        // 取消引起的「结束」不会再开一轮
        send(BtEvent.DiscoveryFinished)
        advanceTimeBy(timeout + gap + 1)
        assertEquals(1, link.starts)

        // 再开始：接着数轮次
        vm.toggle()
        runCurrent()
        assertEquals(2, link.starts)
        assertEquals(2, vm.state.value.round)
        assertTrue(vm.state.value.running)
    }

    @Test
    fun `sightings while not scanning are ignored`() = runTest {
        val vm = ready()
        found(car, rssi = -67)
        assertTrue(vm.state.value.rows.isEmpty())
        vm.toggle()
        found(speaker, rssi = -52)
        vm.toggle()
        found(car, rssi = -67)
        assertEquals(listOf(speaker), vm.state.value.rows.map { it.key })
    }

    @Test
    fun `bonded devices are listed after nearby ones once connect is allowed`() = runTest {
        link.bondedList = listOf(BtSighting(phone, "旧手机", cod = 0x5A020C, bond = BtBond.BONDED))
        val vm = ready(connect = false)
        assertEquals(0, link.bondedReads)
        assertTrue(vm.state.value.rows.isEmpty())
        assertFalse(vm.state.value.connect)

        vm.setPermissions(scan = true, connect = true)
        runCurrent()
        assertTrue(vm.state.value.connect)
        assertEquals(1, vm.state.value.rows.count { it.bonded })
        assertEquals(listOf(phone), vm.state.value.rows.map { it.key })
        assertNull(vm.state.value.rows[0].rssiDbm)
        // 还没开始扫描：台数仍是「—」
        assertFalse(vm.state.value.counted)

        vm.toggle()
        found(car, rssi = -67)
        assertEquals(listOf(car, phone), vm.state.value.rows.map { it.key })
        assertEquals(1, vm.state.value.nearby)
    }

    @Test
    fun `each round re-reads the bonded list`() = runTest {
        link.bondedList = emptyList()
        val vm = ready(connect = true)
        vm.toggle()
        runCurrent()
        assertEquals(0, vm.state.value.rows.count { it.bonded })
        link.bondedList = listOf(BtSighting(phone, "旧手机"))
        send(BtEvent.DiscoveryFinished)
        advanceTimeBy(gap + 1)
        assertEquals(1, vm.state.value.rows.count { it.bonded })
        // 取消配对以后那台不再是已配对；没在附近、也没配对的下一轮清掉
        link.bondedList = emptyList()
        send(BtEvent.DiscoveryFinished)
        advanceTimeBy(gap + 1)
        assertEquals(0, vm.state.value.rows.count { it.bonded })
        send(BtEvent.DiscoveryFinished)
        advanceTimeBy(gap + 1)
        assertTrue(vm.state.value.rows.isEmpty())
    }

    @Test
    fun `bluetooth turning off stops the scan and turning on does not restart it`() = runTest {
        val vm = ready()
        vm.toggle()
        found(car, rssi = -67)
        send(BtEvent.Adapter(on = false))
        assertFalse(vm.state.value.bluetoothOn)
        assertFalse(vm.state.value.running)
        send(BtEvent.Adapter(on = true))
        advanceTimeBy(timeout + gap + 1)
        assertTrue(vm.state.value.bluetoothOn)
        assertFalse(vm.state.value.running)
        assertEquals(1, link.starts)
    }

    @Test
    fun `losing the scan permission stops the scan`() = runTest {
        val vm = ready()
        vm.toggle()
        runCurrent()
        assertTrue(vm.state.value.running)
        vm.setPermissions(scan = false, connect = false)
        runCurrent()
        assertFalse(vm.state.value.running)
        assertEquals(1, link.stops)
        vm.toggle()
        runCurrent()
        assertEquals(1, link.starts)
    }

    @Test
    fun `selecting a device opens its detail and unknown addresses are ignored`() = runTest {
        val vm = ready()
        vm.toggle()
        found(speaker, "客厅音箱", rssi = -52, cod = 0x240414)
        vm.select("00:00:00:00:00:01")
        runCurrent()
        assertNull(vm.state.value.detail)
        vm.select(speaker.lowercase())
        runCurrent()
        val detail = vm.state.value.detail
        assertNotNull(detail)
        assertEquals("客厅音箱", detail!!.name)
        assertEquals("0x240414", detail.cod)
        assertEquals(-52, detail.rssiDbm)
        vm.select(null)
        runCurrent()
        assertNull(vm.state.value.detail)
    }

    @Test
    fun `the open device survives pruning and keeps its last signal`() = runTest {
        val vm = ready()
        vm.toggle()
        found(speaker, rssi = -52)
        vm.select(speaker)
        repeat(3) {
            send(BtEvent.DiscoveryFinished)
            advanceTimeBy(gap + 1)
        }
        assertEquals(4, vm.state.value.round)
        assertEquals(0, vm.state.value.nearby)
        assertEquals(-52, vm.state.value.detail?.rssiDbm)
    }

    @Test
    fun `services are asked for only with connect permission and arrive in the detail`() = runTest {
        val vm = ready(connect = false)
        vm.toggle()
        found(speaker, rssi = -52)
        vm.select(speaker)
        vm.fetchServices()
        assertTrue(link.fetched.isEmpty())

        vm.setPermissions(scan = true, connect = true)
        vm.fetchServices()
        assertEquals(listOf(speaker), link.fetched)
        assertTrue(vm.state.value.detail!!.services.isEmpty())
        send(BtEvent.Uuids(speaker, listOf("0000110b-0000-1000-8000-00805f9b34fb", "00000000-0000-0000-0000-000000000000")))
        assertEquals(listOf(BtService(BtProfile.AUDIO_SINK, "0x110B")), vm.state.value.detail!!.services)

        // 没开着详情时不查
        vm.select(null)
        vm.fetchServices()
        assertEquals(1, link.fetched.size)
    }

    @Test
    fun `name and bond changes update known devices`() = runTest {
        val vm = ready(connect = true)
        vm.toggle()
        found(car, rssi = -67)
        send(BtEvent.Name(car, "车载蓝牙"))
        assertEquals("车载蓝牙", vm.state.value.rows[0].name)
        // 不在表里的设备改名不加行
        send(BtEvent.Name(phone, "旧手机"))
        assertEquals(1, vm.state.value.rows.size)

        link.bondedList = listOf(BtSighting(car, "车载蓝牙"))
        send(BtEvent.Bond(car, BtBond.BONDED))
        assertTrue(vm.state.value.rows[0].bonded)
        assertEquals(1, vm.state.value.rows.count { it.bonded })
        link.bondedList = emptyList()
        send(BtEvent.Bond(car, BtBond.NONE))
        assertFalse(vm.state.value.rows[0].bonded)
        assertEquals(0, vm.state.value.rows.count { it.bonded })
    }

    @Test
    fun `leaving the page stops the scan and the broadcasts`() = runTest {
        val vm = BtClassicViewModel(link)
        val page = collect(vm)
        vm.setPermissions(scan = true, connect = false)
        vm.toggle()
        found(car, rssi = -67)
        assertTrue(vm.state.value.running)

        page.cancel()
        advanceTimeBy(SCREEN_STOP_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertEquals(0, link.subscribers)
        assertEquals(1, link.stops)
        advanceTimeBy(timeout + gap + 1)
        assertEquals(1, link.starts)

        // 回到页面：不自动开始，见到过的设备还在
        collect(vm)
        assertEquals(1, link.subscribers)
        assertFalse(vm.state.value.running)
        assertEquals(listOf(car), vm.state.value.rows.map { it.key })
    }
}
