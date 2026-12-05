package dev.toolbox.feature.gnsstime

import dev.toolbox.feature.metronome.MetronomeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondTickGeneratorTest {

    private val rate = 48_000

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成一整段。 */
    private fun render(gen: SecondTickGenerator, frames: Int, block: Int = 192, startFrame: Long = 0): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            gen.render(buf, n, startFrame + done)
            buf.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    @Test
    fun `ticks land on the planned frames and the minute tick is higher`() {
        val gen = SecondTickGenerator(rate)
        gen.plan = TickPlan(anchorFrame = 1_000L, anchorSecondOfMinute = 59)
        val out = render(gen, 96_000)
        val clickFrames = MetronomeMath.click(SecondTickGenerator.NORMAL_HZ, SecondTickGenerator.AMPLITUDE, rate).size
        assertEquals(2_400, clickFrames)
        out.forEachIndexed { i, v ->
            if (v != 0f) assertTrue("第 $i 帧不该有声音", i in 1_000 until 3_400 || i in 49_000 until 51_400)
        }
        val normal = MetronomeMath.click(SecondTickGenerator.NORMAL_HZ, SecondTickGenerator.AMPLITUDE, rate)
        val minute = MetronomeMath.click(SecondTickGenerator.MINUTE_HZ, SecondTickGenerator.AMPLITUDE, rate)
        for (i in normal.indices) assertEquals(normal[i], out[1_000 + i], 0f)
        // 第二声对着第 0 秒：1760 Hz
        for (i in minute.indices) assertEquals(minute[i], out[49_000 + i], 0f)
    }

    @Test
    fun `a tick that straddles a block boundary and an anchor in the past still render`() {
        val gen = SecondTickGenerator(rate)
        // 锚点在已经放过的位置：之后的整秒照样响
        gen.plan = TickPlan(anchorFrame = -47_000L, anchorSecondOfMinute = 0)
        val out = render(gen, 4_000, block = 333)
        val normal = MetronomeMath.click(SecondTickGenerator.NORMAL_HZ, SecondTickGenerator.AMPLITUDE, rate)
        for (i in normal.indices) assertEquals(normal[i], out[1_000 + i], 0f)
        for (i in 0 until 1_000) assertEquals(0f, out[i], 0f)
    }

    @Test
    fun `no plan is silence`() {
        val gen = SecondTickGenerator(rate)
        assertTrue(render(gen, 96_000).all { it == 0f })
    }
}
