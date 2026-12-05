package dev.toolbox.feature.droneid

import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceScan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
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
class DroneIdViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val sec = 1_000_000_000L

    /** 假的过滤扫描：冷流，不重放。 */
    private val adverts = MutableSharedFlow<BleServiceScan>()
    private var now = 100 * sec

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(source: MutableSharedFlow<BleServiceScan>? = adverts): DroneIdViewModel {
        val vm = DroneIdViewModel(source, { now }, compute = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        return vm
    }

    private suspend fun advert(address: String, frame: String = "0D 01 $LOCATION_HEX") =
        adverts.emit(BleServiceScan.Advert(address, -70, now, hexBytes(frame), longRange = false))

    @Test
    fun `no bluetooth le means not present`() = runTest(dispatcher) {
        val vm = viewModel(source = null)
        assertFalse(vm.state.value.present)
        assertFalse(vm.state.value.canToggle)
    }

    @Test
    fun `nothing is subscribed before the permission is ready`() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals(0, adverts.subscriptionCount.value)
        vm.setActive(true)
        assertEquals(1, adverts.subscriptionCount.value)
    }

    @Test
    fun `adverts show up on the next tick`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING, longRange = false))
        assertEquals(BleScanState.SCANNING, vm.state.value.scan)
        advert("A")
        advert("A", "0D 02 $BASIC_ID_HEX")
        assertTrue(vm.state.value.drones.isEmpty())
        now += sec
        advanceTimeBy(1_001)
        runCurrent()
        val drone = vm.state.value.drones.single()
        assertEquals("1581F5FKD229N00A", drone.basicId?.id)
        assertEquals(1, vm.state.value.heardNow)
    }

    @Test
    fun `stopping unsubscribes and keeps the cards, resuming subscribes again`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING))
        advert("A")
        now += sec
        advanceTimeBy(1_001)
        vm.toggleRunning()
        assertEquals(0, adverts.subscriptionCount.value)
        val stopped = vm.state.value
        assertFalse(stopped.running)
        assertEquals(1, stopped.drones.size)
        vm.toggleRunning()
        assertEquals(1, adverts.subscriptionCount.value)
        assertTrue(vm.state.value.running)
        assertEquals(DroneChip.STARTING, vm.state.value.chip)
        assertFalse(vm.state.value.showsCount)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING))
        assertEquals(DroneChip.LISTENING, vm.state.value.chip)
        assertTrue(vm.state.value.showsCount)
        assertEquals(1, vm.state.value.heardNow)
    }

    @Test
    fun `cards stay frozen while stopped`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING))
        advert("A")
        now += sec
        advanceTimeBy(1_001)
        runCurrent()
        vm.toggleRunning()
        val stopped = vm.state.value.drones.single()
        assertFalse(stopped.stale)
        // 停下期间没有 tick：过了「信号断了」的门限，卡片也不变
        now += 11 * sec
        advanceTimeBy(11_000)
        runCurrent()
        val later = vm.state.value.drones.single()
        assertEquals(stopped.secondsAgo, later.secondsAgo)
        assertFalse(later.stale)
        assertEquals(1, vm.state.value.heardNow)
    }

    @Test
    fun `losing the permission clears the cards`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING))
        advert("A")
        now += sec
        advanceTimeBy(1_001)
        vm.setActive(false)
        assertEquals(0, adverts.subscriptionCount.value)
        assertTrue(vm.state.value.drones.isEmpty())
        assertNull(vm.state.value.scan)
    }

    @Test
    fun `bluetooth turned off mid scan clears the cards`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        adverts.emit(BleServiceScan.State(BleScanState.SCANNING))
        advert("A")
        now += sec
        advanceTimeBy(1_001)
        adverts.emit(BleServiceScan.State(BleScanState.BLUETOOTH_OFF))
        assertEquals(BleScanState.BLUETOOTH_OFF, vm.state.value.scan)
        assertTrue(vm.state.value.drones.isEmpty())
        assertFalse(vm.state.value.canToggle)
    }
}
