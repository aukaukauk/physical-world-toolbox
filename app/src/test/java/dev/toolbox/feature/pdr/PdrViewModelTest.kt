package dev.toolbox.feature.pdr

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.TestFrameClock
import dev.toolbox.feature.steps.StepTracker
import dev.toolbox.feature.steps.StrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PdrViewModelTest {

    /** 可控的传感器：读数手动发，看得到有没有人订阅。 */
    private class FakeSensor(initialStatus: SensorStatus = SensorStatus.Idle) {
        val readings = MutableSharedFlow<SensorReading>(extraBufferCapacity = 64)
        val status = MutableStateFlow(initialStatus)
        /** 读数流被订阅过几次（每次订阅对应一次注册传感器）。 */
        var subscriptions = 0
            private set
        val input = PdrInput(
            flow {
                subscriptions++
                emitAll(readings)
            },
            status,
        )
        val subscribed: Boolean get() = readings.subscriptionCount.value > 0
    }

    private class MemoryStrideStore(var saved: Int? = null) : StrideStore {
        override fun load(): Int? = saved

        override fun save(strideCm: Int) {
            saved = strideCm
        }
    }

    private val dispatcher = StandardTestDispatcher()
    private val base = 2_000_000_000_000L

    private val detector = FakeSensor()
    private val gyro = FakeSensor()
    private val compass = FakeSensor()
    private val store = MemoryStrideStore()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.now(): Long = base + testScheduler.currentTime * 1_000_000L

    private fun TestScope.viewModel(withGyro: Boolean = true): PdrViewModel {
        val vm = PdrViewModel(
            detector = detector.input,
            gyroHeading = if (withGyro) gyro.input else null,
            compassHeading = compass.input,
            pressure = null,
            strideStore = store,
            clock = { now() },
            frames = TestFrameClock(testScheduler),
            worker = dispatcher,
            io = dispatcher,
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    /** 等界面状态跟上（每秒最多刷新 10 次）。 */
    private fun TestScope.settle() {
        advanceTimeBy(200)
        runCurrent()
    }

    private fun reading(values: FloatArray, t: Long) = SensorReading(values, t, SensorAccuracy.HIGH, null)

    /** 平放、顶边朝北。 */
    private val north = floatArrayOf(0f, 0f, 0f, 1f)

    /** 发 [millis] 毫秒朝北的方向读数（每 20 ms 一条），时间跟着走。 */
    private suspend fun TestScope.sendHeading(sensor: FakeSensor, millis: Long) {
        repeat((millis / 20).toInt()) {
            advanceTimeBy(20)
            runCurrent()
            sensor.readings.emit(reading(north, now()))
            runCurrent()
        }
    }

    private suspend fun TestScope.step() {
        detector.readings.emit(reading(floatArrayOf(1f), now()))
        runCurrent()
    }

    @Test
    fun `sensors are subscribed only while active`() = runTest(dispatcher) {
        val vm = viewModel()
        assertFalse(detector.subscribed)
        vm.setActive(true)
        runCurrent()
        assertTrue(detector.subscribed)
        assertTrue(gyro.subscribed)
        assertFalse(compass.subscribed)
        vm.setActive(false)
        runCurrent()
        assertFalse(detector.subscribed)
        assertFalse(gyro.subscribed)
    }

    @Test
    fun `switching to compass changes which heading sensor is read`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        vm.selectMode(HeadingMode.COMPASS)
        runCurrent()
        assertTrue(compass.subscribed)
        assertFalse(gyro.subscribed)
        settle()
        assertEquals(HeadingMode.COMPASS, vm.state.value.mode)
    }

    @Test
    fun `without a gyro the page starts in compass mode`() = runTest(dispatcher) {
        val vm = viewModel(withGyro = false)
        assertEquals(HeadingMode.COMPASS, vm.state.value.mode)
        vm.selectMode(HeadingMode.GYRO)
        settle()
        assertEquals(HeadingMode.COMPASS, vm.state.value.mode)
        assertEquals(setOf(HeadingMode.GYRO), vm.state.value.disabledModes)
    }

    @Test
    fun `steps count only after start and draw the walk`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        sendHeading(gyro, 600)
        step()
        settle()
        assertEquals(PdrState.IDLE, vm.state.value.recordState)
        assertEquals(0, vm.state.value.steps)

        vm.toggle()
        sendHeading(gyro, 600)
        step()
        settle()
        val s = vm.state.value
        assertEquals(PdrState.RECORDING, s.recordState)
        assertEquals(1, s.steps)
        assertEquals(2, s.points.size)
        assertEquals(0.7, s.points.last().north, 1e-6)
        assertEquals(0.7, s.distanceMeters!!, 1e-9)
    }

    @Test
    fun `a replayed step from before start is not counted`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        runCurrent()
        val old = now()
        advanceTimeBy(1_000)
        vm.toggle()
        sendHeading(gyro, 200)
        detector.readings.emit(reading(floatArrayOf(1f), old))
        runCurrent()
        settle()
        assertEquals(0, vm.state.value.steps)
    }

    @Test
    fun `mode cannot change once recording started`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        vm.toggle()
        vm.selectMode(HeadingMode.COMPASS)
        settle()
        assertEquals(HeadingMode.GYRO, vm.state.value.mode)
        assertTrue(gyro.subscribed)
        assertEquals(setOf(HeadingMode.COMPASS), vm.state.value.disabledModes)
    }

    @Test
    fun `going to the background stops and says so`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        vm.toggle()
        settle()
        assertTrue(vm.state.value.recording)
        vm.onBackground()
        settle()
        assertEquals(PdrState.STOPPED, vm.state.value.recordState)
        assertTrue(vm.state.value.autoStopped)
        vm.toggle()
        settle()
        assertTrue(vm.state.value.recording)
        assertFalse(vm.state.value.autoStopped)
    }

    @Test
    fun `elapsed time advances while recording`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        vm.toggle()
        advanceTimeBy(5_000)
        settle()
        assertTrue(vm.state.value.elapsedMillis in 4_900L..5_300L)
    }

    @Test
    fun `clear needs a second tap within three seconds`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        vm.toggle()
        sendHeading(gyro, 600)
        step()
        settle()
        vm.clear()
        settle()
        assertTrue(vm.state.value.clearArmed)
        assertEquals(1, vm.state.value.steps)
        advanceTimeBy(PdrViewModel.CLEAR_CONFIRM_MILLIS)
        settle()
        assertFalse(vm.state.value.clearArmed)
        vm.clear()
        vm.clear()
        settle()
        assertEquals(PdrState.IDLE, vm.state.value.recordState)
        assertEquals(0, vm.state.value.steps)
        assertNull(vm.state.value.distanceMeters)
    }

    @Test
    fun `registration failure shows until the sensor comes back`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setActive(true)
        settle()
        assertFalse(vm.state.value.failure)
        detector.status.value = SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED)
        settle()
        assertTrue(vm.state.value.failure)
        assertFalse(vm.state.value.canToggle(permissionReady = true))
        assertEquals(1, detector.subscriptions)
        assertEquals(1, gyro.subscriptions)
        vm.retry()
        runCurrent()
        // 重试要把步伐检测和当前的方向传感器都退订再重新订阅一次
        assertEquals(2, detector.subscriptions)
        assertEquals(2, gyro.subscriptions)
        assertTrue(detector.subscribed)
        assertTrue(gyro.subscribed)
        assertEquals(0, compass.subscriptions)
        detector.status.value = SensorStatus.Listening
        settle()
        assertFalse(vm.state.value.failure)
    }

    @Test
    fun `failure is not shown before the page is active`() = runTest(dispatcher) {
        detector.status.value = SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION)
        val vm = viewModel()
        settle()
        assertFalse(vm.state.value.failure)
    }

    @Test
    fun `saved stride is loaded and changes are saved within range`() = runTest(dispatcher) {
        store.saved = 119
        val vm = viewModel()
        settle()
        assertEquals(119, vm.state.value.strideCm)
        vm.changeStride(1)
        settle()
        assertEquals(StepTracker.MAX_STRIDE_CM, vm.state.value.strideCm)
        assertEquals(StepTracker.MAX_STRIDE_CM, store.saved)
        store.saved = null
        vm.changeStride(1)
        settle()
        assertNull(store.saved)
        assertFalse(vm.state.value.canIncreaseStride)
    }
}
