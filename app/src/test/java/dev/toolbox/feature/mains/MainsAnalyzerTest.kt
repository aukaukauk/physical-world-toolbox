package dev.toolbox.feature.mains

import dev.toolbox.feature.mains.MainsSignals.Part
import dev.toolbox.feature.mains.MainsSignals.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainsAnalyzerTest {

    /** 嗡声：电网频率的 2 倍和 4 倍。 */
    private val hum = listOf(Part(2, 0.01), Part(4, 0.005))

    private fun source(parts: List<Part> = hum, mains: (Double) -> Double = { 49.987 }, rate: Int = 48_000, sigma: Double = 0.01) =
        Source(rate, parts, sigma, mains)

    private fun lastEstimate(frames: List<MainsFrame>): MainsEstimate {
        val e = frames.last { it.fresh }.estimate
        assertNotNull("最后没有读数：${frames.last().outcome}", e)
        return e!!
    }

    @Test
    fun `hum at 49_987 Hz is read after four seconds and settles to the millihertz`() {
        val frames = MainsSignals.run(MainsAnalyzer(50), source(), seconds = 20.0)
        val fresh = frames.filter { it.fresh }
        assertEquals(20, fresh.size)
        // 每秒一个，攒的秒数一秒一秒涨
        assertEquals((1..20).toList(), fresh.map { it.secondsCollected })
        assertTrue(fresh.filter { it.secondsCollected < MainsMath.MIN_SECONDS }.all { it.outcome == null })
        val first = fresh.first { it.estimate != null }
        assertEquals(MainsMath.MIN_SECONDS, first.secondsCollected)
        assertEquals(2, first.estimate!!.decimals)
        val e = lastEstimate(frames)
        assertEquals(49.987, e.mainsHz, 0.002)
        assertEquals(MainsQuality.GOOD, e.quality)
        assertEquals(listOf(2, 4), e.multipliers)
        assertEquals(3, e.decimals)
        assertTrue(frames.none { it.noSignal || it.restarted })
    }

    @Test
    fun `60 Hz grid`() {
        val frames = MainsSignals.run(MainsAnalyzer(60), source(mains = { 60.02 }), seconds = 20.0)
        assertEquals(60.02, lastEstimate(frames).mainsHz, 0.002)
    }

    @Test
    fun `44_1 kHz input`() {
        val frames = MainsSignals.run(MainsAnalyzer(50), source(rate = 44_100), seconds = 12.0, rate = 44_100)
        assertEquals(49.987, lastEstimate(frames).mainsHz, 0.002)
    }

    @Test
    fun `300 Hz alone on a 60 Hz setting gives no reading`() {
        // 300.06 Hz 其实是 50.01 Hz 的 6 倍；按 60 Hz 算是 5 倍、60.012 Hz
        val tone = listOf(Part(0, 0.01, hz = 300.06))
        val frames = MainsSignals.run(MainsAnalyzer(60), source(parts = tone), seconds = 12.0)
        val fresh = frames.filter { it.fresh && it.outcome != null }
        assertTrue(fresh.isNotEmpty())
        assertTrue(fresh.all { it.outcome == MainsOutcome.Ambiguous })
        assertTrue(frames.all { it.estimate == null })
    }

    @Test
    fun `a motor at 96_6 Hz never gives a reading`() {
        val motor = listOf(Part(0, 0.02, hz = 96.6))
        val frames = MainsSignals.run(MainsAnalyzer(50), source(parts = motor), seconds = 20.0)
        assertTrue(frames.all { it.estimate == null })
    }

    @Test
    fun `noise alone gives none`() {
        val frames = MainsSignals.run(MainsAnalyzer(50), source(parts = emptyList()), seconds = 10.0)
        val decided = frames.filter { it.fresh && it.outcome != null }
        assertTrue(decided.isNotEmpty())
        assertTrue(decided.all { it.outcome == MainsOutcome.None })
    }

    @Test
    fun `a loud unrelated tone does not move the reading`() {
        val parts = hum + Part(0, 0.1, hz = 213.0)
        val frames = MainsSignals.run(MainsAnalyzer(50), source(parts = parts), seconds = 20.0)
        val e = lastEstimate(frames)
        assertEquals(49.987, e.mainsHz, 0.002)
        assertEquals(listOf(2, 4), e.multipliers)
    }

    @Test
    fun `a two second gap starts collecting again`() {
        val frames = MainsSignals.run(
            MainsAnalyzer(50),
            source(),
            seconds = 20.0,
            gapAfterSeconds = 10.0,
            gapNanos = 2_000_000_000L,
        )
        val restart = frames.indexOfFirst { it.restarted }
        assertTrue(restart > 0)
        assertTrue(frames.subList(0, restart).any { it.estimate != null })
        val r = frames[restart]
        assertEquals(0, r.secondsCollected)
        assertNull(r.outcome)
        assertFalse(r.fresh)
        // 重攒期间一直带着 restarted，直到出了新的结论
        val after = frames.subList(restart, frames.size)
        val back = after.indexOfFirst { it.outcome != null }
        assertTrue(back > 0)
        assertTrue(after.subList(0, back).all { it.restarted && it.outcome == null })
        assertEquals(MainsMath.MIN_SECONDS, after[back].secondsCollected)
        assertFalse(after[back].restarted)
        assertEquals(49.987, lastEstimate(frames).mainsHz, 0.003)
    }

    @Test
    fun `lost samples also start over`() {
        val analyzer = MainsAnalyzer(50)
        val src = source()
        MainsSignals.run(analyzer, src, seconds = 6.0)
        // 时间戳照常往前，但少喂了 100 ms 的采样：前后接不上
        val frames = ArrayList<MainsFrame>()
        var ts = 1_000_000_000L + 6_100_000_000L
        repeat(100) {
            ts += 20_000_000L
            analyzer.process(src.next(960), 48_000, ts)?.let(frames::add)
        }
        assertTrue(frames.any { it.restarted })
    }

    @Test
    fun `digital silence is reported and clears the data`() {
        val analyzer = MainsAnalyzer(50)
        val before = MainsSignals.run(analyzer, source(), seconds = 6.0)
        assertNotNull(before.last { it.fresh }.estimate)
        val zeros = Source(48_000, emptyList(), sigma = 0.0, mainsHz = { 50.0 })
        val silent = MainsSignals.run(analyzer, zeros, seconds = 3.0, startNanos = 7_000_000_000L)
        val first = silent.first { it.noSignal }
        assertFalse(first.fresh)
        assertNull(first.outcome)
        assertEquals(0, first.secondsCollected)
        // 静音时每秒照样出一帧（录制靠它），结论为空
        assertTrue(silent.filter { it.fresh }.size >= 2)
        assertTrue(silent.filter { it.noSignal }.all { it.outcome == null })
        // 声音回来：马上撤掉「没有信号」，从头攒
        val again = MainsSignals.run(analyzer, source(), seconds = 6.0, startNanos = 10_000_000_000L)
        val back = again.first()
        assertFalse(back.noSignal)
        assertFalse(back.restarted)
        assertEquals(0, back.secondsCollected)
        assertNotNull(again.last { it.fresh }.estimate)
    }

    @Test
    fun `all zeros from the start is no signal`() {
        val zeros = Source(48_000, emptyList(), sigma = 0.0, mainsHz = { 50.0 })
        val frames = MainsSignals.run(MainsAnalyzer(50), zeros, seconds = 3.0)
        assertTrue(frames.last().noSignal)
        assertTrue(frames.all { it.outcome == null })
    }

    @Test
    fun `replayed frames are dropped`() {
        val analyzer = MainsAnalyzer(50)
        val src = source()
        assertNull(analyzer.process(src.next(960), 48_000, 5_000_000_000L))
        assertNull(analyzer.process(src.next(960), 48_000, 5_000_000_000L))
        assertNull(analyzer.process(src.next(960), 48_000, 4_000_000_000L))
    }

    @Test
    fun `a slow drift reads between the ends without trouble`() {
        val frames = MainsSignals.run(
            MainsAnalyzer(50),
            source(mains = { t -> 49.98 + 0.04 * t / 20.0 }),
            seconds = 20.0,
        )
        val readings = frames.mapNotNull { it.estimate?.mainsHz }
        assertTrue(readings.isNotEmpty())
        assertTrue(readings.all { it in 49.98..50.02 })
        // 后面的读数比前面的高
        assertTrue(readings.last() > readings.first())
    }
}
