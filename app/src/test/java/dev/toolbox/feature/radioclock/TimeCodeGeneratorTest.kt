package dev.toolbox.feature.radioclock

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeCodeGeneratorTest {

    private val rate = 48_000
    private val hz = 13_700.0

    /** 整百毫秒的锚点：格子边界正好落在帧上。 */
    private val anchor = 1_800_000_000_000.0
    private val base = (anchor / 1000).toLong()

    /** 手工的表：从 [base] 起每秒一个掩码，循环用 [pattern]。 */
    private fun schedule(seconds: Int, start: Long = base, pattern: IntArray = PATTERN): TimeCodeSchedule {
        val masks = IntArray(seconds) { pattern[it % pattern.size] }
        return TimeCodeSchedule(start, masks)
    }

    private fun generator(square: Boolean = false, table: TimeCodeSchedule = schedule(10)) =
        TimeCodeGenerator(rate, hz, square, table)

    /** 按音频线程的样子分块渲染（每块 [block] 帧）。 */
    private fun render(gen: TimeCodeGenerator, frames: Int, block: Int = 192, startFrame: Long = 0): FloatArray {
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

    /** 第 [slot] 格（从第 0 帧起，每格 4 800 帧）去掉开头 3 ms 后的均方。 */
    private fun slotMeanSquare(x: FloatArray, slot: Int): Double {
        val start = slot * SLOT_FRAMES + SKIP_FRAMES
        val end = (slot + 1) * SLOT_FRAMES
        var sum = 0.0
        for (i in start until end) sum += x[i].toDouble() * x[i]
        return sum / (end - start)
    }

    /** 第 n 格（全局）该不该压低。 */
    private fun lowered(table: TimeCodeSchedule, anchorMillis: Double, slot: Int): Boolean {
        val t = anchorMillis + slot * 100.0
        val sec = floor(t / 1000).toLong()
        val k = ((t - sec * 1000) / 100).toInt()
        return table.maskAt(sec) shr k and 1 == 1
    }

    private fun assertFollowsMask(x: FloatArray, table: TimeCodeSchedule, anchorMillis: Double, slots: IntRange, full: Double) {
        for (slot in slots) {
            val ms = slotMeanSquare(x, slot)
            if (lowered(table, anchorMillis, slot)) {
                assertTrue("第 $slot 格应压低，均方 $ms", ms < 0.001)
            } else {
                assertEquals("第 $slot 格应满幅", full, ms, 0.02)
            }
        }
    }

    @Test
    fun `silent until the anchor is known`() {
        val out = render(generator(), rate)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun `envelope follows the mask slot by slot`() {
        val table = schedule(10)
        val gen = generator(table = table).also { it.anchorMillis = anchor }
        val out = render(gen, 3 * rate)
        assertFollowsMask(out, table, anchor, 0 until 30, full = 0.5)
    }

    @Test
    fun `square wave full slots have unit mean square and samples are plus or minus the envelope`() {
        val table = schedule(10)
        val gen = generator(square = true, table = table).also { it.anchorMillis = anchor }
        val out = render(gen, 3 * rate)
        assertFollowsMask(out, table, anchor, 0 until 30, full = 1.0)
        // 稳定段只有 −1、0、+1；边沿里是 ±包络，正负号跟着方波走
        val steady = (0 until 30).flatMap { slot -> (slot * SLOT_FRAMES + SKIP_FRAMES until (slot + 1) * SLOT_FRAMES).toList() }
        assertTrue(steady.all { out[it] == 1f || out[it] == -1f || out[it] == 0f })
        assertTrue(out.all { abs(it) <= 1f })
    }

    @Test
    fun `moving the anchor later shifts the envelope earlier by the same number of frames`() {
        val table = schedule(10)
        val a = generator(square = true, table = table).also { it.anchorMillis = anchor }
        val b = generator(square = true, table = table).also { it.anchorMillis = anchor + 250.0 }
        val outA = render(a, 3 * rate)
        val outB = render(b, 3 * rate)
        val shift = 12_000
        // 方波的绝对值就是包络
        for (i in 0 until outB.size - shift) {
            if (i < SKIP_FRAMES) continue
            assertEquals("第 $i 帧", abs(outA[i + shift]), abs(outB[i]), 1e-6f)
        }
    }

    @Test
    fun `carrier frequency is accurate`() {
        val gen = generator(table = schedule(10, pattern = intArrayOf(0))).also { it.anchorMillis = anchor }
        val out = render(gen, rate)
        val crossings = buildList {
            for (i in 1 until out.size) {
                if (out[i - 1] < 0f && out[i] >= 0f) add(i - 1 + out[i - 1] / (out[i - 1] - out[i]).toDouble())
            }
        }
        val measured = (crossings.size - 1) / ((crossings.last() - crossings.first()) / rate)
        assertEquals(hz, measured, 0.5)
    }

    @Test
    fun `changing the anchor and the table keeps the carrier phase continuous`() {
        val first = schedule(10, pattern = intArrayOf(0))
        val gen = generator(table = first).also { it.anchorMillis = anchor }
        val before = render(gen, rate)
        // 换到一小时后的另一张表、锚点同样挪一小时：仍然一直满幅
        gen.schedule = schedule(10, start = base + 3600, pattern = intArrayOf(0))
        gen.anchorMillis = anchor + 3_600_000.0
        val after = render(gen, rate, startFrame = rate.toLong())
        val all = before + after
        val step = hz / rate
        for (n in 200 until all.size) {
            val expected = sin(2 * PI * ((n * step) % 1.0)).toFloat()
            assertEquals("第 $n 帧", expected, all[n], 1e-3f)
        }
    }

    @Test
    fun `swapping to a new table mid stream follows the new table`() {
        val gen = generator(table = schedule(10)).also { it.anchorMillis = anchor }
        render(gen, rate)
        val next = schedule(10, start = base + 3600, pattern = OTHER_PATTERN)
        gen.schedule = next
        gen.anchorMillis = anchor + 3_600_000.0
        val after = render(gen, rate, startFrame = rate.toLong())
        // 换表那一刻起第 0 帧的时间是 anchor + 3 600 000 + 1000 ms
        val start = anchor + 3_600_000.0 + 1000.0
        assertFollowsMask(after, next, start, 1 until 10, full = 0.5)
    }

    @Test
    fun `seconds outside the table are silent`() {
        val gen = generator(table = schedule(10)).also { it.anchorMillis = anchor + 86_400_000.0 }
        val out = render(gen, rate)
        assertTrue(out.all { it == 0f })
    }

    @Test
    fun `block size does not change the output`() {
        val table = schedule(10)
        val a = generator(table = table).also { it.anchorMillis = anchor + 37.5 }
        val b = generator(table = table).also { it.anchorMillis = anchor + 37.5 }
        assertArrayEquals(render(a, 3 * rate, block = 192), render(b, 3 * rate, block = 441), 0f)
    }

    private companion object {
        const val SLOT_FRAMES = 4_800
        const val SKIP_FRAMES = 144

        /** 各种开关组合：全开、全关、交替、头尾压低。 */
        val PATTERN = intArrayOf(0b0000000011, 0b1100000000, 0b0101010101, 0x3FF, 0, 0b0000111100, 0b1000000001)
        val OTHER_PATTERN = intArrayOf(0b1010101010, 0b0000011111, 0, 0b1111100000)
    }
}
