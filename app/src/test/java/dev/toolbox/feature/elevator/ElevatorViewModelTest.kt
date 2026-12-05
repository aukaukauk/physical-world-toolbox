package dev.toolbox.feature.elevator

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.TestFrameClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ElevatorViewModelTest {

    /** 可控的传感器：读数手动发，看得到有没有人订阅。 */
    private class FakeSensor(initialStatus: SensorStatus = SensorStatus.Idle) {
        val readings = MutableSharedFlow<SensorReading>(extraBufferCapacity = 64)
        val status = MutableStateFlow(initialStatus)
        val input = ElevatorInput(readings, status)
        val subscribed: Boolean get() = readings.subscriptionCount.value > 0
    }

    private val dispatcher = StandardTestDispatcher()
    private val base = 3_000_000_000_000L
    private val g = 9.81f

    /** 读数一条隔 20 ms（50 Hz），和虚拟时间同步走。 */
    private val stepMillis = 20L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.now(): Long = base + testScheduler.currentTime * 1_000_000L

    private fun TestScope.viewModel(acc: FakeSensor): ElevatorViewModel {
        val vm = ElevatorViewModel(
            accelerometer = acc.input,
            gravity = null,
            pressure = null,
            clock = { now() },
            frames = TestFrameClock(testScheduler),
            worker = dispatcher,
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        runCurrent()
        return vm
    }

    /** 按 50 Hz 发 [seconds] 秒读数，竖直加速度是 [a]（从这一段开始算的秒数）。 */
    private suspend fun TestScope.sendReadings(acc: FakeSensor, seconds: Double, a: (Double) -> Double = { 0.0 }) {
        val n = (seconds * 1000 / stepMillis).toInt()
        for (i in 0 until n) {
            advanceTimeBy(stepMillis)
            runCurrent()
            val v = (g + a(i * stepMillis / 1000.0)).toFloat()
            acc.readings.emit(SensorReading(floatArrayOf(0f, 0f, v), now(), SensorAccuracy.HIGH, null))
            runCurrent()
        }
    }

    /** 等界面状态跟上（每秒最多刷新 10 次）。 */
    private fun TestScope.settle() {
        advanceTimeBy(200)
        runCurrent()
    }

    @Test
    fun `sensors are subscribed only from start until cancel`() = runTest(dispatcher) {
        val acc = FakeSensor()
        val vm = viewModel(acc)
        assertFalse(acc.subscribed)
        assertEquals(ElevatorPhase.IDLE, vm.state.value.phase)
        assertFalse(vm.state.value.measuring)

        vm.primary(ElevatorPhase.IDLE)
        runCurrent()
        assertTrue(acc.subscribed)
        assertEquals(ElevatorPhase.CALIBRATING, vm.state.value.phase)
        assertTrue(vm.state.value.measuring)

        sendReadings(acc, 2.5)
        settle()
        assertEquals(ElevatorPhase.ARMED, vm.state.value.phase)
        assertTrue(acc.subscribed)

        vm.primary(ElevatorPhase.ARMED)
        runCurrent()
        assertEquals(ElevatorPhase.IDLE, vm.state.value.phase)
        assertFalse(vm.state.value.measuring)
        assertFalse(acc.subscribed)
    }

    @Test
    fun `a ride ends in a result, unsubscribes, and a stale finish tap keeps it`() = runTest(dispatcher) {
        val acc = FakeSensor()
        val vm = viewModel(acc)
        vm.primary(ElevatorPhase.IDLE)
        runCurrent()
        val ride = SyntheticRide(pre = 4.0, post = 3.0)
        sendReadings(acc, ride.totalSeconds) { ride.a(it) }
        settle()
        val state = vm.state.value
        assertEquals(ElevatorPhase.RESULT, state.phase)
        assertFalse(state.measuring)
        assertFalse(acc.subscribed)
        val result = state.ride.result!!
        assertEquals(RideDirection.UP, result.direction)

        // 页面还显示「手动结束」时点下去的：结果留着，不重新开始
        vm.primary(ElevatorPhase.MOVING)
        runCurrent()
        assertEquals(ElevatorPhase.RESULT, vm.state.value.phase)
        assertSame(result, vm.state.value.ride.result)
        assertFalse(acc.subscribed)

        vm.primary(ElevatorPhase.RESULT)
        runCurrent()
        assertEquals(ElevatorPhase.CALIBRATING, vm.state.value.phase)
        assertTrue(acc.subscribed)
    }

    @Test
    fun `no readings for three seconds fails and retry subscribes again`() = runTest(dispatcher) {
        val acc = FakeSensor()
        val vm = viewModel(acc)
        vm.primary(ElevatorPhase.IDLE)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(vm.state.value.ride.failed)
        advanceTimeBy(1_600)
        settle()
        assertTrue(vm.state.value.ride.failed)
        assertEquals(ElevatorPhase.IDLE, vm.state.value.phase)
        assertFalse(acc.subscribed)

        vm.retry()
        runCurrent()
        assertTrue(acc.subscribed)
        assertFalse(vm.state.value.ride.failed)
        assertEquals(ElevatorPhase.CALIBRATING, vm.state.value.phase)
    }

    @Test
    fun `a stale unavailable status is skipped and a fresh one fails`() = runTest(dispatcher) {
        // 上一次订阅留下的「读不到」：这次开始时不算
        val acc = FakeSensor(SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED))
        val vm = viewModel(acc)
        vm.primary(ElevatorPhase.IDLE)
        runCurrent()
        sendReadings(acc, 0.5)
        settle()
        assertFalse(vm.state.value.ride.failed)
        assertEquals(ElevatorPhase.CALIBRATING, vm.state.value.phase)

        acc.status.value = SensorStatus.Listening
        runCurrent()
        acc.status.value = SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED)
        settle()
        assertTrue(vm.state.value.ride.failed)
        assertFalse(acc.subscribed)
    }

    @Test
    fun `leaving the page mid measurement says so`() = runTest(dispatcher) {
        val acc = FakeSensor()
        val vm = viewModel(acc)
        vm.primary(ElevatorPhase.IDLE)
        runCurrent()
        sendReadings(acc, 1.0)
        vm.onPageHidden()
        runCurrent()
        assertEquals(ElevatorPhase.IDLE, vm.state.value.phase)
        assertEquals(ElevatorInterruption.PAGE_HIDDEN, vm.state.value.ride.interruption)
        assertFalse(acc.subscribed)
    }
}
