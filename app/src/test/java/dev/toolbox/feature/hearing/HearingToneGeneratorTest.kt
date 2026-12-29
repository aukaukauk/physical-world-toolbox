package dev.toolbox.feature.hearing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class HearingToneGeneratorTest {

    private val rate = 48_000

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成交错的立体声。 */
    private fun render(gen: HearingToneGenerator, frames: Int, block: Int = 192, startFrame: Long = 0): FloatArray {
        val out = FloatArray(frames * 2)
        val buf = FloatArray(block * 2)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            gen.render(buf, n, startFrame + done)
            buf.copyInto(out, done * 2, 0, n * 2)
            done += n
        }
        return out
    }

    private fun channel(x: FloatArray, index: Int): FloatArray = FloatArray(x.size / 2) { x[2 * it + index] }

    private fun frame(seconds: Double) = (seconds * rate).toInt()

    /** 上升过零点估出的频率（线性插值到小数采样位置）。 */
    private fun measuredHz(x: FloatArray): Double {
        val crossings = buildList {
            for (i in 1 until x.size) {
                if (x[i - 1] < 0f && x[i] >= 0f) add(i - 1 + x[i - 1] / (x[i - 1] - x[i]).toDouble())
            }
        }
        return (crossings.size - 1) / ((crossings.last() - crossings.first()) / rate)
    }

    @Test
    fun `only the chosen segment has sound and the rest is exact silence`() {
        for (tone in 0..1) {
            val cue = HearingCue(10_000.0, Ear.BOTH, toneSegment = tone)
            val x = channel(render(HearingToneGenerator(rate, cue), 3 * rate), 0)
            val from = frame(cue.segmentStart(tone))
            val until = frame(cue.segmentEnd(tone) + ToneEnvelope.RAMP_SECONDS) + 2
            assertTrue(x.withIndex().all { (i, v) -> i in from - 1..until || v == 0f })
            assertEquals(10_000.0, measuredHz(x.copyOfRange(from + rate / 20, frame(cue.segmentEnd(tone)))), 1.0)
        }
    }

    @Test
    fun `segment times do not depend on where the tone is`() {
        val a = HearingCue(10_000.0, Ear.BOTH, toneSegment = 0)
        val b = HearingCue(10_000.0, Ear.BOTH, toneSegment = 1)
        for (i in 0..1) {
            assertEquals(a.segmentStart(i), b.segmentStart(i), 0.0)
            assertEquals(a.segmentEnd(i), b.segmentEnd(i), 0.0)
        }
        // 前一段的尾巴在后一段开始之前就收完了
        assertTrue(a.segmentEnd(0) + ToneEnvelope.RAMP_SECONDS < a.segmentStart(1))
    }

    @Test
    fun `each ear leaves the other channel silent`() {
        val left = render(HearingToneGenerator(rate, HearingCue(10_000.0, Ear.LEFT, 0)), rate)
        assertTrue(channel(left, 1).all { it == 0f })
        assertTrue(channel(left, 0).any { it != 0f })
        val right = render(HearingToneGenerator(rate, HearingCue(10_000.0, Ear.RIGHT, 0)), rate)
        assertTrue(channel(right, 0).all { it == 0f })
        assertTrue(channel(right, 1).any { it != 0f })
        val both = render(HearingToneGenerator(rate, HearingCue(10_000.0, Ear.BOTH, 0)), rate)
        assertArrayEquals(channel(both, 0), channel(both, 1), 0f)
    }

    @Test
    fun `the preview keeps pulsing`() {
        val x = channel(render(HearingToneGenerator(rate, HearingCue.preview()), 3 * rate), 0)
        for (second in 0..2) {
            assertTrue(x.copyOfRange(second * rate, second * rate + rate / 2).any { abs(it) > 0.9f })
            assertTrue(x.copyOfRange(second * rate + frame(0.7), (second + 1) * rate).all { it == 0f })
        }
    }

    @Test
    fun `a new cue fades the old tone first and reports the frame it starts at`() {
        val first = HearingCue.preview()
        val gen = HearingToneGenerator(rate, first)
        assertNull(gen.startedCue)
        render(gen, rate / 4)
        assertSame(first, gen.startedCue)
        assertEquals(0L, gen.startedFrame)
        val next = HearingCue(12_000.0, Ear.LEFT, toneSegment = 0)
        gen.cue = next
        val x = channel(render(gen, 2 * rate, startFrame = rate / 4L), 0)
        assertSame(next, gen.startedCue)
        val began = (gen.startedFrame - rate / 4).toInt()
        assertTrue("$began", began in 1..frame(0.051))
        val from = began + frame(next.segmentStart(0))
        assertTrue(x.copyOfRange(began, from).all { it == 0f })
        assertEquals(12_000.0, measuredHz(x.copyOfRange(from + rate / 20, from + rate / 2)), 1.0)
    }

    @Test
    fun `peak stays within full scale and block size does not matter`() {
        val a = render(HearingToneGenerator(rate, HearingCue(13_000.0, Ear.BOTH, 1)), 2 * rate, block = 192)
        val b = render(HearingToneGenerator(rate, HearingCue(13_000.0, Ear.BOTH, 1)), 2 * rate, block = 441)
        assertArrayEquals(a, b, 0f)
        assertTrue(a.all { abs(it) <= 1f })
        assertTrue(a.maxOf { abs(it) } > 0.99f)
    }

    @Test
    fun `the envelope never jumps and lands exactly on 1 and 0`() {
        val envelope = ToneEnvelope(rate)
        val up = FloatArray(rate / 10) { envelope.next(on = true) }
        val down = FloatArray(rate / 10) { envelope.next(on = false) }
        assertEquals(1f, up.last(), 0f)
        assertEquals(0f, down.last(), 0f)
        assertTrue(envelope.silent)
        val all = up + down
        val maxStep = (PI / 2) / (ToneEnvelope.RAMP_SECONDS * rate) * 1.01
        for (i in 1 until all.size) assertTrue(abs(all[i] - all[i - 1]) <= maxStep)
    }
}
