package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** 数据源共享约定：多订阅者共享一次「注册」，没人订阅或不在前台时「注销」。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareWhileForegroundTest {

    /** 假的硬件：记录打开次数和当前是否打开。 */
    private class FakeHardware {
        var opens = 0
        var open = false
        val flow = flow {
            opens++
            open = true
            try {
                emit(1)
                awaitCancellation()
            } finally {
                open = false
            }
        }
    }

    private fun TestScope.shared(hw: FakeHardware, foreground: MutableStateFlow<Boolean>) =
        hw.flow.shareWhileForeground(foreground, backgroundScope)

    @Test
    fun `many subscribers share one registration`() = runTest(UnconfinedTestDispatcher()) {
        val hw = FakeHardware()
        val readings = shared(hw, MutableStateFlow(true))
        val a = launch { readings.collect {} }
        val b = launch { readings.collect {} }
        val c = launch { readings.collect {} }
        runCurrent()
        assertEquals(1, hw.opens)
        assertEquals(true, hw.open)
        a.cancelAndJoin(); b.cancelAndJoin()
        assertEquals(true, hw.open)
        c.cancelAndJoin()
        runCurrent()
        assertEquals(false, hw.open)
    }

    @Test
    fun `nothing opens without subscribers`() = runTest(UnconfinedTestDispatcher()) {
        val hw = FakeHardware()
        shared(hw, MutableStateFlow(true))
        advanceUntilIdle()
        assertEquals(0, hw.opens)
    }

    @Test
    fun `closes in background and reopens in foreground`() = runTest(UnconfinedTestDispatcher()) {
        val hw = FakeHardware()
        val foreground = MutableStateFlow(true)
        val readings = shared(hw, foreground)
        val job = launch { readings.collect {} }
        runCurrent()
        assertEquals(true, hw.open)

        foreground.value = false
        runCurrent()
        assertEquals(false, hw.open)

        foreground.value = true
        runCurrent()
        assertEquals(true, hw.open)
        assertEquals(2, hw.opens)
        job.cancelAndJoin()
    }

    @Test
    fun `never opens while in background`() = runTest(UnconfinedTestDispatcher()) {
        val hw = FakeHardware()
        val readings = shared(hw, MutableStateFlow(false))
        val job = launch { readings.collect {} }
        runCurrent()
        assertEquals(0, hw.opens)
        job.cancelAndJoin()
    }

    @Test
    fun `late subscriber gets the latest reading`() = runTest(UnconfinedTestDispatcher()) {
        val hw = FakeHardware()
        val readings = shared(hw, MutableStateFlow(true))
        val first = launch { readings.collect {} }
        runCurrent()
        assertEquals(listOf(1), readings.take(1).toList())
        first.cancelAndJoin()
    }
}
