package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 模拟器麦克风那样的输入：开头 [leadingZeros] 个 0，之后是 ±8 个最低位的量化噪声（约 −77 dBFS），
 * 每隔 0.2–0.6 s 夹一段 4–12 ms 的 0。真机上 AudioRecord 刚打开时也常有一段 0。
 */
internal fun emulatorLikeMic(samples: Int, seed: Int = 1, leadingZeros: Int = 768): FloatArray {
    val r = Random(seed)
    val out = FloatArray(samples)
    var n = leadingZeros
    while (n < samples) {
        val end = minOf(samples, n + r.nextInt(9_600, 28_800))
        while (n < end) {
            out[n] = r.nextInt(-8, 9) / 32_768f
            n++
        }
        n += r.nextInt(192, 577)
    }
    return out
}

class AmbientTrackerTest {

    @Test
    fun `digitally silent blocks are skipped`() {
        val t = AmbientTracker(fall = 0.1, riseDbPerBlock = 0.03, warmupBlocks = 3)
        assertFalse(t.add(-140.0))
        assertFalse(t.add(Double.NaN))
        assertEquals(0, t.blocks)
        assertTrue(t.db.isNaN())
        assertTrue(t.add(-60.0))
        assertEquals(1, t.blocks)
        assertEquals(-60.0, t.db, 1e-12)
    }

    @Test
    fun `the warm-up level is the median, so one loud block does not lift it`() {
        val t = AmbientTracker(fall = 0.1, riseDbPerBlock = 0.03, warmupBlocks = 5)
        listOf(-60.0, -20.0, -62.0, -61.0).forEach { t.add(it) }
        assertEquals(-60.5, t.db, 1e-12)
        t.add(-59.0)
        assertEquals(-60.0, t.db, 1e-12)
    }

    @Test
    fun `after warm-up it falls quickly and rises slowly`() {
        val t = AmbientTracker(fall = 0.1, riseDbPerBlock = 0.03, warmupBlocks = 1)
        t.add(-60.0)
        t.add(-70.0)
        assertEquals(-61.0, t.db, 1e-12)
        t.add(-20.0)
        assertEquals(-60.97, t.db, 1e-12)
        // 静音的块不动它
        t.add(-200.0)
        assertEquals(-60.97, t.db, 1e-12)
        t.reset()
        assertEquals(0, t.blocks)
        assertTrue(t.db.isNaN())
    }

    @Test
    fun `the emulator-like signal really starts with zeros and sits near minus 77 dBFS`() {
        val s = emulatorLikeMic(48_000)
        assertTrue((0 until 768).all { s[it] == 0f })
        var sum = 0.0
        for (v in s) sum += v.toDouble() * v
        assertEquals(-77.0, powerDb(sum / s.size, -200.0), 1.5)
    }
}
