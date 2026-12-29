package dev.toolbox.feature.irshutter

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.settings.MemoryToolOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrShutterViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scheduler: TestCoroutineScheduler get() = dispatcher.scheduler

    /**
     * 假的发射头：阻塞到这一段发完，记下开始时刻；[failOn] 里的第几次（从 0 数）抛异常。
     * [stuckFailOn] 里的那几次像卡在系统调用里一样不理会取消，发完才抛异常。
     */
    private class FakeEmitter(
        private val scheduler: TestCoroutineScheduler,
        override val hasEmitter: Boolean = true,
        override val carrierRanges: List<IntRange> = listOf(30_000..57_000),
        private val failOn: Set<Int> = emptySet(),
        private val stuckFailOn: Set<Int> = emptySet(),
    ) : ShutterEmitter {
        val starts = mutableListOf<Long>()
        val patterns = mutableListOf<IrPattern>()
        override suspend fun transmit(pattern: IrPattern) {
            val index = starts.size
            starts += scheduler.currentTime
            patterns += pattern
            if (index in stuckFailOn) {
                withContext(NonCancellable) {
                    delay(pattern.totalMicros / 1000)
                    throw IllegalStateException("发射头忙")
                }
            }
            delay(pattern.totalMicros / 1000)
            if (index in failOn) throw IllegalArgumentException("红外发射器未报告对该载波频率的支持")
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(emitter: ShutterEmitter) = IrShutterViewModel(emitter) { scheduler.currentTime }

    /** 间隔 1 秒、5 张。 */
    private fun IrShutterViewModel.fastest() {
        setInterval(0)
        setShots(0)
    }

    @Test
    fun `opens with the camera and the steps used last time`() = runTest(dispatcher) {
        val options = MemoryToolOptions()
        val emitter = FakeEmitter(scheduler)
        val first = IrShutterViewModel(emitter, options) { scheduler.currentTime }
        first.selectBrand(CameraBrand.entries.last())
        first.setInterval(DEFAULT_INTERVAL_INDEX + 1)
        first.setShots(DEFAULT_SHOTS_INDEX + 1)
        val before = first.state.value
        val after = IrShutterViewModel(emitter, options) { scheduler.currentTime }.state.value
        assertEquals(before.brand, after.brand)
        assertEquals(before.command, after.command)
        assertEquals(before.intervalIndex, after.intervalIndex)
        assertEquals(before.shotsIndex, after.shotsIndex)
        assertEquals(false, after.running)
    }

    @Test
    fun `a stored command the camera does not have falls back`() = runTest(dispatcher) {
        val brand = CameraBrand.entries.first { ShutterCodes.commands(it).size < ShutterCommand.entries.size }
        val missing = ShutterCommand.entries.first { it !in ShutterCodes.commands(brand) }
        val options = MemoryToolOptions(mutableMapOf("brand" to brand.name, "command" to missing.name))
        val state = IrShutterViewModel(FakeEmitter(scheduler), options) { scheduler.currentTime }.state.value
        assertEquals(brand, state.brand)
        assertEquals(ShutterCommand.SHUTTER, state.command)
    }

    @Test
    fun `without an emitter nothing can be sent`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, hasEmitter = false, carrierRanges = emptyList())
        val vm = viewModel(emitter)
        val s = vm.state.value
        assertFalse(s.hasEmitter)
        assertFalse(s.canShoot)
        assertFalse(s.canToggleRun)
        vm.shootOnce()
        vm.toggleRun()
        assertEquals(ShutterPhase.IDLE, vm.state.value.phase)
        assertTrue(emitter.starts.isEmpty())
    }

    @Test
    fun `the emitter's ranges are in the very first state`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler, carrierRanges = listOf(38_000..38_000)))
        assertEquals(listOf(38_000..38_000), vm.state.value.carrierRanges)
        assertTrue(vm.state.value.plan.first!!.degraded)
    }

    @Test
    fun `an interval run shoots the set count on time and ends as done`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.fastest()
        assertEquals(1, vm.state.value.intervalSeconds)
        assertEquals(5, vm.state.value.shots)
        vm.toggleRun()
        assertTrue(vm.state.value.running)
        assertTrue(vm.state.value.sending)
        assertEquals(0, vm.state.value.shotsTaken)
        advanceTimeBy(200)
        runCurrent()
        assertFalse(vm.state.value.sending)
        assertEquals(1, vm.state.value.shotsTaken)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ShutterPhase.DONE, s.phase)
        assertEquals(5, s.shotsTaken)
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L), emitter.starts)
        assertNull(s.nextInMillis)
        assertFalse(s.sending)
    }

    @Test
    fun `the countdown follows the clock between shots`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.toggleRun()
        advanceTimeBy(2_001)
        runCurrent()
        val s = vm.state.value
        assertEquals(3_000L, s.nextInMillis)
        vm.stopAll()
    }

    @Test
    fun `leaving the page stops the run and says why`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.toggleRun()
        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(2, vm.state.value.shotsTaken)
        vm.stopAll()
        val s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertEquals(ShutterStopReason.BACKGROUND, s.stopReason)
        assertNull(s.nextInMillis)
        advanceTimeBy(60_000)
        assertEquals(2, emitter.starts.size)
        assertEquals(2, vm.state.value.shotsTaken)
    }

    @Test
    fun `stopping by hand gives no reason`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.toggleRun()
        vm.toggleRun()
        assertEquals(ShutterPhase.STOPPED, vm.state.value.phase)
        assertNull(vm.state.value.stopReason)
        advanceTimeBy(60_000)
        assertEquals(1, emitter.starts.size)
        assertEquals(ShutterPhase.STOPPED, vm.state.value.phase)
    }

    @Test
    fun `stopping keeps the count, changing the settings afterwards does not touch it`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        assertNull(vm.state.value.shownShots)
        vm.toggleRun()
        advanceTimeBy(6_000)
        runCurrent()
        // 拍摄中调张数：先停下
        vm.setShots(DEFAULT_SHOTS_INDEX - 1)
        assertEquals(ShutterPhase.STOPPED, vm.state.value.phase)
        assertEquals(20, vm.state.value.shots)
        vm.setShots(DEFAULT_SHOTS_INDEX)
        assertEquals(2, vm.state.value.shotsTaken)
        assertEquals(2, vm.state.value.shownShots)
    }

    @Test
    fun `an unlimited run that reaches the cap ends as done`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.setInterval(0)
        vm.setShots(SHOTS_LADDER.lastIndex)
        assertNull(vm.state.value.shots)
        vm.toggleRun()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ShutterPhase.DONE, s.phase)
        assertEquals(MAX_SHOTS, s.shotsTaken)
        assertEquals(MAX_SHOTS, emitter.starts.size)
    }

    @Test
    fun `a send that fails after a manual stop does not count as a failure`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, stuckFailOn = setOf(0))
        val vm = viewModel(emitter)
        vm.toggleRun()
        assertTrue(vm.state.value.sending)
        vm.toggleRun()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertNull(s.stopReason)
        assertNull(s.failure)
        assertFalse(s.sending)
        assertEquals(1, emitter.starts.size)
    }

    @Test
    fun `a late failure from the old run leaves a restarted run alone`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, stuckFailOn = setOf(0))
        val vm = viewModel(emitter)
        vm.toggleRun()
        vm.toggleRun()
        vm.toggleRun()
        // 旧的那段 135 ms 后才放开发射头并抛异常，新一轮接着发
        advanceTimeBy(300)
        runCurrent()
        var s = vm.state.value
        assertEquals(ShutterPhase.RUNNING, s.phase)
        assertNull(s.stopReason)
        assertNull(s.failure)
        assertEquals(1, s.shotsTaken)
        assertEquals(2, emitter.starts.size)
        // 新一轮还能正常停下，之后不再发
        vm.toggleRun()
        advanceTimeBy(60_000)
        s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertEquals(2, emitter.starts.size)
    }

    @Test
    fun `a transmit failure stops the run and keeps the message`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, failOn = setOf(1))
        val vm = viewModel(emitter)
        vm.toggleRun()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertEquals(ShutterStopReason.FAILED, s.stopReason)
        assertEquals("红外发射器未报告对该载波频率的支持", s.failure)
        assertEquals(1, s.shotsTaken)
        assertFalse(s.sending)
        assertEquals(2, emitter.starts.size)
    }

    @Test
    fun `starting again clears the count, the reason and the failure`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, failOn = setOf(1))
        val vm = viewModel(emitter)
        vm.toggleRun()
        advanceUntilIdle()
        vm.toggleRun()
        val s = vm.state.value
        assertEquals(ShutterPhase.RUNNING, s.phase)
        assertNull(s.stopReason)
        assertNull(s.failure)
        assertEquals(0, s.shotsTaken)
        vm.stopAll()
    }

    @Test
    fun `changing a setting mid run stops first, then applies it`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.toggleRun()
        vm.setInterval(DEFAULT_INTERVAL_INDEX + 1)
        var s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertNull(s.stopReason)
        assertEquals(6, s.intervalSeconds)

        vm.toggleRun()
        vm.selectBrand(CameraBrand.CANON)
        s = vm.state.value
        assertEquals(ShutterPhase.STOPPED, s.phase)
        assertEquals(CameraBrand.CANON, s.brand)
        advanceTimeBy(60_000)
        assertEquals(2, emitter.starts.size)
    }

    @Test
    fun `a brand without the chosen command falls back to the shutter`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.selectCommand(ShutterCommand.VIDEO)
        assertEquals(ShutterCommand.VIDEO, vm.state.value.command)
        vm.selectBrand(CameraBrand.CANON)
        assertEquals(ShutterCommand.SHUTTER, vm.state.value.command)
        vm.selectCommand(ShutterCommand.DELAY_2S)
        vm.selectBrand(CameraBrand.SONY)
        assertEquals(ShutterCommand.DELAY_2S, vm.state.value.command)
        // 尼康没有录像指令：不接受
        vm.selectBrand(CameraBrand.NIKON)
        vm.selectCommand(ShutterCommand.VIDEO)
        assertEquals(ShutterCommand.SHUTTER, vm.state.value.command)
    }

    @Test
    fun `the video command can be sent once but not on an interval`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.selectCommand(ShutterCommand.VIDEO)
        assertFalse(vm.state.value.canRun)
        assertFalse(vm.state.value.canToggleRun)
        vm.toggleRun()
        assertEquals(ShutterPhase.IDLE, vm.state.value.phase)
        assertTrue(vm.state.value.canShoot)
        vm.shootOnce()
        advanceUntilIdle()
        assertEquals(1, emitter.starts.size)
        assertEquals(ShutterCodes.pattern(CameraBrand.SONY, ShutterCommand.VIDEO), emitter.patterns.single())
        assertEquals(1, vm.state.value.shotsTaken)
        // 录像发一次不是拍了一张，快门里不写张数
        assertNull(vm.state.value.shownShots)
    }

    @Test
    fun `a single shot blocks the buttons while it is being sent`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.shootOnce()
        var s = vm.state.value
        assertTrue(s.sending)
        assertFalse(s.canShoot)
        assertFalse(s.canToggleRun)
        vm.shootOnce()
        vm.toggleRun()
        advanceUntilIdle()
        s = vm.state.value
        assertEquals(1, emitter.starts.size)
        assertFalse(s.sending)
        assertEquals(1, s.shotsTaken)
        assertEquals(ShutterPhase.IDLE, s.phase)
        vm.shootOnce()
        advanceUntilIdle()
        assertEquals(2, vm.state.value.shotsTaken)
    }

    @Test
    fun `leaving the page during a single shot clears sending and writes no failure`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, stuckFailOn = setOf(0))
        val vm = viewModel(emitter)
        vm.shootOnce()
        assertTrue(vm.state.value.sending)
        vm.stopAll()
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.sending)
        assertNull(s.failure)
        assertEquals(0, s.shotsTaken)
        assertEquals(ShutterPhase.IDLE, s.phase)
    }

    @Test
    fun `a single shot after a run goes back to idle and keeps counting`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.fastest()
        vm.toggleRun()
        advanceUntilIdle()
        assertEquals(ShutterPhase.DONE, vm.state.value.phase)
        vm.shootOnce()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(ShutterPhase.IDLE, s.phase)
        assertEquals(6, s.shotsTaken)
    }

    @Test
    fun `a failed single shot keeps the phase and shows the message until the next one`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, failOn = setOf(0))
        val vm = viewModel(emitter)
        vm.shootOnce()
        advanceUntilIdle()
        var s = vm.state.value
        assertEquals(ShutterPhase.IDLE, s.phase)
        assertEquals(0, s.shotsTaken)
        assertEquals("红外发射器未报告对该载波频率的支持", s.failure)
        vm.shootOnce()
        s = vm.state.value
        assertNull(s.failure)
        advanceUntilIdle()
        assertEquals(1, vm.state.value.shotsTaken)
    }

    @Test
    fun `a carrier the phone cannot reach disables both buttons`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, carrierRanges = listOf(40_000..40_000))
        val vm = viewModel(emitter)
        vm.selectBrand(CameraBrand.CANON)
        val s = vm.state.value
        assertFalse(s.canShoot)
        assertFalse(s.canToggleRun)
        vm.shootOnce()
        vm.toggleRun()
        assertTrue(emitter.starts.isEmpty())
        // 换回索尼（40 kHz）就能发
        vm.selectBrand(CameraBrand.SONY)
        assertTrue(vm.state.value.canShoot)
    }

    @Test
    fun `a degraded carrier is what actually goes out`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, carrierRanges = listOf(36_000..36_000, 38_000..38_000))
        val vm = viewModel(emitter)
        vm.selectBrand(CameraBrand.CANON)
        vm.shootOnce()
        advanceUntilIdle()
        assertEquals(36_000, emitter.patterns.single().carrierHz)
    }

    @Test
    fun `positions outside the ladders are ignored`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.setInterval(INTERVAL_LADDER_SECONDS.lastIndex)
        vm.setShots(SHOTS_LADDER.lastIndex)
        vm.setInterval(INTERVAL_LADDER_SECONDS.size)
        vm.setShots(SHOTS_LADDER.size)
        assertEquals(600, vm.state.value.intervalSeconds)
        assertNull(vm.state.value.shots)
        vm.fastest()
        assertEquals(0, vm.state.value.intervalIndex)
        assertEquals(0, vm.state.value.shotsIndex)
    }

    @Test
    fun `changing a setting while idle keeps the phase`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.setShots(DEFAULT_SHOTS_INDEX + 1)
        assertEquals(ShutterPhase.IDLE, vm.state.value.phase)
        assertEquals(50, vm.state.value.shots)
    }
}
