package dev.toolbox.feature.sound

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StreamGapDetectorTest {
    private val rate = 48_000

    @Test
    fun `stream gaps are detected from timestamps`() {
        val gaps = StreamGapDetector()
        val jitter = Random(3)
        var t = 0L
        repeat(50) {
            t += 20_000_000L
            assertTrue(gaps.accept(t + jitter.nextLong(0, 8_000_000L), 960, rate))
        }
        // 中间丢了 5 帧（100 ms）
        t += 6 * 20_000_000L
        assertFalse(gaps.accept(t, 960, rate))
        repeat(10) {
            t += 20_000_000L
            assertTrue(gaps.accept(t, 960, rate))
        }
    }
}
