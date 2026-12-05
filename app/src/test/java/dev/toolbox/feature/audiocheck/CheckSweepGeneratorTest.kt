package dev.toolbox.feature.audiocheck

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CheckSweepGeneratorTest {

    private val rate = 48_000

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成一整段。 */
    private fun render(frames: Int, block: Int = 192): FloatArray {
        val gen = CheckSweepGenerator(rate)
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

    /** 过零次数估出的平均频率。 */
    private fun zeroCrossingHz(x: FloatArray, from: Int, to: Int): Double {
        var changes = 0
        for (i in from + 1 until to) if ((x[i - 1] >= 0f) != (x[i] >= 0f)) changes++
        return changes / 2.0 / ((to - from).toDouble() / rate)
    }

    private val lead = 36_000
    private val sweepEnd = lead + 4 * rate
    private val tenth = rate / 10

    @Test
    fun `the lead is silent for three quarters of a second`() {
        val x = render(lead + 100)
        for (i in 0 until lead) assertEquals("frame $i", 0f, x[i], 0f)
        assertTrue(x.drop(lead).any { it != 0f })
    }

    @Test
    fun `sweep starts near 180 Hz and ends near 22 kHz`() {
        val x = render(sweepEnd + rate)
        val start = zeroCrossingHz(x, lead, lead + tenth)
        assertTrue("start $start Hz", start in 180.0..230.0)
        val end = zeroCrossingHz(x, sweepEnd - tenth, sweepEnd)
        assertTrue("end $end Hz", end in 19_000.0..22_000.0)
    }

    @Test
    fun `peak stays within full scale and the tail is silent`() {
        val x = render(sweepEnd + rate)
        assertTrue(x.all { abs(it) <= 1f })
        assertTrue(x.maxOf { abs(it) } > 0.99f)
        for (i in sweepEnd until x.size) assertEquals("frame $i", 0f, x[i], 0f)
    }

    @Test
    fun `block size does not change the output`() {
        val frames = sweepEnd + 1_000
        assertArrayEquals(render(frames, block = 192), render(frames, block = 441), 0f)
    }
}
