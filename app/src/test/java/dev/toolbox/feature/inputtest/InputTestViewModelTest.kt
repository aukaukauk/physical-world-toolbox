package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import android.view.MotionEvent
import dev.toolbox.core.source.TestFrameClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InputTestViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val axes = listOf(
        AxisInfo(MotionEvent.AXIS_X, "X", -1f, 1f, 0f),
        AxisInfo(MotionEvent.AXIS_Y, "Y", -1f, 1f, 0f),
    )
    private val pad = InputDeviceInfo(4, "Pad", 1, 2, DeviceKind.GAMEPAD, 1, axes, emptyList(), hasVibrator = false, batteryPercent = null)
    private val keyboard = InputDeviceInfo(6, "Keys", 3, 4, DeviceKind.KEYBOARD, 0, emptyList(), emptyList(), hasVibrator = false, batteryPercent = null)

    private fun TestScope.viewModel(devices: List<InputDeviceInfo> = listOf(pad)): InputTestViewModel {
        val vm = InputTestViewModel(
            initialDevices = devices,
            now = { testScheduler.currentTime },
            clock = TestFrameClock(testScheduler),
            idleClock = TestFrameClock(testScheduler),
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    @Test
    fun `starts with the device that was already connected`() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals(4, vm.state.value.selectedId)
        assertNotNull(vm.state.value.pad)
        assertEquals(IdleHint.WAITING, vm.state.value.idle)
    }

    @Test
    fun `starts waiting with nothing connected`() = runTest(dispatcher) {
        val vm = viewModel(emptyList())
        assertNull(vm.state.value.selected)
    }

    @Test
    fun `events show up within a frame`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.onMotionSample(4, testScheduler.currentTime, floatArrayOf(0.25f, -0.5f))
        advanceTimeBy(20)
        val left = vm.state.value.pad!!.left!!
        assertEquals(0.25f, left.x, 0f)
        assertEquals(-0.5f, left.y, 0f)
        assertEquals(IdleHint.NONE, vm.state.value.idle)
    }

    @Test
    fun `the slow hint appears without any event`() = runTest(dispatcher) {
        val vm = viewModel()
        advanceTimeBy(10_600)
        assertEquals(IdleHint.SLOW, vm.state.value.idle)
    }

    @Test
    fun `the event rate clears a second after the stick stops`() = runTest(dispatcher) {
        val vm = viewModel()
        repeat(50) {
            vm.onMotionSample(4, testScheduler.currentTime, floatArrayOf(it / 50f, 0f))
            advanceTimeBy(8)
        }
        advanceTimeBy(10)
        assertEquals(125f, vm.state.value.pad!!.rateHz!!, 2f)
        advanceTimeBy(1_600)
        assertNull(vm.state.value.pad!!.rateHz)
    }

    @Test
    fun `the state stays the same object while the gamepad lies still`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.onMotionSample(4, testScheduler.currentTime, floatArrayOf(0.2f, 0.1f))
        advanceTimeBy(2_000)
        val settled = vm.state.value
        assertNull(settled.pad!!.rateHz)
        advanceTimeBy(5_000)
        assertSame(settled, vm.state.value)
    }

    @Test
    fun `switching to a keyboard and back keeps the timed hints of the gamepad`() = runTest(dispatcher) {
        val vm = viewModel(listOf(pad, keyboard))
        vm.select(6)
        advanceTimeBy(20)
        assertEquals(IdleHint.NONE, vm.state.value.idle)
        vm.select(4)
        advanceTimeBy(20)
        assertEquals(IdleHint.WAITING, vm.state.value.idle)
        advanceTimeBy(10_600)
        assertEquals(IdleHint.SLOW, vm.state.value.idle)
    }

    @Test
    fun `rest measurement finishes after two seconds`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.onMotionSample(4, testScheduler.currentTime, floatArrayOf(0.03f, -0.04f))
        vm.toggleRest()
        advanceTimeBy(20)
        assertTrue(vm.state.value.restMeasuring)
        advanceTimeBy(2_100)
        val state = vm.state.value
        assertFalse(state.restMeasuring)
        assertEquals(0.05f, state.pad!!.rest!!.left!!.result.offset, 1e-5f)
    }

    @Test
    fun `tapping again cancels the rest measurement`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggleRest()
        advanceTimeBy(500)
        vm.toggleRest()
        advanceTimeBy(2_500)
        assertFalse(vm.state.value.restMeasuring)
        assertNull(vm.state.value.pad!!.rest)
    }

    @Test
    fun `leaving the page cancels the rest measurement and releases keys`() = runTest(dispatcher) {
        val vm = viewModel(listOf(pad, keyboard))
        vm.setListening(true)
        vm.toggleRest()
        advanceTimeBy(500)
        vm.setListening(false)
        advanceTimeBy(2_500)
        assertFalse(vm.state.value.restMeasuring)
        assertNull(vm.state.value.pad!!.rest)

        vm.setListening(true)
        vm.onKey(6, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        advanceTimeBy(20)
        assertEquals(6, vm.state.value.selectedId)
        assertEquals(1, vm.state.value.keys.pressedCount)
        vm.setListening(false)
        advanceTimeBy(20)
        assertEquals(0, vm.state.value.keys.pressedCount)
        assertEquals(1, vm.state.value.keys.maxSimultaneous)
    }

    @Test
    fun `unplugging the device while measuring ends the measurement`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggleRest()
        advanceTimeBy(300)
        vm.onDevices(emptyList())
        advanceTimeBy(20)
        assertFalse(vm.state.value.restMeasuring)
        assertNull(vm.state.value.selected)
        vm.onDevices(listOf(pad))
        advanceTimeBy(2_500)
        assertNull(vm.state.value.pad!!.rest)
    }

    @Test
    fun `selecting and clearing go through`() = runTest(dispatcher) {
        val vm = viewModel(listOf(pad, keyboard))
        vm.select(6)
        vm.onKey(6, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        vm.onKey(6, down = false, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "")
        advanceTimeBy(20)
        assertEquals(1, vm.state.value.keys.seenCount)
        vm.clearKeys()
        advanceTimeBy(20)
        assertEquals(0, vm.state.value.keys.seenCount)
        assertTrue(vm.isListed(6))
        assertNull(vm.axesOf(6))
        assertEquals(2, vm.axesOf(4)!!.size)
    }
}
