package dev.toolbox.feature.pairrange

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyGeneratorTest {

    private val chirp = PairMath.chirp(48_000)

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成一整段；每块之前调 [before]。 */
    private fun render(
        gen: ReplyGenerator,
        frames: Int,
        block: Int = 192,
        startFrame: Long = 0,
        before: (Long) -> Unit = {},
    ): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            before(startFrame + done)
            buf.fill(1f)
            gen.render(buf, n, startFrame + done)
            buf.copyInto(out, done, 0, n)
            done += n
            assertEquals(startFrame + done, gen.renderedUpTo)
        }
        return out
    }

    @Test
    fun `a scheduled chirp starts exactly at its frame across render blocks`() {
        val gen = ReplyGenerator(chirp)
        gen.schedule(10_000)
        val out = render(gen, 12_000)
        for (i in out.indices) {
            val expected = if (i in 10_000 until 10_000 + chirp.size) chirp[i - 10_000] else 0f
            assertEquals("第 $i 帧", expected, out[i], 0f)
        }
        assertEquals(0, gen.late)
        assertEquals(-1L, gen.dropped)
    }

    @Test
    fun `a request for a frame already rendered is dropped, never half played`() {
        val gen = ReplyGenerator(chirp)
        val out = render(gen, 2_000) { start -> if (start == 192L) gen.schedule(100) }
        out.forEach { assertEquals(0f, it, 0f) }
        assertEquals(1, gen.late)
        assertEquals("丢掉的是哪一声", 100L, gen.dropped)
    }

    @Test
    fun `a later request replaces the earlier one`() {
        val gen = ReplyGenerator(chirp)
        gen.schedule(5_000)
        val out = render(gen, 8_000) { start -> if (start == 192L * 5) gen.schedule(6_000) }
        for (i in out.indices) {
            val expected = if (i in 6_000 until 6_000 + chirp.size) chirp[i - 6_000] else 0f
            assertEquals("第 $i 帧", expected, out[i], 0f)
        }
    }

    @Test
    fun `silence before anything is scheduled`() {
        val gen = ReplyGenerator(chirp)
        render(gen, 1_000, block = 240).forEach { assertEquals(0f, it, 0f) }
        assertEquals(0, gen.late)
    }
}
