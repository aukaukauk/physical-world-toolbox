package dev.toolbox.feature.irremote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SerialQueueTest {

    @Test
    fun `queue runs jobs one at a time in order`() = runTest {
        val log = mutableListOf<String>()
        val queue = SerialQueue<Int>(this) { n ->
            log += "start $n @${testScheduler.currentTime}"
            delay(100)
            log += "end $n"
        }
        assertTrue(queue.offer(1))
        assertTrue(queue.offer(2))
        assertTrue(queue.offer(3))
        advanceUntilIdle()
        assertEquals(listOf("start 1 @0", "end 1", "start 2 @100", "end 2", "start 3 @200", "end 3"), log)
        queue.cancelAll()
    }

    @Test
    fun `queue drops requests when full`() = runTest {
        val done = mutableListOf<Int>()
        val queue = SerialQueue<Int>(this, capacity = 2) { n -> delay(100); done += n }
        val accepted = (1..6).map { queue.offer(it) }
        advanceUntilIdle()
        // 第一个马上被取走，后面两个排队，再多就丢
        assertEquals(accepted.count { it }, done.size)
        assertTrue(done.size in 2..3)
        assertEquals(done.sorted(), done)
        queue.cancelAll()
    }

    @Test
    fun `cancel all stops the running job, drops pending ones and keeps working`() = runTest {
        val done = mutableListOf<Int>()
        val queue = SerialQueue<Int>(this) { n -> delay(100); done += n }
        queue.offer(1)
        queue.offer(2)
        launch {
            delay(50)
            queue.cancelAll()
            queue.offer(3)
        }
        advanceUntilIdle()
        assertEquals(listOf(3), done)
        queue.cancelAll()
    }
}
