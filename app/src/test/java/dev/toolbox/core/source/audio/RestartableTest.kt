package dev.toolbox.core.source.audio

import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 麦克风「打不开 / 中途断了 → 重试」的状态机：上游一次会话提前结束时，
 * 共享流不能卡死，已有的订阅者不退出页面，点重试就能收到新数据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RestartableTest {

    /** 假的麦克风：每次会话按脚本决定是打不开、发几帧后断掉，还是一直正常。 */
    private class FakeMic(private val script: List<Behaviour>) {
        enum class Behaviour { FAIL_TO_OPEN, BREAK_AFTER_ONE, RUN }

        val status = MutableStateFlow<MicStatus>(MicStatus.Idle)
        val attempts = MutableStateFlow(0)
        var sessions = 0
        var open = false

        fun retry() {
            if (status.value is MicStatus.Failed) attempts.update { it + 1 }
        }

        fun session() = flow {
            val behaviour = script.getOrElse(sessions) { Behaviour.RUN }
            val n = ++sessions
            status.value = MicStatus.Opening
            when (behaviour) {
                Behaviour.FAIL_TO_OPEN -> {
                    status.value = MicStatus.Failed(MicFailure.OPEN_FAILED)
                    return@flow
                }
                Behaviour.BREAK_AFTER_ONE -> {
                    status.value = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")
                    emit(n * 100)
                    status.value = MicStatus.Failed(MicFailure.STREAM_ERROR)
                    return@flow
                }
                Behaviour.RUN -> {
                    open = true
                    status.value = MicStatus.Running(MicAudioSource.VOICE_RECOGNITION, 48_000, "语音识别")
                    try {
                        emit(n * 100)
                        awaitCancellation()
                    } finally {
                        open = false
                        status.update { if (it is MicStatus.Failed) it else MicStatus.Idle }
                    }
                }
            }
        }
    }

    @Test
    fun `failing to open reports the reason and retry recovers without resubscribing`() =
        runTest(UnconfinedTestDispatcher()) {
            val mic = FakeMic(listOf(FakeMic.Behaviour.FAIL_TO_OPEN))
            val readings = restartable(mic.attempts) { mic.session() }
                .shareWhileForeground(MutableStateFlow(true), backgroundScope)
            val received = mutableListOf<Int>()
            val job = launch { readings.collect { received += it } }
            runCurrent()
            assertEquals(MicStatus.Failed(MicFailure.OPEN_FAILED), mic.status.value)
            assertEquals(emptyList<Int>(), received)

            mic.retry()
            runCurrent()
            assertEquals(2, mic.sessions)
            assertEquals(listOf(200), received)
            assertEquals(true, mic.status.value is MicStatus.Running)
            job.cancelAndJoin()
            runCurrent()
            // 没人订阅了：关闭，回到 Idle
            assertEquals(false, mic.open)
            assertEquals(MicStatus.Idle, mic.status.value)
        }

    @Test
    fun `a stream that breaks midway stays failed until retry`() = runTest(UnconfinedTestDispatcher()) {
        val mic = FakeMic(listOf(FakeMic.Behaviour.BREAK_AFTER_ONE))
        val readings = restartable(mic.attempts) { mic.session() }
            .shareWhileForeground(MutableStateFlow(true), backgroundScope)
        val received = mutableListOf<Int>()
        val job = launch { readings.collect { received += it } }
        runCurrent()
        assertEquals(listOf(100), received)
        assertEquals(MicStatus.Failed(MicFailure.STREAM_ERROR), mic.status.value)
        // 不会自己悄悄重开
        assertEquals(1, mic.sessions)

        mic.retry()
        runCurrent()
        assertEquals(listOf(100, 200), received)
        job.cancelAndJoin()
    }

    @Test
    fun `retry does nothing while running`() = runTest(UnconfinedTestDispatcher()) {
        val mic = FakeMic(emptyList())
        val readings = restartable(mic.attempts) { mic.session() }
            .shareWhileForeground(MutableStateFlow(true), backgroundScope)
        val job = launch { readings.collect {} }
        runCurrent()
        mic.retry()
        runCurrent()
        assertEquals(1, mic.sessions)
        job.cancelAndJoin()
    }

    @Test
    fun `going to the background closes the session and coming back reopens it`() =
        runTest(UnconfinedTestDispatcher()) {
            val mic = FakeMic(emptyList())
            val foreground = MutableStateFlow(true)
            val readings = restartable(mic.attempts) { mic.session() }
                .shareWhileForeground(foreground, backgroundScope)
            val job = launch { readings.collect {} }
            runCurrent()
            assertEquals(true, mic.open)
            foreground.value = false
            runCurrent()
            assertEquals(false, mic.open)
            foreground.value = true
            runCurrent()
            assertEquals(true, mic.open)
            assertEquals(2, mic.sessions)
            job.cancelAndJoin()
        }
}
