package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.TestFrameClock
import dev.toolbox.core.source.gnss.GnssNavMessage
import dev.toolbox.core.source.gnss.GnssNavReading
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.location.LocationFix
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** 页面状态的转换：开始、过滤重放、暂停、清空、不支持、一直没有电文、关掉权限。 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavMessageViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scheduler = dispatcher.scheduler
    private val wall = Instant.parse("2023-11-15T04:00:00Z").toEpochMilli()

    // 共享流的 replay = 1，模拟数据源先重放一条旧值
    private val messages = MutableSharedFlow<GnssNavReading>(replay = 1, extraBufferCapacity = 64)
    private val fixes = MutableSharedFlow<LocationFix>(replay = 1)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun nowNanos() = scheduler.currentTime * 1_000_000L

    private fun viewModel(gnss: Boolean = true) = NavMessageViewModel(
        messages = if (gnss) messages else null,
        fixes = fixes,
        elapsedNanos = ::nowNanos,
        wallMillis = { wall + scheduler.currentTime },
        frameClock = TestFrameClock(scheduler),
        compute = dispatcher,
    )

    private fun TestScope.collect(vm: NavMessageViewModel) {
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
    }

    /** 等过界面的两次刷新间隔，让最新状态出来。 */
    private fun TestScope.settle() {
        advanceTimeBy(UI_WAIT_MILLIS)
        runCurrent()
    }

    private fun message(timestampNanos: Long, frame: LnavFrame = LnavFrame.clock(240, 1)) = GnssNavReading(
        GnssRawStatus.RUNNING,
        GnssNavMessage(NavTypes.GPS_L1CA, 5, -1, 1, 1, frame.bytes()),
        timestampNanos,
    )

    @Test
    fun `nothing is registered before the permission is in`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        settle()
        assertEquals(0, messages.subscriptionCount.value)
        assertFalse(vm.state.value.receiving)
        assertEquals(NavPhase.WAITING, vm.state.value.phase)
    }

    @Test
    fun `a phone without gnss never subscribes`() = runTest(dispatcher) {
        val vm = viewModel(gnss = false)
        collect(vm)
        vm.setActive(true)
        settle()
        assertFalse(vm.gnssPresent)
        assertFalse(vm.state.value.gnssPresent)
        assertFalse(vm.state.value.receiving)
        assertEquals(0, messages.subscriptionCount.value)
    }

    @Test
    fun `replayed messages from before the start are dropped`() = runTest(dispatcher) {
        messages.emit(message(timestampNanos = 0))
        advanceTimeBy(1_000)
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        settle()
        assertEquals(1, messages.subscriptionCount.value)
        assertTrue(vm.state.value.receiving)
        assertEquals(0, vm.state.value.data.total)

        messages.emit(message(nowNanos()))
        settle()
        val state = vm.state.value
        assertEquals(1, state.data.total)
        assertEquals(NavPhase.RECEIVING, state.phase)
        assertEquals(2288, state.data.gpsWeek)
    }

    @Test
    fun `pause unregisters and keeps what was received, resume carries on`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        messages.emit(message(nowNanos()))
        advanceTimeBy(10_000)
        settle()
        val before = vm.state.value.receivedSeconds
        assertTrue("$before", before in 10L..11L)

        vm.togglePause()
        settle()
        assertEquals(0, messages.subscriptionCount.value)
        assertTrue(vm.state.value.paused)
        assertFalse(vm.state.value.receiving)
        assertEquals(NavPhase.PAUSED, vm.state.value.phase)
        assertEquals(1, vm.state.value.data.total)

        // 暂停期间的时间不算进「已接收」
        advanceTimeBy(30_000)
        vm.togglePause()
        settle()
        assertEquals(1, messages.subscriptionCount.value)
        assertTrue(vm.state.value.receiving)
        assertEquals(1, vm.state.value.data.total)
        val received = vm.state.value.receivedSeconds
        assertTrue("暂停的时间不该算进去：$received", received in before..before + 2)

        messages.emit(message(nowNanos(), LnavFrame.ephemeris2(1)))
        settle()
        assertEquals(2, vm.state.value.data.total)
    }

    @Test
    fun `clear empties the store and restarts the counters`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        messages.emit(message(nowNanos()))
        advanceTimeBy(5_000)
        settle()
        assertEquals(1, vm.state.value.data.total)

        vm.clear()
        settle()
        val state = vm.state.value
        assertEquals(0, state.data.total)
        assertNull(state.data.gpsWeek)
        assertTrue(state.receivedSeconds <= 1)
        assertTrue(state.waitedSeconds <= 1)
        assertEquals(NavPhase.WAITING, state.phase)
        assertTrue(vm.state.value.receiving)
    }

    @Test
    fun `not supported shows until a message arrives`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        messages.emit(GnssNavReading(GnssRawStatus.NOT_SUPPORTED, null, nowNanos()))
        settle()
        assertTrue(vm.state.value.showUnsupported)
        // 不支持时不再说「一直没有电文」
        advanceTimeBy(70_000)
        settle()
        assertFalse(vm.state.value.silent)

        messages.emit(message(nowNanos()))
        settle()
        assertFalse(vm.state.value.showUnsupported)
        assertFalse(vm.state.value.unsupported)
        assertEquals(1, vm.state.value.data.total)
    }

    @Test
    fun `a minute without messages is called silent, not unsupported`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        messages.emit(GnssNavReading(GnssRawStatus.STARTING, null, nowNanos()))
        advanceTimeBy(30_000)
        settle()
        assertFalse(vm.state.value.silent)
        advanceTimeBy(31_000)
        settle()
        val state = vm.state.value
        assertTrue(state.silent)
        assertFalse(state.showUnsupported)
        assertTrue(state.waitedSeconds >= NavMessageUiState.SILENT_SECONDS)
    }

    @Test
    fun `losing the permission unregisters`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        settle()
        assertEquals(1, messages.subscriptionCount.value)
        vm.setActive(false)
        settle()
        assertEquals(0, messages.subscriptionCount.value)
        assertFalse(vm.state.value.receiving)
        assertFalse(vm.state.value.paused)
    }

    @Test
    fun `zenith delay appears once there are both page 18 and a fix`() = runTest(dispatcher) {
        val vm = viewModel()
        collect(vm)
        vm.setActive(true)
        runCurrent()
        messages.emit(message(nowNanos(), LnavFrame.ionoUtc()))
        settle()
        assertNotNull(vm.state.value.data.gpsIono)
        assertNull(vm.state.value.zenithDelayMeters)
        assertFalse(vm.state.value.hasFix)

        fixes.emit(LocationFix(40.0, 116.0, null, null, "gps", wall, nowNanos()))
        settle()
        assertTrue(vm.state.value.hasFix)
        // 北京时间正午前后：白天的延迟，几米
        val zenith = checkNotNull(vm.state.value.zenithDelayMeters)
        assertTrue("$zenith", zenith in 2.0..8.0)
    }

    private companion object {
        const val UI_WAIT_MILLIS = 1_100L
    }
}
