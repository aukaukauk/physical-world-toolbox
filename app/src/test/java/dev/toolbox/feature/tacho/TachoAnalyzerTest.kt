package dev.toolbox.feature.tacho

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TachoAnalyzerTest {

    /** 每帧 20 ms；返回每一帧的结果（没有结果的帧是 null）。[startNanos] 是第一帧的时间戳。 */
    private fun feed(
        analyzer: TachoAnalyzer,
        signal: FloatArray,
        rate: Int,
        startNanos: Long = FRAME_NANOS,
    ): List<TachoFrame?> {
        val frame = rate / 50
        return (0 until signal.size / frame).map { i ->
            analyzer.process(signal.copyOfRange(i * frame, (i + 1) * frame), rate, startNanos + i * FRAME_NANOS)
        }
    }

    private fun hasLine(frame: TachoFrame?, hz: Double) = frame?.lines?.any { abs(it.frequencyHz - hz) <= 0.3 } == true

    @Test
    fun `lines appear after the buffer is full and five averages, then every ten frames`() {
        val rate = 48_000
        val results = feed(TachoAnalyzer(), toneSignal(rate, rate * 4, fanTones, sigma = 0.01), rate)
        // 32768 个采样要 35 帧；第 40、50、60、70 帧各平均一次，第 80 帧是第 5 次
        val first = 79
        for ((i, r) in results.withIndex()) {
            if (i % TachoAnalyzer.UPDATE_FRAMES != TachoAnalyzer.UPDATE_FRAMES - 1) {
                assertNull("第 $i 帧不该有结果", r)
                continue
            }
            assertNotNull("第 $i 帧该有结果", r)
            if (i < first) {
                assertTrue("第 $i 帧还不该有谱线", r!!.lines.isEmpty())
                assertFalse(r.ready)
                assertTrue(r.fill < 1f)
            } else {
                assertTrue("第 $i 帧应有 105 Hz：${r!!.lines}", hasLine(r, 105.0))
                assertTrue(r.ready)
                assertEquals(1f, r.fill, 0f)
            }
        }
        val last = results.last { it != null }!!
        assertNotNull(last.bandDb)
        assertFalse(last.noSignal)
        assertEquals(24_000f, last.nyquistHz, 0f)
    }

    @Test
    fun `progress grows while filling`() {
        val rate = 48_000
        val results = feed(TachoAnalyzer(), toneSignal(rate, rate * 2, fanTones, sigma = 0.01), rate).filterNotNull()
        val fills = results.map { it.fill }
        for (i in 1 until fills.size) assertTrue("进度不能倒退：$fills", fills[i] >= fills[i - 1])
        assertTrue(fills.first() > 0f)
    }

    @Test
    fun `white noise never gives lines`() {
        val rate = 48_000
        val results = feed(TachoAnalyzer(), toneSignal(rate, rate * 5, emptyList(), sigma = 0.01, seed = 21), rate)
        assertTrue(results.any { it?.ready == true })
        results.forEach { assertTrue("噪声里冒出了谱线：${it?.lines}", it?.lines.isNullOrEmpty()) }
    }

    @Test
    fun `digital silence reports no signal and no lines`() {
        val rate = 48_000
        val results = feed(TachoAnalyzer(), FloatArray(rate), rate)
        val emitted = results.filterNotNull()
        assertTrue(emitted.isNotEmpty())
        emitted.forEach {
            assertTrue(it.noSignal)
            assertTrue(it.lines.isEmpty())
            assertNull(it.bandDb)
        }
        // 满 0.5 秒（第 25 帧）马上报
        assertNotNull(results[24])
        assertTrue(results.take(24).all { it == null })
    }

    @Test
    fun `sound coming back clears no signal at once`() {
        val rate = 48_000
        val analyzer = TachoAnalyzer()
        feed(analyzer, FloatArray(rate), rate)
        val back = analyzer.process(toneSignal(rate, rate / 50, fanTones, sigma = 0.01), rate, FRAME_NANOS * 51)
        assertNotNull(back)
        assertFalse(back!!.noSignal)
        assertTrue(back.lines.isEmpty())
    }

    @Test
    fun `a two second gap starts over`() {
        val rate = 48_000
        val analyzer = TachoAnalyzer()
        val before = feed(analyzer, toneSignal(rate, rate * 4, fanTones, sigma = 0.01), rate)
        assertTrue(hasLine(before.last { it != null }, 105.0))
        val resume = FRAME_NANOS * 201 + 2_000_000_000L
        val after = feed(analyzer, toneSignal(rate, rate * 2, fanTones, sigma = 0.01, seed = 8, offset = rate * 6L), rate, resume)
        for (i in 0 until 79) assertTrue("断开后第 $i 帧不该有谱线", after[i]?.lines.isNullOrEmpty())
        assertTrue(hasLine(after[79], 105.0))
    }

    @Test
    fun `lost samples start over even when frames keep coming`() {
        val rate = 48_000
        val frame = rate / 50
        val analyzer = TachoAnalyzer()
        val before = feed(analyzer, toneSignal(rate, rate * 4, fanTones, sigma = 0.01), rate)
        assertTrue(hasLine(before.last { it != null }, 105.0))
        // 时间戳照常每 20 ms 一帧往前走，但少了 5 帧（100 ms）的采样：帧间隔没超过断档的门限
        val dropped = 5
        val resume = FRAME_NANOS * (201 + dropped)
        val offset = rate * 4L + dropped * frame
        val after = feed(analyzer, toneSignal(rate, rate * 4, fanTones, sigma = 0.01, seed = 9, offset = offset), rate, resume)
        // 检测到丢采样那一帧清空，下一次结果出现在它之后第 9 帧，而且还没攒够
        val firstRestarted = after.indexOfFirst { it != null && !it.ready }
        assertTrue("应当发现丢了采样：$firstRestarted", firstRestarted in 9 until 50)
        val cleared = firstRestarted - (TachoAnalyzer.UPDATE_FRAMES - 1)
        for (i in cleared until cleared + 79) assertTrue("清空后第 ${i - cleared} 帧不该有谱线", after[i]?.lines.isNullOrEmpty())
        assertTrue(hasLine(after[cleared + 79], 105.0))
    }

    @Test
    fun `replayed frames are dropped`() {
        val rate = 48_000
        val analyzer = TachoAnalyzer()
        feed(analyzer, toneSignal(rate, rate, fanTones, sigma = 0.01), rate)
        val samples = toneSignal(rate, rate / 50, fanTones, sigma = 0.01)
        repeat(20) { assertNull(analyzer.process(samples, rate, FRAME_NANOS * 10)) }
    }

    @Test
    fun `bin width follows the sample rate`() {
        val rate = 44_100
        val results = feed(TachoAnalyzer(), toneSignal(rate, rate * 3, fanTones, sigma = 0.01), rate)
        val last = results.last { it != null }!!
        assertEquals(44_100.0 / 32_768, last.binHz, 1e-12)
        assertEquals(22_050f, last.nyquistHz, 0f)
        assertTrue("44.1 kHz 下也找得到 105 Hz：${last.lines}", hasLine(last, 105.0))
    }

    @Test
    fun `clipping is flagged`() {
        val rate = 48_000
        val signal = toneSignal(rate, rate, listOf(Tone(105.0, 1.2)), sigma = 0.0).map { it.coerceIn(-1f, 1f) }.toFloatArray()
        val last = feed(TachoAnalyzer(), signal, rate).last { it != null }!!
        assertTrue(last.clipping)
    }

    private companion object {
        const val FRAME_NANOS = 20_000_000L
    }
}
