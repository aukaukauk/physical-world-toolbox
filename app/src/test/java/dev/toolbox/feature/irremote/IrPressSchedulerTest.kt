package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrPressSchedulerTest {

    private val nec = IrCode(IrProtocol.NEC, 0x04, 0x08)
    private val samsung = IrCode(IrProtocol.SAMSUNG32, 0x07, 0xe6)
    private val sony = IrCode(IrProtocol.SONY12, 0x01, 0x12)

    private fun frames(code: IrCode) = PressFrames(
        first = IrEncoder.encode(code),
        repeat = IrEncoder.repeat(code),
        dedicatedRepeat = code.protocol.hasDedicatedRepeat(),
    )

    /** 模拟系统的 transmit：阻塞到这一段（含尾部静默）发完，记下开始时刻。 */
    private class FakeEmitter(private val scope: TestScope, private val blocking: Boolean = true) {
        val starts = mutableListOf<Long>()
        val patterns = mutableListOf<IrPattern>()
        suspend fun transmit(p: IrPattern) {
            starts += scope.testScheduler.currentTime
            patterns += p
            if (blocking) delay(p.totalMicros / 1000)
        }
    }

    /** 一次按下：[endAt] 时刻手指的状态变成 [endAs]（松手或被滚动取消）；[endAt] 为 null 时一直按着。 */
    private suspend fun TestScope.press(
        code: IrCode,
        endAt: Long?,
        emitter: FakeEmitter,
        endAs: PressPhase = PressPhase.RELEASED,
        transmit: suspend (IrPattern) -> Unit = emitter::transmit,
        maxHoldMillis: Long = MAX_HOLD_MILLIS,
    ): Int {
        val phase = MutableStateFlow(PressPhase.HELD)
        val ender = endAt?.let { at -> launch { delay(at - testScheduler.currentTime); phase.value = endAs } }
        val sent = runPress(
            frames = frames(code),
            phase = phase,
            nowMillis = { testScheduler.currentTime },
            transmit = transmit,
            maxHoldMillis = maxHoldMillis,
        )
        ender?.cancel()
        return sent
    }

    @Test
    fun `a tap sends exactly one frame for every protocol, right when the finger lifts`() = runTest {
        for (code in listOf(nec, samsung, sony, IrCode(IrProtocol.RC5, 1, 2), IrCode(IrProtocol.RC6_MODE0, 0, 0x0c))) {
            val emitter = FakeEmitter(this)
            val start = testScheduler.currentTime
            assertEquals(code.protocol.name, 1, press(code, endAt = start + 60, emitter = emitter))
            assertEquals(code.protocol.name, listOf(start + 60), emitter.starts)
        }
    }

    @Test
    fun `a tap lifted after the start delay still sends exactly one frame`() = runTest {
        for (code in listOf(nec, samsung, sony)) {
            val emitter = FakeEmitter(this)
            val start = testScheduler.currentTime
            assertEquals(code.protocol.name, 1, press(code, endAt = start + 180, emitter = emitter))
            assertEquals(code.protocol.name, listOf(start + PRESS_START_DELAY_MILLIS), emitter.starts)
        }
    }

    @Test
    fun `a scroll that starts on a key within the start delay sends nothing`() = runTest {
        for (code in listOf(nec, samsung, sony)) {
            val emitter = FakeEmitter(this)
            val start = testScheduler.currentTime
            val sent = press(code, endAt = start + PRESS_START_DELAY_MILLIS - 1, emitter = emitter, endAs = PressPhase.CANCELLED)
            assertEquals(code.protocol.name, 0, sent)
            assertTrue(code.protocol.name, emitter.starts.isEmpty())
            // 取消后立即结束，不再等
            assertEquals(start + PRESS_START_DELAY_MILLIS - 1, testScheduler.currentTime)
        }
    }

    @Test
    fun `a cancel after the hold started stops repeating like a release`() = runTest {
        val emitter = FakeEmitter(this)
        val sent = press(nec, endAt = 250, emitter = emitter, endAs = PressPhase.CANCELLED)
        assertEquals(listOf(100L, 210L), emitter.starts)
        assertEquals(2, sent)
    }

    @Test
    fun `a press already released when it starts sends at once`() = runTest {
        // 读屏的双击激活、「发送」按钮、排队时手指已经抬起
        val emitter = FakeEmitter(this)
        val sent = runPress(
            frames = frames(samsung),
            phase = MutableStateFlow(PressPhase.RELEASED),
            nowMillis = { testScheduler.currentTime },
            transmit = emitter::transmit,
        )
        assertEquals(1, sent)
        assertEquals(listOf(0L), emitter.starts)
    }

    @Test
    fun `a press already cancelled when it starts sends nothing`() = runTest {
        val emitter = FakeEmitter(this)
        val sent = runPress(
            frames = frames(nec),
            phase = MutableStateFlow(PressPhase.CANCELLED),
            nowMillis = { testScheduler.currentTime },
            transmit = emitter::transmit,
        )
        assertEquals(0, sent)
        assertTrue(emitter.starts.isEmpty())
    }

    @Test
    fun `holding NEC sends the short repeat code on the 110 ms grid after the start delay`() = runTest {
        val emitter = FakeEmitter(this)
        val sent = press(nec, endAt = 500, emitter = emitter)
        assertEquals(4, sent)
        assertEquals(listOf(100L, 210L, 320L, 430L), emitter.starts)
        assertEquals(IrEncoder.encode(nec), emitter.patterns.first())
        assertTrue(emitter.patterns.drop(1).all { it == IrEncoder.repeat(nec) })
        // 松手后最多等到下一帧的时刻就结束
        assertEquals(540L, testScheduler.currentTime)
    }

    @Test
    fun `full frame protocols wait for the hold delay before repeating`() = runTest {
        val emitter = FakeEmitter(this)
        val sent = press(samsung, endAt = 600, emitter = emitter)
        // 首帧在 100 ms；210、320 ms 的时刻在首帧后 300 ms 以内，跳过
        assertEquals(listOf(100L, 430L, 540L), emitter.starts)
        assertEquals(3, sent)
    }

    @Test
    fun `sony repeats its three-frame group on a 135 ms grid`() = runTest {
        val emitter = FakeEmitter(this)
        press(sony, endAt = 700, emitter = emitter)
        assertEquals(listOf(100L, 505L, 640L), emitter.starts)
    }

    @Test
    fun `a transmit that returns early is padded to the frame period`() = runTest {
        val emitter = FakeEmitter(this, blocking = false)
        press(nec, endAt = 250, emitter = emitter)
        assertEquals(listOf(100L, 210L), emitter.starts)
    }

    @Test
    fun `a slow transmit does not cause a burst of catch-up frames`() = runTest {
        val starts = mutableListOf<Long>()
        press(nec, endAt = 600, emitter = FakeEmitter(this), transmit = { starts += testScheduler.currentTime; delay(200) })
        assertEquals(listOf(100L, 300L, 500L), starts)
    }

    @Test
    fun `holding forever stops at the safety limit`() = runTest {
        val emitter = FakeEmitter(this)
        val sent = press(nec, endAt = null, emitter = emitter, maxHoldMillis = 1_000)
        assertEquals(9, sent)
        assertTrue(emitter.starts.last() < 1_000)
    }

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
