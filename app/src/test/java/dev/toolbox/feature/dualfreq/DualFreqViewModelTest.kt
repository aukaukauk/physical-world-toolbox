package dev.toolbox.feature.dualfreq

import dev.toolbox.core.settings.MemoryToolOptions
import dev.toolbox.core.source.TestFrameClock
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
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

/** ViewModel 的接线：权限到位才订阅、过滤重放、页签、开始 / 取消、中途关掉权限、没有卫星定位。 */
@OptIn(ExperimentalCoroutinesApi::class)
class DualFreqViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scheduler = dispatcher.scheduler
    private val scene = ShiftScene(ShiftScene.SEVEN, doubleArrayOf(0.05, 0.0, 0.0))

    // 共享流的 replay = 1，模拟数据源先重放一条旧值
    private val measurements = MutableSharedFlow<GnssMeasurementSnapshot>(replay = 1, extraBufferCapacity = 64)
    private val satellites = MutableSharedFlow<GnssSnapshot>(replay = 1, extraBufferCapacity = 64)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** 虚拟时间从 1000 秒起算，免得「早于开始时刻」的判断碰到 0。 */
    private fun nowNanos() = (scheduler.currentTime + 1_000_000L) * 1_000_000L

    private fun viewModel(gnss: Boolean = true) = DualFreqViewModel(
        measurements = if (gnss) measurements else null,
        satellites = satellites,
        elapsedNanos = ::nowNanos,
        frameClock = TestFrameClock(scheduler),
        compute = dispatcher,
    )

    private fun TestScope.collect(vm: DualFreqViewModel) {
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
    }

    private fun TestScope.settle() {
        advanceTimeBy(UI_WAIT_MILLIS)
        runCurrent()
    }

    /** 送一个场景历元（时间戳是此刻）。 */
    private fun TestScope.epoch(t: Double) {
        measurements.tryEmit(Fx.snapshot(nowNanos(), scene.observations(t)))
        runCurrent()
    }

    @Test
    fun `opens on the tab used last time`() {
        val options = MemoryToolOptions()
        fun open() = DualFreqViewModel(measurements, satellites, ::nowNanos, TestFrameClock(scheduler), dispatcher, options)
        open().selectTab(DualFreqTab.SHIFT)
        assertEquals(DualFreqTab.SHIFT, open().state.value.tab)
    }

    @Test
    fun `nothing is registered before the permission is in`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        settle()
        assertEquals(0, measurements.subscriptionCount.value)
        assertFalse(vm.state.value.receiving)
    }

    @Test
    fun `replayed readings are dropped and new ones counted`() = runTest(dispatcher) {
        // 别的页面留下的旧历元
        measurements.tryEmit(Fx.snapshot(0L, scene.observations(-60.0)))
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        settle()
        assertEquals(1, measurements.subscriptionCount.value)
        assertTrue(vm.state.value.receiving)
        assertNull("重放的旧值不算", vm.state.value.rawStatus)
        satellites.tryEmit(Fx.satellites(nowNanos(), scene.sats))
        epoch(-30.0)
        settle()
        assertEquals(GnssRawStatus.RUNNING, vm.state.value.rawStatus)
    }

    @Test
    fun `a replayed status from another page still reaches the state`() = runTest(dispatcher) {
        // 原始数据页先注册好，只报过一次「不支持」；这一页回来时只能从重放里拿到它
        measurements.tryEmit(Fx.status(0L, GnssRawStatus.NOT_SUPPORTED))
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        settle()
        assertEquals(GnssRawStatus.NOT_SUPPORTED, vm.state.value.rawStatus)
        assertTrue(vm.state.value.rawUnsupported)
    }

    @Test
    fun `tab selection is kept in the state`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.selectTab(DualFreqTab.SHIFT)
        settle()
        assertEquals(DualFreqTab.SHIFT, vm.state.value.tab)
    }

    @Test
    fun `start counts down and losing the permission cancels it`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        satellites.tryEmit(Fx.satellites(nowNanos(), scene.sats))
        runCurrent()
        for (i in 0..2) {
            epoch(-30.0 + i)
            advanceTimeBy(1_000)
        }
        settle()
        assertTrue(vm.state.value.canStartShift)
        vm.startShift()
        settle()
        assertEquals(ShiftStep.STILL_BEFORE, vm.state.value.shift.step)
        assertTrue(vm.state.value.measuring)
        // 开始以后过了 0.6 + 5 + 0.6 秒：放稳那一步还剩 13.8 秒
        advanceTimeBy(5_000)
        settle()
        assertEquals(14, vm.state.value.shift.secondsLeft)

        vm.setActive(false)
        settle()
        assertEquals(0, measurements.subscriptionCount.value)
        assertFalse(vm.state.value.measuring)
        assertEquals(ShiftStep.IDLE, vm.state.value.shift.step)
    }

    @Test
    fun `cancel stops the experiment`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        satellites.tryEmit(Fx.satellites(nowNanos(), scene.sats))
        for (i in 0..2) {
            epoch(-30.0 + i)
            advanceTimeBy(1_000)
        }
        vm.startShift()
        settle()
        assertTrue(vm.state.value.measuring)
        vm.cancelShift()
        settle()
        assertFalse(vm.state.value.measuring)
        assertTrue("取消以后还在接收", vm.state.value.receiving)
    }

    @Test
    fun `without satellite positioning nothing ever starts`() = runTest(dispatcher) {
        val vm = viewModel(gnss = false)
        collect(vm)
        vm.setActive(true)
        settle()
        assertFalse(vm.gnssPresent)
        assertFalse(vm.state.value.gnssPresent)
        assertFalse(vm.state.value.receiving)
    }

    private companion object {
        const val UI_WAIT_MILLIS = 600L
    }
}
