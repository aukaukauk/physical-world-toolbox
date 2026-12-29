package dev.toolbox.feature.metronome

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

class MetronomeTest {

    private val rate = 48_000

    // ── 节拍表：采样位置 ──

    @Test
    fun `beat frames are exact multiples of the beat length`() {
        val s = BeatSchedule.start(120.0, Meter.FOUR_FOUR, rate)
        for (k in 0L..1_000L) assertEquals(k * 24_000, s.frameOf(k))
    }

    @Test
    fun `fractional beat lengths do not drift`() {
        // 97 BPM：每拍 29 690.72… 帧，逐拍取整，第一万拍仍然在理论位置 ±0.5 帧内
        val s = BeatSchedule.start(97.0, Meter.FOUR_FOUR, rate)
        val exact = 60.0 * rate / 97.0
        for (k in listOf(1L, 7L, 100L, 10_000L, 100_000L)) {
            assertTrue("拍 $k", abs(s.frameOf(k) - k * exact) <= 0.5)
        }
        // 相邻两拍的间隔只差一帧（取整），不会越积越多
        val gaps = (1L..1_000L).map { s.frameOf(it) - s.frameOf(it - 1) }.toSet()
        assertTrue(gaps.all { it == 29_690L || it == 29_691L })
    }

    @Test
    fun `beatAt is the inverse of frameOf`() {
        val s = BeatSchedule.start(97.0, Meter.THREE_FOUR, rate)
        assertEquals(-1L, s.beatAt(-1))
        for (k in 0L..300L) {
            assertEquals(k, s.beatAt(s.frameOf(k)))
            assertEquals(k, s.beatAt(s.frameOf(k + 1) - 1))
        }
    }

    @Test
    fun `next beat frame is the first one after the given frame`() {
        val s = BeatSchedule.start(97.0, Meter.THREE_FOUR, rate)
        assertEquals(0L, s.nextBeatFrame(-1))
        for (k in 0L..300L) {
            assertEquals(s.frameOf(k + 1), s.nextBeatFrame(s.frameOf(k)))
            assertEquals(s.frameOf(k + 1), s.nextBeatFrame(s.frameOf(k + 1) - 1))
        }
    }

    @Test
    fun `tempo change applies from the given beat and keeps earlier beats`() {
        val s = BeatSchedule.start(120.0, Meter.FOUR_FOUR, rate).withChange(atBeat = 4, sampleRate = rate, bpm = 60.0)
        for (k in 0L..4L) assertEquals(k * 24_000, s.frameOf(k))
        assertEquals(96_000L + 48_000, s.frameOf(5))
        assertEquals(96_000L + 10 * 48_000, s.frameOf(14))
        assertEquals(3L, s.beatAt(95_999))
        assertEquals(4L, s.beatAt(96_000))
        assertEquals(4L, s.beatAt(143_999))
        // 小节照常数
        assertEquals(0, s.beatInBar(4))
        assertEquals(Accent.STRONG, s.accentOf(8))
    }

    @Test
    fun `meter change restarts the bar on that beat`() {
        val s = BeatSchedule.start(120.0, Meter.FOUR_FOUR, rate).withChange(atBeat = 6, sampleRate = rate, meter = Meter.THREE_FOUR)
        assertEquals(1, s.beatInBar(5))
        assertEquals(Meter.FOUR_FOUR, s.meterOf(5))
        assertEquals(0, s.beatInBar(6))
        assertEquals(Accent.STRONG, s.accentOf(6))
        assertEquals(Meter.THREE_FOUR, s.meterOf(6))
        assertEquals(0, s.beatInBar(9))
        // 速度不变
        assertEquals(6L * 24_000, s.frameOf(6))
        assertEquals(10L * 24_000, s.frameOf(10))
    }

    @Test
    fun `six eight has a medium accent on the fourth beat`() {
        val accents = (0 until 6).map { MetronomeMath.accent(it, Meter.SIX_EIGHT) }
        assertEquals(
            listOf(Accent.STRONG, Accent.NORMAL, Accent.NORMAL, Accent.MEDIUM, Accent.NORMAL, Accent.NORMAL),
            accents,
        )
        assertEquals(Accent.NORMAL, MetronomeMath.accent(3, Meter.FOUR_FOUR))
    }

    // ── 时钟：从下一拍起生效 ──

    @Test
    fun `clock applies a requested tempo at the next beat`() {
        val clock = MetronomeClock(rate, 120, Meter.FOUR_FOUR)
        clock.advance(30_000) // 第 1 拍（24 000）已经开始
        clock.requestBpm(60)
        clock.advance(30_000)
        val s = clock.schedule
        assertEquals(24_000L, s.frameOf(1))
        assertEquals(48_000L, s.frameOf(2))
        assertEquals(48_000L + 48_000, s.frameOf(3))
    }

    @Test
    fun `clock change requested exactly on a beat starts there`() {
        val clock = MetronomeClock(rate, 120, Meter.FOUR_FOUR)
        clock.requestMeter(Meter.TWO_FOUR)
        // 下一个缓冲正好从第 2 拍开始：这一拍还没排，从它起换
        clock.advance(48_000)
        val s = clock.schedule
        assertEquals(Meter.FOUR_FOUR, s.meterOf(1))
        assertEquals(Meter.TWO_FOUR, s.meterOf(2))
        assertEquals(0, s.beatInBar(2))
        assertEquals(0, s.beatInBar(4))
    }

    @Test
    fun `a change does not move the beat being waited for`() {
        // 指示灯睡到下一拍前才醒：睡着的时候改速度、改拍号，正在等的那一拍不能提前
        for (written in listOf(24_000L, 30_000L, 47_999L, 48_000L, 49_000L, 60_000L)) {
            val clock = MetronomeClock(rate, 120, Meter.FOUR_FOUR)
            // 放出来的比写进去的晚一点
            val heard = written - 2_000
            val waiting = clock.schedule.nextBeatFrame(heard)
            clock.requestBpm(260)
            clock.requestMeter(Meter.TWO_FOUR)
            clock.advance(written)
            assertEquals("写到 $written", waiting, clock.schedule.nextBeatFrame(heard))
        }
    }

    // ── 生成器：「嗒」在拍子的那一帧 ──

    private fun render(gen: MetronomeGenerator, frames: Int, block: Int = 192): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            gen.render(buf, n, done.toLong())
            buf.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    @Test
    fun `clicks start exactly on the scheduled frames`() {
        val clock = MetronomeClock(rate, 97, Meter.THREE_FOUR)
        val gen = MetronomeGenerator(rate, clock)
        val x = render(gen, 6 * rate)
        val strong = MetronomeMath.click(MetronomeGenerator.STRONG_HZ, 0.9, rate)
        val normal = MetronomeMath.click(MetronomeGenerator.NORMAL_HZ, 0.7, rate)
        val s = clock.schedule
        var k = 0L
        while (s.frameOf(k) + strong.size <= x.size) {
            val f = s.frameOf(k).toInt()
            val expected = if (k % 3 == 0L) strong else normal
            assertArrayEquals("拍 $k", expected, x.copyOfRange(f, f + expected.size), 0f)
            // 拍子之前是静音
            if (f > 0) assertEquals(0f, x[f - 1], 0f)
            k++
        }
        assertTrue(k >= 9)
    }

    @Test
    fun `tempo change in the middle of a buffer lands on the next beat`() {
        val clock = MetronomeClock(rate, 120, Meter.FOUR_FOUR)
        val gen = MetronomeGenerator(rate, clock)
        val first = FloatArray(30_000)
        gen.render(first, first.size, 0)
        clock.requestBpm(150)
        val second = FloatArray(60_000)
        gen.render(second, second.size, 30_000)
        val x = first + second
        // 第 2 拍还在 48 000，第 3 拍按 150 BPM（19 200 帧）接上
        assertTrue(abs(x[48_001]) > 0f)
        assertEquals(0f, x[47_999], 0f)
        val third = 48_000 + 19_200
        assertTrue(abs(x[third + 1]) > 0f)
        assertEquals(0f, x[third - 1], 0f)
        // 旧速度下的第 3 拍（72 000）处没有声音
        assertEquals(0f, x[72_001], 0f)
    }

    @Test
    fun `muted generator outputs silence`() {
        val gen = MetronomeGenerator(rate, MetronomeClock(rate, 120, Meter.FOUR_FOUR)).apply { sound = false }
        assertTrue(render(gen, rate).all { it == 0f })
    }

    @Test
    fun `click starts and ends at zero`() {
        val c = MetronomeMath.click(1_760.0, 0.9, rate)
        assertEquals((MetronomeMath.CLICK_SECONDS * rate).toInt(), c.size)
        assertEquals(0f, c.first(), 0f)
        assertEquals(0f, c.last(), 1e-6f)
        assertTrue(c.all { abs(it) <= 0.9f })
    }

    // ── 时基 ──

    @Test
    fun `virtual timebase round-trips frames and nanos`() {
        val tb = VirtualTimebase(anchorNanos = 5_000_000_000L, sampleRate = rate)
        assertEquals(5_000_000_000L, tb.nanosOf(0))
        assertEquals(5_500_000_000L, tb.nanosOf(24_000))
        assertEquals(24_000L, tb.frameAt(5_500_000_000L))
        assertEquals(-48L, tb.frameAt(4_999_000_000L))
    }

    // ── 点按测速 ──

    @Test
    fun `tap tempo uses the median interval`() {
        val tap = TapTempo()
        assertNull(tap.tap(0))
        assertEquals(120, tap.tap(500_000_000))
        assertEquals(120, tap.tap(1_000_000_000))
        // 有一次点晚了：中位数不受影响
        assertEquals(120, tap.tap(1_600_000_000))
        assertEquals(120, tap.tap(2_100_000_000))
        assertEquals(5, tap.count)
    }

    @Test
    fun `tap tempo resets after a pause and clamps`() {
        val tap = TapTempo()
        tap.tap(0)
        assertEquals(60, tap.tap(1_000_000_000))
        // 停了 3 秒：从头算，只点了一次还没有结果
        assertNull(tap.tap(4_000_000_000))
        assertEquals(1, tap.count)
        // 点得太快：夹到上限
        assertEquals(MetronomeMath.MAX_BPM, tap.tap(4_100_000_000))
        // 1.95 s 一下 ≈ 30.8 BPM，四舍五入到 31
        val slow = TapTempo()
        slow.tap(0)
        assertEquals(31, slow.tap(1_950_000_000))
    }

    // ── 文字 ──

    @Test
    fun `tempo names and beat length`() {
        assertEquals(0, MetronomeMath.tempoIndex(40))
        assertEquals(3, MetronomeMath.tempoIndex(120))
        assertEquals(5, MetronomeMath.tempoIndex(200))
        assertEquals("500 ms", MetronomeMath.formatBeatMillis(120))
        assertEquals("619 ms", MetronomeMath.formatBeatMillis(97))
        assertEquals(30, MetronomeMath.clampBpm(10))
        assertEquals(260, MetronomeMath.clampBpm(400))
        assertEquals((60.0 * rate / 97).roundToLong(), MetronomeMath.framesPerBeat(97.0, rate).roundToLong())
    }
}
