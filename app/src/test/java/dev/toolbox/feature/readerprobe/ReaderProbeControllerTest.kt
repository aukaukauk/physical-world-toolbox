package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.nfc.hce.ObservePort
import dev.toolbox.core.nfc.hce.PollFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderProbeControllerTest {
    /** 记下调用顺序；观察模式在第 [acceptOn] 次请求时才答应（0 表示一直不答应）。 */
    private class FakePort(var acceptOn: Int = 1) : ObservePort {
        val calls = mutableListOf<String>()
        var observeRequests = 0

        override fun prefer(): Boolean {
            calls += "prefer"
            return true
        }

        override fun unprefer() {
            calls += "unprefer"
        }

        override fun setListenOnly(on: Boolean) {
            calls += "listenOnly=$on"
        }

        override fun setObserveMode(on: Boolean): Boolean {
            calls += "observe=$on"
            if (!on) return true
            observeRequests++
            return acceptOn > 0 && observeRequests >= acceptOn
        }
    }

    private val leave = listOf("observe=false", "listenOnly=false", "unprefer")

    private val hub = HceHub()
    private val ticks = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    private var now = 0L
    private var latest = ReaderProbeUiState()

    private fun TestScope.controller(): ReaderProbeController {
        val c = ReaderProbeController(hub, backgroundScope, ticks) { now }
        backgroundScope.launch { c.state.collect { latest = it } }
        runCurrent()
        return c
    }

    private fun reqa(t: Long) = PollFrame('A', byteArrayOf(0x26), t, 120)
    private fun reqb(t: Long) = PollFrame('B', byteArrayOf(0x05, 0x00, 0x00), t, 140)

    private fun TestScope.frames(vararg f: PollFrame, arrival: Long = now) {
        hub.onFrames(f.toList(), arrival)
        runCurrent()
    }

    @Test fun `starts idle and does not listen on its own`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        assertFalse(latest.listening)
        assertEquals(ProbeStatus.IDLE, latest.status)
        val port = FakePort()
        c.engage(port)
        assertTrue(port.calls.isEmpty())
        assertFalse(c.isEngaged)
    }

    @Test fun `engage prefers, enters observe mode, then listens only`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        assertTrue(latest.listening)
        assertEquals(ProbeStatus.ENTERING, latest.status)
        val port = FakePort()
        c.engage(port)
        runCurrent()
        assertEquals(listOf("prefer", "observe=true", "listenOnly=true"), port.calls)
        assertEquals(ProbePhase.LISTENING, latest.phase)
        assertTrue(latest.active)
        assertEquals(ProbeStatus.LISTENING, latest.status)
    }

    @Test fun `observe mode is retried every 100 ms until the system agrees`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort(acceptOn = 3)
        c.engage(port)
        runCurrent()
        assertEquals(ProbePhase.ENTERING, latest.phase)
        advanceTimeBy(101)
        runCurrent()
        assertEquals(2, port.observeRequests)
        assertEquals(ProbePhase.ENTERING, latest.phase)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(3, port.observeRequests)
        assertEquals(ProbePhase.LISTENING, latest.phase)
        assertEquals("listenOnly=true", port.calls.last())
    }

    @Test fun `ten refusals fail, leave in order and stop listening`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort(acceptOn = 0)
        c.engage(port)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(ReaderProbeController.ENTER_ATTEMPTS, port.observeRequests)
        assertEquals(leave, port.calls.takeLast(3))
        assertFalse(c.isEngaged)
        assertFalse(latest.listening)
        assertTrue(latest.failed)
        assertEquals(ProbeStatus.FAILED, latest.status)
        // 失败以后页面再调 engage 也不会再进
        c.engage(port)
        assertEquals(ReaderProbeController.ENTER_ATTEMPTS, port.observeRequests)
    }

    @Test fun `retry after a failure starts over`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        c.engage(FakePort(acceptOn = 0))
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(latest.failed)
        c.start()
        assertTrue(latest.listening)
        assertEquals(ProbeStatus.ENTERING, latest.status)
        val port = FakePort()
        c.engage(port)
        runCurrent()
        assertTrue(latest.active)
    }

    @Test fun `pausing while entering stops the retries and leaves`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort(acceptOn = 0)
        c.engage(port)
        advanceTimeBy(150)
        runCurrent()
        val requests = port.observeRequests
        c.release()
        assertEquals(leave, port.calls.takeLast(3))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(requests, port.observeRequests)
        // 暂停不是停止：还在监听，回到前台再进
        assertTrue(latest.listening)
        assertFalse(latest.failed)
        assertEquals(ProbeStatus.ENTERING, latest.status)
    }

    @Test fun `release leaves in order, once, and engage comes back`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        runCurrent()
        port.calls.clear()
        c.release()
        c.release()
        assertEquals(leave, port.calls)
        assertEquals(ProbePhase.ENTERING, latest.phase)
        c.engage(port)
        runCurrent()
        assertTrue(latest.active)
    }

    @Test fun `pausing and coming back never flips listening`() = runTest(UnconfinedTestDispatcher()) {
        // 开关触感按 listening 走：暂停再回来时它必须一直为真，否则用户没点也会振
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        runCurrent()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { c.state.collect { seen += it.listening } }
        runCurrent()
        c.release()
        runCurrent()
        assertFalse(latest.active)
        c.engage(port)
        runCurrent()
        assertTrue(latest.active)
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { it })
        // 回来时只设一次首选，中间不撤
        assertEquals(listOf("prefer", "observe=true", "listenOnly=true"), port.calls.takeLast(3))
    }

    @Test fun `engage twice only enters once`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        c.engage(port)
        runCurrent()
        assertEquals(listOf("prefer", "observe=true", "listenOnly=true"), port.calls)
    }

    @Test fun `stopping leaves right away and keeps the frames to look at`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        runCurrent()
        frames(reqa(0), reqb(76_000))
        port.calls.clear()
        c.toggle()
        assertEquals(leave, port.calls)
        assertFalse(latest.listening)
        assertEquals(ProbeStatus.STOPPED, latest.status)
        assertEquals(2, latest.summary.total)
        // 停下以后页面再调 engage 也不会进
        c.engage(port)
        assertEquals(leave, port.calls)
        // 再开始时清掉上次的帧
        c.toggle()
        assertFalse(latest.summary.hasFrames)
    }

    @Test fun `frames queued before a restart cannot enter the new observation`() = runTest {
        val c = controller()
        c.start()
        c.engage(FakePort())
        runCurrent()
        now = 42_000_000L
        hub.onFrames(listOf(reqa(100)), now)
        c.stop()
        now += 5_000_000L
        c.start()
        c.engage(FakePort())
        runCurrent()
        assertEquals(0, latest.summary.total)
        frames(reqb(200))
        assertEquals(1, latest.summary.total)
        assertEquals(listOf(PollFrame.TYPE_B), latest.summary.types)
        c.stop()
    }

    @Test fun `frames count only while engaged`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        frames(reqa(0))
        assertFalse(latest.summary.hasFrames)
        c.toggle()
        c.engage(FakePort())
        runCurrent()
        frames(reqa(0), reqb(76_000))
        frames(reqa(152_000))
        assertEquals(3, latest.summary.total)
        assertEquals(listOf('A', 'B'), latest.summary.types)
        assertEquals(120, latest.summary.gain)
        c.release()
        frames(reqb(228_000))
        assertEquals(3, latest.summary.total)
    }

    @Test fun `ticks turn a silent reader into no reader nearby`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        c.engage(FakePort())
        runCurrent()
        now = 1_000_000_000L
        frames(reqa(0), reqb(76_000))
        assertEquals(ProbeStatus.LISTENING, latest.status)
        now = 2_000_000_000L
        ticks.tryEmit(Unit)
        runCurrent()
        assertEquals(ProbeStatus.LISTENING, latest.status)
        now = 2_600_000_000L
        ticks.tryEmit(Unit)
        runCurrent()
        assertEquals(ProbeStatus.NO_READER, latest.status)
        // 读卡器回来了
        frames(reqa(5_000_000))
        assertEquals(ProbeStatus.LISTENING, latest.status)
    }

    @Test fun `nfc going away stops listening`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        runCurrent()
        port.calls.clear()
        c.onUnavailable()
        assertEquals(leave, port.calls)
        assertFalse(latest.listening)
        assertFalse(c.isEngaged)
        // 没在监听时什么也不做
        c.onUnavailable()
        assertEquals(leave, port.calls)
    }

    @Test fun `close leaves observe mode`() = runTest(UnconfinedTestDispatcher()) {
        val c = controller()
        c.toggle()
        val port = FakePort()
        c.engage(port)
        runCurrent()
        port.calls.clear()
        c.close()
        assertEquals(leave, port.calls)
        assertFalse(c.isEngaged)
    }

    @Test fun `the leave sequence turns observe mode off before giving up the preference`() {
        val port = FakePort()
        port.leaveObserve()
        assertEquals(leave, port.calls)
    }
}
