package dev.toolbox.feature.carperf

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.TestFrameClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarPerfViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val base = 4_000_000_000_000L
    private val fixes = MutableSharedFlow<PerfFix>(extraBufferCapacity = 64)
    private val accel = MutableSharedFlow<SensorReading>(extraBufferCapacity = 64)
    private val logs = mutableListOf<String>()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.now(): Long = base + testScheduler.currentTime * 1_000_000L

    private fun TestScope.viewModel(withGnss: Boolean = true): CarPerfViewModel {
        val vm = CarPerfViewModel(
            fixes = if (withGnss) fixes else null,
            accelerometer = accel,
            clock = { now() },
            log = { logs += it },
            frames = TestFrameClock(testScheduler),
            worker = dispatcher,
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    private val subscribed: Boolean get() = accel.subscriptionCount.value > 0 && fixes.subscriptionCount.value > 0

    /** 停着：50 Hz 加速度计（重力加一点抖动），每整秒一次速度 0 的定位。 */
    private suspend fun TestScope.parked(seconds: Int) {
        for (i in 1..seconds * 50) {
            advanceTimeBy(20)
            runCurrent()
            val wobble = if (i % 2 == 0) 0.05f else -0.05f
            accel.emit(SensorReading(floatArrayOf(wobble, 0f, 9.81f), now(), SensorAccuracy.HIGH, null))
            if (i % 50 == 0) fixes.emit(PerfFix(now(), 0.0, 0.3, null))
            runCurrent()
        }
    }

    private fun TestScope.settle() {
        advanceTimeBy(200)
        runCurrent()
    }

    @Test
    fun `sources are subscribed only while active`() = runTest(dispatcher) {
        val vm = viewModel()
        assertFalse(subscribed)
        vm.setActive(true)
        runCurrent()
        assertTrue(subscribed)
        vm.setActive(false)
        runCurrent()
        assertFalse(subscribed)
    }

    @Test
    fun `arming waits for a fix, then the mount, then gets ready`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.primary(shownArmed = false)
        runCurrent()
        assertEquals(PerfPhase.WAIT_FIX, vm.state.value.phase)
        assertTrue(vm.state.value.armed)
        parked(4)
        settle()
        assertEquals(PerfPhase.ACCEL_READY, vm.state.value.phase)
        assertEquals(0.0, vm.state.value.perf.speedMps!!, 1e-9)
    }

    @Test
    fun `a stale tap on stop does not re-arm`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.primary(shownArmed = false)
        runCurrent()
        vm.primary(shownArmed = true)
        runCurrent()
        assertEquals(PerfPhase.IDLE, vm.state.value.phase)
        // 页面上按钮还是「停止」时点的：什么也不做
        vm.primary(shownArmed = true)
        runCurrent()
        assertEquals(PerfPhase.IDLE, vm.state.value.phase)
        assertFalse(vm.state.value.armed)
    }

    @Test
    fun `a second tap on start before the button changes does not stop`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        // 同一帧里连点两下「开始」：第二下时页面上还是「开始」
        vm.primary(shownArmed = false)
        vm.primary(shownArmed = false)
        runCurrent()
        assertTrue(vm.state.value.armed)
        assertEquals(PerfPhase.WAIT_FIX, vm.state.value.phase)
    }

    @Test
    fun `going to the background interrupts an armed run`()= runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.primary(shownArmed = false)
        parked(3)
        vm.onBackground()
        runCurrent()
        val s = vm.state.value
        assertEquals(PerfPhase.IDLE, s.phase)
        assertTrue(s.perf.interrupted)
        assertFalse(s.armed)
    }

    @Test
    fun `losing the permission interrupts an armed run`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.primary(shownArmed = false)
        runCurrent()
        vm.setActive(false)
        runCurrent()
        assertEquals(PerfPhase.IDLE, vm.state.value.phase)
        assertTrue(vm.state.value.perf.interrupted)
        assertFalse(subscribed)
    }

    @Test
    fun `the timer keeps ticking without new readings`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.primary(shownArmed = false)
        parked(4)
        settle()
        assertEquals(PerfPhase.ACCEL_READY, vm.state.value.phase)
        // 不再有定位：1.5 s 后不新鲜了，只靠时钟发现
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(PerfPhase.WAIT_FIX, vm.state.value.phase)
    }

    @Test
    fun `mode changes are ignored while armed`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        vm.selectMode(PerfMode.BRAKE)
        runCurrent()
        assertEquals(PerfMode.BRAKE, vm.state.value.mode)
        vm.primary(shownArmed = false)
        runCurrent()
        assertEquals(setOf(PerfMode.ACCEL, PerfMode.CORNER), vm.state.value.disabledModes)
        vm.selectMode(PerfMode.CORNER)
        runCurrent()
        assertEquals(PerfMode.BRAKE, vm.state.value.mode)
    }

    @Test
    fun `without satellite positioning nothing is subscribed`() = runTest(dispatcher) {
        val vm = viewModel(withGnss = false)
        vm.setActive(true)
        runCurrent()
        assertFalse(vm.state.value.available)
        assertFalse(vm.state.value.canToggle(permissionReady = true))
        assertEquals(0, accel.subscriptionCount.value)
        assertTrue(logs.isEmpty())
    }
}
