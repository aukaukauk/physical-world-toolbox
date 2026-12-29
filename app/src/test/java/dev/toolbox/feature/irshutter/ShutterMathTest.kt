package dev.toolbox.feature.irshutter

import dev.toolbox.feature.irremote.SendBlock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShutterMathTest {

    private val canon = ShutterCodes.pattern(CameraBrand.CANON, ShutterCommand.SHUTTER)
    private val sony = ShutterCodes.pattern(CameraBrand.SONY, ShutterCommand.SHUTTER)

    // ── planShutter ──

    @Test
    fun `a carrier inside the range is sent as is`() {
        val (plan, block) = planShutter(canon, hasEmitter = true, ranges = listOf(30_000..57_000))
        assertNull(block)
        assertEquals(canon, plan!!.pattern)
        assertNull(plan.snappedFromHz)
        assertFalse(plan.degraded)
    }

    @Test
    fun `a carrier within 2 percent of a published point moves there without degrading`() {
        val (plan, block) = planShutter(canon, hasEmitter = true, ranges = listOf(33_000..33_000))
        assertNull(block)
        assertEquals(33_000, plan!!.pattern.carrierHz)
        assertEquals(32_700, plan.snappedFromHz)
        assertFalse(plan.degraded)
        assertTrue(plan.pattern.timingsMicros.contentEquals(canon.timingsMicros))
    }

    @Test
    fun `canon falls back to the nearest point within 20 percent and is marked degraded`() {
        val ranges = listOf(36_000..36_000, 38_000..38_000, 40_000..40_000)
        val (plan, block) = planShutter(canon, hasEmitter = true, ranges = ranges)
        assertNull(block)
        assertEquals(36_000, plan!!.pattern.carrierHz)
        assertEquals(32_700, plan.snappedFromHz)
        assertTrue(plan.degraded)
        assertTrue(plan.pattern.timingsMicros.contentEquals(canon.timingsMicros))
    }

    @Test
    fun `canon cannot go out when the nearest point is more than 20 percent away`() {
        val (plan, block) = planShutter(canon, hasEmitter = true, ranges = listOf(40_000..40_000))
        assertNull(plan)
        assertEquals(SendBlock.CarrierOutOfRange(32_700), block)
    }

    @Test
    fun `sony at 40 kHz degrades to a lone 38 kHz point`() {
        val (plan, block) = planShutter(sony, hasEmitter = true, ranges = listOf(38_000..38_000))
        assertNull(block)
        assertEquals(38_000, plan!!.pattern.carrierHz)
        assertEquals(40_000, plan.snappedFromHz)
        assertTrue(plan.degraded)
    }

    @Test
    fun `no emitter and no published ranges block sending`() {
        assertEquals(null to SendBlock.NoEmitter, planShutter(canon, hasEmitter = false, ranges = listOf(30_000..57_000)))
        assertEquals(null to SendBlock.NoRanges, planShutter(canon, hasEmitter = true, ranges = emptyList()))
    }

    // ── 档位 ──

    @Test
    fun `ladders go up and the defaults are on them`() {
        assertTrue(INTERVAL_LADDER_SECONDS.zipWithNext().all { (a, b) -> a < b })
        assertEquals(1, INTERVAL_LADDER_SECONDS.first())
        assertEquals(600, INTERVAL_LADDER_SECONDS.last())
        val counts = SHOTS_LADDER.filterNotNull()
        assertTrue(counts.zipWithNext().all { (a, b) -> a < b })
        assertNull(SHOTS_LADDER.last())
        assertEquals(SHOTS_LADDER.size - 1, counts.size)
        assertTrue(counts.all { it < MAX_SHOTS })
        assertEquals(5, INTERVAL_LADDER_SECONDS[DEFAULT_INTERVAL_INDEX])
        assertEquals(30, SHOTS_LADDER[DEFAULT_SHOTS_INDEX])
    }

    @Test
    fun `the ring goes from empty right after a shot to full at the next one`() {
        assertEquals(0f, intervalProgress(5_000f, 5_000), 0f)
        assertEquals(0.4f, intervalProgress(3_000f, 5_000), 1e-6f)
        assertEquals(1f, intervalProgress(0f, 5_000), 0f)
        assertEquals(0f, intervalProgress(5_200f, 5_000), 0f)
        assertEquals(1f, intervalProgress(-20f, 5_000), 0f)
    }

    @Test
    fun `a ring that takes seconds is drawn every frame, one that takes minutes only when it has moved`() {
        val length = 1_940f
        assertEquals(0, ringStepMillis(5_000, length))
        // 一分钟一圈：7 毫秒多就挪四分之一个像素，每一帧都有得画
        assertEquals(0, ringStepMillis(60_000, length))
        assertEquals(38, ringStepMillis(300_000, length))
        assertEquals(77, ringStepMillis(600_000, length))
        // 等一次挪得不超过四分之一个像素
        for (seconds in INTERVAL_LADDER_SECONDS) {
            val moved = ringStepMillis(seconds * 1000L, length) * length / (seconds * 1000f)
            assertTrue("$seconds s", moved <= 0.25f)
        }
        assertEquals(0, ringStepMillis(600_000, 0f))
    }

    // ── runIntervals ──

    /** 假的快门：记下每次开拍的时刻，耗时 [cost] 毫秒（按第几次给）。 */
    private class FakeShooter(private val scope: TestScope, private val cost: (index: Int) -> Long = { 135 }) {
        val starts = mutableListOf<Long>()
        suspend fun shoot() {
            val index = starts.size
            starts += scope.testScheduler.currentTime
            delay(cost(index))
        }
    }

    @Test
    fun `shots land on a fixed grid and the count is reported`() = runTest {
        val shooter = FakeShooter(this)
        val reported = mutableListOf<Int>()
        val taken = runIntervals(
            intervalMillis = 5_000, shots = 3, nowMillis = { testScheduler.currentTime },
            shoot = shooter::shoot, onShot = { reported += it }, onTick = {},
        )
        assertEquals(3, taken)
        assertEquals(listOf(0L, 5_000L, 10_000L), shooter.starts)
        assertEquals(listOf(1, 2, 3), reported)
    }

    @Test
    fun `an unlimited run stops shooting once cancelled`() = runTest {
        val shooter = FakeShooter(this)
        val job = launch {
            runIntervals(
                intervalMillis = 5_000, shots = null, nowMillis = { testScheduler.currentTime },
                shoot = shooter::shoot, onShot = {}, onTick = {},
            )
        }
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(listOf(0L, 5_000L, 10_000L), shooter.starts)
        job.cancel()
        advanceTimeBy(30_000)
        assertEquals(3, shooter.starts.size)
    }

    @Test
    fun `when shooting takes longer than the interval the next shot follows right away`() = runTest {
        val shooter = FakeShooter(this) { 7_000 }
        runIntervals(
            intervalMillis = 5_000, shots = 3, nowMillis = { testScheduler.currentTime },
            shoot = shooter::shoot, onShot = {}, onTick = {},
        )
        assertEquals(listOf(0L, 7_000L, 14_000L), shooter.starts)
    }

    @Test
    fun `a single stall is not made up with back to back shots`() = runTest {
        val shooter = FakeShooter(this) { if (it == 0) 12_000 else 135 }
        runIntervals(
            intervalMillis = 5_000, shots = 4, nowMillis = { testScheduler.currentTime },
            shoot = shooter::shoot, onShot = {}, onTick = {},
        )
        assertEquals(listOf(0L, 12_000L, 17_000L, 22_000L), shooter.starts)
    }

    @Test
    fun `a failing shot ends the run with its exception`() = runTest {
        var calls = 0
        var reported = 0
        try {
            runIntervals(
                intervalMillis = 1_000, shots = 5, nowMillis = { testScheduler.currentTime },
                shoot = {
                    calls++
                    check(calls < 2) { "busy" }
                },
                onShot = { reported = it },
                onTick = {},
            )
            fail("应当抛出异常")
        } catch (e: IllegalStateException) {
            assertEquals("busy", e.message)
        }
        assertEquals(2, calls)
        assertEquals(1, reported)
    }

    @Test
    fun `each wait ticks every whole second and ends at zero`() = runTest {
        val events = mutableListOf<String>()
        val shooter = FakeShooter(this)
        runIntervals(
            intervalMillis = 5_000, shots = 3, nowMillis = { testScheduler.currentTime },
            shoot = shooter::shoot,
            onShot = { events += "shot$it" },
            onTick = { events += it.toString() },
        )
        assertEquals(
            listOf(
                "shot1", "4865", "4000", "3000", "2000", "1000", "0",
                "shot2", "4865", "4000", "3000", "2000", "1000", "0",
                "shot3",
            ),
            events,
        )
    }
}
