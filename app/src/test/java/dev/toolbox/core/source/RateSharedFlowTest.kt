package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每个订阅者各要一个采样间隔，硬件按最快的注册（[RateSharedFlow]）。不碰 Android：硬件是假的。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RateSharedFlowTest {

    /** 假硬件：记下每次按什么间隔打开、关闭；打开后发一条读数（就是间隔本身），然后一直开着。 */
    private class FakeHardware {
        val log = mutableListOf<String>()

        fun open(period: Int): Flow<Int> = flow {
            log += "open $period"
            try {
                emit(period)
                awaitCancellation()
            } finally {
                log += "close $period"
            }
        }
    }

    private class Setup(val hardware: FakeHardware, val foreground: MutableStateFlow<Boolean>, val shared: RateSharedFlow<Int>) {
        var stops = 0
    }

    private fun TestScope.setup(): Setup {
        val hardware = FakeHardware()
        val foreground = MutableStateFlow(true)
        lateinit var s: Setup
        val shared = RateSharedFlow(foreground, backgroundScope, onStop = { s.stops++ }) { hardware.open(it) }
        s = Setup(hardware, foreground, shared)
        return s
    }

    @Test
    fun `the hardware runs at the fastest rate anyone asked for`() = runTest {
        val s = setup()
        val slow = mutableListOf<Int>()
        val slowJob = backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { slow += it } }
        runCurrent()
        assertEquals(listOf("open 66667"), s.hardware.log)

        // 详情页打开：换成 60 Hz。先关旧的、再开新的；列表页的订阅不中断，接着收到快的读数
        val fastJob = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        assertEquals(listOf("open 66667", "close 66667", "open 16667"), s.hardware.log)
        assertEquals(listOf(66_667, 16_667), slow)
        assertTrue(slowJob.isActive)

        // 详情页关了：回到列表页的间隔，硬件没停过
        fastJob.cancel()
        runCurrent()
        assertEquals(listOf("open 66667", "close 66667", "open 16667", "close 16667", "open 66667"), s.hardware.log)
        assertEquals(0, s.stops)

        // 都走了：关掉，回调一次
        slowJob.cancel()
        runCurrent()
        assertEquals("close 66667", s.hardware.log.last())
        assertEquals(1, s.stops)
    }

    @Test
    fun `subscribers at the same or a slower rate do not re-register`() = runTest {
        val s = setup()
        val a = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        val b = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        val c = backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        a.cancel()
        runCurrent()
        // b 还在，最快的要求没变
        assertEquals(listOf("open 16667"), s.hardware.log)
        b.cancel()
        runCurrent()
        assertEquals(listOf("open 16667", "close 16667", "open 66667"), s.hardware.log)
        c.cancel()
        runCurrent()
        assertEquals("close 66667", s.hardware.log.last())
    }

    @Test
    fun `the background closes the hardware and the foreground reopens it at the fastest rate`() = runTest {
        val s = setup()
        backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        s.foreground.value = false
        runCurrent()
        assertEquals("close 16667", s.hardware.log.last())
        assertEquals(1, s.stops)
        s.foreground.value = true
        runCurrent()
        assertEquals(
            listOf("open 66667", "close 66667", "open 16667", "close 16667", "open 16667"),
            s.hardware.log,
        )
    }
}
