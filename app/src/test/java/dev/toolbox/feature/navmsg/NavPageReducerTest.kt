package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.gnss.GnssNavMessage
import dev.toolbox.core.source.gnss.GnssNavReading
import dev.toolbox.core.source.gnss.GnssRawStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** 直接喂事件给归约：节拍间隔的上限、重复送来的清空、开始以前的读数、不支持的状态、亮屏。 */
class NavPageReducerTest {

    private val wall = Instant.parse("2023-11-15T04:00:00Z").toEpochMilli()
    private val reducer = NavPageReducer { wall }

    private fun message(timestampNanos: Long, frame: LnavFrame = LnavFrame.clock(240, 1)) = NavEvent.Message(
        GnssNavReading(
            GnssRawStatus.RUNNING,
            GnssNavMessage(NavTypes.GPS_L1CA, 5, -1, 1, 1, frame.bytes()),
            timestampNanos,
        ),
    )

    private fun state() = reducer.state(gnssPresent = true)

    @Test
    fun `a long gap between ticks counts at most one step`() {
        reducer.handle(NavEvent.Started(0))
        reducer.handle(NavEvent.Tick(SECOND))
        assertEquals(1L, state().receivedSeconds)

        // 退到后台时订阅被停掉、没有「停止」事件，回来后的第一个节拍隔了一分钟
        reducer.handle(NavEvent.Tick(SECOND + 60 * SECOND))
        val received = state().receivedSeconds
        assertTrue("后台的时间不该算进去：$received", received <= 1 + NavPageReducer.MAX_STEP_NANOS / SECOND)

        reducer.handle(NavEvent.Tick(62 * SECOND))
        assertEquals(received + 1, state().receivedSeconds)
    }

    @Test
    fun `a clear replayed with the same generation is ignored`() {
        reducer.handle(NavEvent.Started(0))
        // 清空次数的初始值 0 会先送来一次，不能当成清空
        reducer.handle(NavEvent.Clear(0, 0))
        reducer.handle(NavEvent.Clear(1, SECOND))
        reducer.handle(message(2 * SECOND))
        assertEquals(1, state().data.total)

        // 重新订阅时同一次清空又送来一遍
        reducer.handle(NavEvent.Clear(1, 3 * SECOND))
        assertEquals(1, state().data.total)

        reducer.handle(NavEvent.Clear(2, 4 * SECOND))
        assertEquals(0, state().data.total)
    }

    @Test
    fun `messages from before the start are dropped`() {
        reducer.handle(NavEvent.Started(10 * SECOND))
        reducer.handle(message(5 * SECOND))
        assertEquals(0, state().data.total)

        reducer.handle(message(11 * SECOND))
        assertEquals(1, state().data.total)
    }

    @Test
    fun `messages arriving while stopped are dropped`() {
        reducer.handle(message(SECOND))
        assertEquals(0, state().data.total)

        reducer.handle(NavEvent.Started(2 * SECOND))
        reducer.handle(NavEvent.Stopped(3 * SECOND))
        reducer.handle(message(4 * SECOND))
        assertEquals(0, state().data.total)
        assertFalse(state().receiving)
    }

    @Test
    fun `a message after not supported clears the flag`() {
        reducer.handle(NavEvent.Started(0))
        reducer.handle(NavEvent.Message(GnssNavReading(GnssRawStatus.NOT_SUPPORTED, null, SECOND)))
        assertTrue(state().unsupported)
        assertTrue(state().showUnsupported)

        reducer.handle(message(2 * SECOND))
        assertFalse(state().unsupported)
        assertFalse(state().showUnsupported)
        assertEquals(1, state().data.total)
    }

    @Test
    fun `the screen stays on only while receiving something that can arrive`() {
        assertFalse(state().keepScreenOn)

        reducer.handle(NavEvent.Started(0))
        assertTrue(state().keepScreenOn)

        // 本机不支持：等多久也不会来，不保持亮屏
        reducer.handle(NavEvent.Message(GnssNavReading(GnssRawStatus.NOT_SUPPORTED, null, SECOND)))
        assertTrue(state().receiving)
        assertFalse(state().keepScreenOn)

        reducer.handle(message(2 * SECOND))
        assertTrue(state().keepScreenOn)

        reducer.handle(NavEvent.Stopped(3 * SECOND))
        assertFalse(state().keepScreenOn)
    }

    private companion object {
        const val SECOND = 1_000_000_000L
    }
}
