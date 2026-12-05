package dev.toolbox.feature.trackers

import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.blescan.translate.appleAd
import dev.toolbox.feature.blescan.translate.zeros
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class TrackersViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val sec = 1_000_000_000L

    /** 假的扫描数据源：和真的一样重放最近一份。 */
    private val readings = MutableSharedFlow<BleScanSnapshot>(replay = 1)
    private var now = 100 * sec

    private val airTag = appleAd(0x12, 0x19, 0x10, *zeros(24))

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(source: MutableSharedFlow<BleScanSnapshot>? = readings): TrackersViewModel {
        val vm = TrackersViewModel(source, { now }, compute = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        return vm
    }

    private fun snapshot(t: Long, vararg addresses: String, state: BleScanState = BleScanState.SCANNING) = BleScanSnapshot(
        state,
        addresses.map { BleDevice(it, null, -60f, true, t, advertising = airTag) },
        t,
    )

    private suspend fun send(s: BleScanSnapshot) {
        now = s.timestampNanos
        readings.emit(s)
    }

    @Test
    fun `no bluetooth le means not present`() = runTest(dispatcher) {
        val vm = viewModel(source = null)
        assertFalse(vm.state.value.present)
        assertFalse(vm.state.value.canToggle)
    }

    @Test
    fun `nothing is subscribed before the permission is ready`() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals(0, readings.subscriptionCount.value)
        assertNull(vm.state.value.scan)
        vm.setActive(true)
        assertEquals(1, readings.subscriptionCount.value)
    }

    @Test
    fun `snapshots become rows`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        send(snapshot(100 * sec, "A"))
        send(snapshot(101 * sec, "A", "B"))
        val state = vm.state.value
        assertEquals(BleScanState.SCANNING, state.scan)
        assertEquals(2, state.separatedNow)
        assertEquals(listOf("A", "B"), state.separated.map { it.address })
        assertEquals(1, state.watchedSeconds)
    }

    @Test
    fun `stopping unsubscribes and keeps the table, resuming subscribes again`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        send(snapshot(100 * sec, "A"))
        vm.toggleRunning()
        assertEquals(0, readings.subscriptionCount.value)
        val stopped = vm.state.value
        assertFalse(stopped.running)
        assertEquals(TrackersChip.STOPPED, stopped.chip)
        assertEquals(1, stopped.separated.size)
        assertTrue(stopped.canToggle)
        vm.toggleRunning()
        assertEquals(1, readings.subscriptionCount.value)
        assertTrue(vm.state.value.running)
        // 数据源重新开始扫描时先发一份空表：表和计数都不变
        send(snapshot(400 * sec))
        val restarted = vm.state.value
        assertEquals(1, restarted.separatedNow)
        assertTrue(restarted.separated.single().present)
        assertFalse(restarted.separated.single().lingering)
        // 停下的 5 分钟不算
        send(snapshot(401 * sec, "A"))
        assertEquals(1, vm.state.value.watchedSeconds)
        assertEquals(1, vm.state.value.separatedNow)
    }

    @Test
    fun `losing the permission clears the table`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        send(snapshot(100 * sec, "A"))
        vm.setActive(false)
        assertEquals(0, readings.subscriptionCount.value)
        val state = vm.state.value
        assertTrue(state.separated.isEmpty())
        assertNull(state.scan)
    }

    @Test
    fun `a stale replayed snapshot from another page is dropped`() = runTest(dispatcher) {
        readings.emit(snapshot(10 * sec, "OLD"))
        now = 100 * sec
        val vm = viewModel()
        vm.setActive(true)
        assertTrue(vm.state.value.separated.isEmpty())
        assertNull(vm.state.value.scan)
        send(snapshot(101 * sec, "A"))
        assertEquals(listOf("A"), vm.state.value.separated.map { it.address })
    }

    @Test
    fun `bluetooth switched off mid scan blocks the switch`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        send(snapshot(100 * sec, "A"))
        send(snapshot(101 * sec, state = BleScanState.BLUETOOTH_OFF))
        val state = vm.state.value
        assertTrue(state.blocked)
        assertFalse(state.canToggle)
        assertEquals(TrackersChip.BLOCKED, state.chip)
        // 打开蓝牙后接着扫：第一份是空表，表和计数不变
        send(snapshot(130 * sec))
        assertEquals(BleScanState.SCANNING, vm.state.value.scan)
        assertTrue(vm.state.value.canToggle)
        assertEquals(1, vm.state.value.separatedNow)
        assertTrue(vm.state.value.separated.single().present)
        send(snapshot(131 * sec, "A"))
        assertEquals(1, vm.state.value.separatedNow)
    }
}
