package dev.toolbox.feature.hearing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun `left ear leaves the right channel silent and the other way round`() {
        val left = render(HearingToneGenerator(rate, 10_000.0, Ear.LEFT), rate)
        assertTrue(channel(left, 1).all { it == 0f })
        assertTrue(channel(left, 0).any { it != 0f })
        val right = render(HearingToneGenerator(rate, 10_000.0, Ear.RIGHT), rate)
        assertTrue(channel(right, 0).all { it == 0f })
        assertTrue(channel(right, 1).any { it != 0f })
    }

    @Test
    fun `both ears get the same samples`() {
        val x = render(HearingToneGenerator(rate, 10_000.0, Ear.BOTH), rate)
        assertArrayEquals(channel(x, 0), channel(x, 1), 0f)
    }

    @Test
    fun `frequency is accurate while the pulse is at the top`() {
        val left = channel(render(HearingToneGenerator(rate, 10_000.0, Ear.LEFT), rate), 0)
        val top = left.copyOfRange((0.05 * rate).toInt(), (0.55 * rate).toInt())
        assertEquals(10_000.0, measuredHz(top), 1.0)
    }

    @Test
    fun `peak stays within full scale`() {
        val x = render(HearingToneGenerator(rate, 13_000.0, Ear.BOTH), 2 * rate)
        assertTrue(x.all { abs(it) <= 1f })
        assertTrue(x.maxOf { abs(it) } > 0.99f)
    }

    @Test
    fun `changing frequency goes silent for at least 0_15 s before the new tone`() {
        val gen = HearingToneGenerator(rate, 10_000.0, Ear.LEFT)
        val before = render(gen, (0.3 * rate).toInt())
        assertTrue(channel(before, 0).any { it != 0f })
        gen.frequency = 12_000.0
        val after = channel(render(gen, (1.5 * rate).toInt(), startFrame = (0.3 * rate).toLong()), 0)
        // 找第一段连续的 0：先是包络收掉，再静 0.15 s
        var runStart = -1
        var runEnd = -1
        var i = 0
        while (i < after.size) {
            if (after[i] == 0f) {
                var j = i
                while (j < after.size && after[j] == 0f) j++
                if (j - i >= (0.15 * rate).toInt()) {
                    runStart = i
                    runEnd = j
                    break
                }
                i = j
            } else {
                i++
            }
        }
        assertTrue("没找到 0.15 s 的静音", runStart >= 0)
        assertTrue("静音来得太晚：$runStart", runStart <= (0.06 * rate).toInt())
        val top = after.copyOfRange(runEnd + (0.05 * rate).toInt(), runEnd + (0.55 * rate).toInt())
        assertEquals(12_000.0, measuredHz(top), 1.0)
    }

    @Test
    fun `changing ear switches the channel after the gap`() {
        val gen = HearingToneGenerator(rate, 9_000.0, Ear.LEFT)
        render(gen, rate / 4)
        gen.ear = Ear.RIGHT
        gen.frequency = 8_000.0
        val x = render(gen, rate, startFrame = rate / 4L)
        val tail = x.copyOfRange((0.4 * rate).toInt() * 2, x.size)
        assertTrue(channel(tail, 0).all { it == 0f })
        assertTrue(channel(tail, 1).any { it != 0f })
    }

    @Test
    fun `block size does not change the output`() {
        val a = render(HearingToneGenerator(rate, 11_000.0, Ear.LEFT), 2 * rate, block = 192)
        val b = render(HearingToneGenerator(rate, 11_000.0, Ear.LEFT), 2 * rate, block = 441)
        assertArrayEquals(a, b, 0f)
    }
}
