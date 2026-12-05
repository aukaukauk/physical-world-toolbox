package dev.toolbox.feature.blefinder

import dev.toolbox.feature.metronome.MetronomeMath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderBeeperTest {

    private val rate = 48_000

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成一整段；[before] 在某一块开始前调用（块号）。 */
    private fun render(gen: FinderBeeper, frames: Int, block: Int = 192, before: (Int) -> Unit = {}): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block) { Float.NaN }
        var done = 0
        var index = 0
        while (done < frames) {
            before(index++)
            val n = minOf(block, frames - done)
            gen.render(buf, n, done.toLong())
            buf.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    @Test
    fun `one trigger plays one click from the first frame`() {
        val gen = FinderBeeper(rate)
        val click = MetronomeMath.click(1320.0, 0.8, rate)
        assertEquals(click.size, gen.clickFrames)
        gen.trigger()
        val out = render(gen, 4800)
        assertArrayEquals(click, out.copyOfRange(0, click.size), 0f)
        assertTrue(out.copyOfRange(click.size, out.size).all { it == 0f })
        // 第一帧就是这一声的开头（包络从 0 起，第二帧已经不是 0）
        assertTrue(out[1] != 0f)
        val lastNonZero = out.indexOfLast { it != 0f }
        assertTrue(lastNonZero < click.size)
    }

    @Test
    fun `no trigger renders silence`() {
        val out = render(FinderBeeper(rate), 4800)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun `retrigger before the click ends restarts it without overrunning`() {
        val gen = FinderBeeper(rate)
        val click = MetronomeMath.click(1320.0, 0.8, rate)
        // 第 0 块和第 5 块（960 帧，一声 2400 帧还没放完）开头各触发一次
        val out = render(gen, 9600) { if (it == 0 || it == 5) gen.trigger() }
        val restart = 5 * 192
        assertArrayEquals(click.copyOfRange(0, restart), out.copyOfRange(0, restart), 0f)
        assertArrayEquals(click, out.copyOfRange(restart, restart + click.size), 0f)
        assertTrue(out.copyOfRange(restart + click.size, out.size).all { it == 0f })
        assertTrue(out.all { it.isFinite() })
    }

    @Test
    fun `a trigger with odd block sizes still plays the whole click`() {
        val gen = FinderBeeper(rate)
        val click = MetronomeMath.click(1320.0, 0.8, rate)
        gen.trigger()
        val out = render(gen, 4800, block = 37)
        assertArrayEquals(click, out.copyOfRange(0, click.size), 0f)
        assertTrue(out.copyOfRange(click.size, out.size).all { it == 0f })
    }
}
