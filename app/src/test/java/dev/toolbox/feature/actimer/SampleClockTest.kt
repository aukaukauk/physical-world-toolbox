package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 采样序号轴：只认采样数，时间戳只用来发现「断了」「丢了」。 */
class SampleClockTest {

    private val rate = 48_000
    private val frame = 960
    private val frameNanos = 20_000_000L

    /**
     * 第 [k] 帧读完的时间：这一帧最后一个采样的时刻 × [clockScale]（采样时钟比系统时钟慢多少）加上读线程的随机延迟，
     * 并保证比上一帧晚。返回每一帧的 restartReason。
     */
    private fun run(
        frames: Int,
        clockScale: Double = 1.0,
        maxLatencyNanos: Long = 15_000_000L,
        drop: Set<Int> = emptySet(),
        seed: Int = 1,
    ): List<RestartReason?> {
        val clock = SampleClock()
        val random = Random(seed)
        var last = 0L
        val reasons = ArrayList<RestartReason?>()
        for (k in 0 until frames) {
            val end = ((k + 1) * frameNanos * clockScale).toLong()
            val ts = maxOf(last + 100_000L, 1_000_000_000L + end + random.nextLong(0, maxLatencyNanos + 1))
            last = ts
            if (k in drop) continue
            assertTrue(clock.advance(frame, rate, ts))
            reasons += clock.restartReason
        }
        return reasons
    }

    @Test
    fun `first frame starts the axis and continuous jittery frames never restart`() {
        val reasons = run(frames = 3_000)
        assertEquals(RestartReason.FIRST, reasons.first())
        assertTrue(reasons.drop(1).all { it == null })
    }

    @Test
    fun `positions count samples, not timestamps`() {
        val clock = SampleClock()
        clock.advance(frame, rate, 1_000_000_000L)
        clock.advance(frame, rate, 1_035_000_000L) // 读晚了 15 ms
        assertEquals(960L, clock.frameStart)
        clock.advance(frame, rate, 1_041_000_000L) // 追上
        assertEquals(1_920L, clock.frameStart)
        assertEquals(2_880L, clock.position)
        assertNull(clock.restartReason)
        assertEquals(0.06, clock.seconds(clock.position), 1e-12)
    }

    @Test
    fun `replayed or stale frames are skipped`() {
        val clock = SampleClock()
        assertTrue(clock.advance(frame, rate, 2_000_000_000L))
        assertFalse(clock.advance(frame, rate, 2_000_000_000L))
        assertFalse(clock.advance(frame, rate, 1_990_000_000L))
        assertFalse(clock.advance(0, rate, 2_100_000_000L))
        assertEquals(960L, clock.position)
    }

    @Test
    fun `a long gap or a new sample rate restarts`() {
        val clock = SampleClock()
        clock.advance(frame, rate, 1_000_000_000L)
        clock.advance(frame, rate, 1_020_000_000L)
        clock.advance(frame, rate, 1_520_000_000L)
        assertEquals(RestartReason.GAP, clock.restartReason)
        clock.advance(882, 44_100, 1_540_000_000L)
        assertEquals(RestartReason.RATE_CHANGED, clock.restartReason)
        assertEquals(44_100, clock.sampleRateHz)
    }

    @Test
    fun `a dropped frame is noticed within half a second, once`() {
        val reasons = run(frames = 400, drop = setOf(200))
        val lost = reasons.withIndex().filter { it.value == RestartReason.LOST_SAMPLES }
        assertEquals(1, lost.size)
        // 第 200 帧没送到：之后的第 199 个送到的帧起开始看，最多 25 帧（0.5 s）内发现
        assertTrue(lost.single().index in 200..230)
        assertTrue(reasons.drop(1).count { it != null } == 1)
    }

    @Test
    fun `a sample clock a few hundred ppm off the system clock is not taken for lost samples`() {
        // 10 分钟，采样时钟比系统时钟慢 500 ppm 或快 500 ppm
        assertTrue(run(frames = 30_000, clockScale = 1.0005).drop(1).all { it == null })
        assertTrue(run(frames = 30_000, clockScale = 0.9995).drop(1).all { it == null })
    }

    @Test
    fun `a reader stalled for a quarter second and catching up is not a loss`() {
        val clock = SampleClock()
        var reasons = 0
        for (k in 0 until 200) {
            val end = (k + 1) * frameNanos
            // 第 100–111 帧卡住，到第 112 帧的时刻一口气读出来
            val ts = if (k in 100..111) 1_000_000_000L + 112 * frameNanos + (k - 99) * 50_000L else 1_000_000_000L + end + 2_000_000L
            if (!clock.advance(frame, rate, ts)) continue
            if (k > 0 && clock.restartReason != null) reasons++
        }
        assertEquals(0, reasons)
    }
}
