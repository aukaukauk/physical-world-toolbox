package dev.toolbox.feature.integrity

import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.Satellite
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「信号环境」卡的状态流：打开、离开、「重新记录正常值」各换不换监视器，重放的旧读数丢不丢。 */
@OptIn(ExperimentalCoroutinesApi::class)
class IntegrityStatesTest {

    private val s = 1_000_000_000L
    private val start = 1_000 * s

    private fun at(i: Int): Long = start + i * s

    private val sky: List<Satellite> =
        listOf(42f, 42f, 42f, 42f, 42f, 30f, 25f, 20f).mapIndexed { i, c -> Satellite(Constellation.GPS, i + 1, c, 45f, 30f * i, true, null, 1) }

    private fun raw(t: Long) = IntegrityEvent.Raw(
        GnssMeasurementSnapshot(
            status = GnssRawStatus.RUNNING,
            observations = emptyList(),
            agc = listOf(GnssAgc(1, 1_575.42e6, -2.0)),
            timestampNanos = t,
            clock = null,
        ),
    )

    private fun status(t: Long) = IntegrityEvent.Status(GnssSnapshot(sky, t))

    /** 一个像共享数据源那样重放最近一条的事件流，和它的时钟。 */
    private class Source {
        val events = MutableSharedFlow<IntegrityEvent>(replay = 1)
        var nowNanos = 0L
        var subscriptions = 0
    }

    private suspend fun Source.second(t: Long) {
        nowNanos = t
        events.emit(raw(t))
        events.emit(status(t))
    }

    @Test
    fun resetStartsOverWithoutFlashingNoData() = runTest {
        val active = MutableStateFlow(true)
        val reset = MutableStateFlow(0)
        val source = Source().apply { nowNanos = start }
        val states = mutableListOf<IntegrityUiState>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            integrityStates(active, reset, rawSupported = true, nanos = { source.nowNanos }, wallMillis = { 0L }) {
                source.subscriptions++
                source.events
            }.toList(states)
        }
        // 刚打开：还没有卫星数据
        assertEquals(IntegrityLevel.UNKNOWN, states.last().level)
        for (i in 0 until 60) source.second(at(i))
        assertEquals(IntegrityLevel.NORMAL, states.last().level)
        assertTrue(states.last().canReset)

        // 点「重新记录正常值」：换一个监视器，重放的第 59 秒那条早于新的开始时刻，丢掉
        val before = states.size
        source.nowNanos = at(59) + s / 2
        reset.value = 1
        val afterReset = states.drop(before)
        assertTrue(afterReset.isNotEmpty())
        afterReset.forEach {
            assertEquals(IntegrityLevel.LEARNING, it.level)
            assertEquals(IntegrityMath.LEARN_SECONDS, it.learningSecondsLeft)
        }
        assertEquals(2, source.subscriptions)

        // 新读数从头记
        source.second(at(60))
        assertEquals(IntegrityLevel.LEARNING, states.last().level)
        assertEquals(IntegrityMath.LEARN_SECONDS - 1, states.last().learningSecondsLeft)
        job.cancel()
    }

    @Test
    fun leavingAndComingBackStartsFromNoData() = runTest {
        val active = MutableStateFlow(true)
        val reset = MutableStateFlow(3)
        val source = Source().apply { nowNanos = start }
        val states = mutableListOf<IntegrityUiState>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            integrityStates(active, reset, rawSupported = false, nanos = { source.nowNanos }, wallMillis = { 0L }) {
                source.events
            }.toList(states)
        }
        for (i in 0 until 5) source.second(at(i))
        assertEquals(IntegrityLevel.LEARNING, states.last().level)

        active.value = false
        assertEquals(IntegrityUiState(), states.last())
        // 回来不是重置：先说还没有卫星数据，等新的卫星状态
        source.nowNanos = at(10)
        active.value = true
        assertEquals(IntegrityLevel.UNKNOWN, states.last().level)
        // 没有原始观测量数据源时一开始就是「不报告增益」
        assertFalse(states.last().agcAvailable)
        source.second(at(11))
        assertEquals(IntegrityLevel.LEARNING, states.last().level)
        assertEquals(IntegrityMath.LEARN_SECONDS - 1, states.last().learningSecondsLeft)
        job.cancel()
    }
}
