package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class VerticalSpeedEstimatorTest {

    private val hz = 25
    private val stepNanos = 1_000_000_000L / hz

    /** 按 25 Hz 喂 [seconds] 秒的高度，返回每条读数后的结果。 */
    private fun VerticalSpeedEstimator.feed(seconds: Double, startNanos: Long = 0L, height: (Double) -> Double): List<Pair<Double, Double?>> {
        val n = (seconds * hz).toInt()
        return (0 until n).map { i ->
            val t = startNanos + i * stepNanos
            val s = t / 1e9
            s to update(t, height(s))
        }
    }

    @Test
    fun `no result until the window spans enough time`() {
        val estimator = VerticalSpeedEstimator()
        val out = estimator.feed(1.4) { it }
        assertTrue(out.all { it.second == null })
        assertNull(estimator.value)
    }

    @Test
    fun `steady climb gives its rate`() {
        val estimator = VerticalSpeedEstimator()
        val out = estimator.feed(6.0) { 1.0 * it + 100.0 }
        out.filter { it.first >= 1.5 }.forEach { (_, v) -> assertEquals(1.0, v!!, 1e-6) }
    }

    @Test
    fun `barometer noise is smoothed out`() {
        // 气压计噪声约 0.02 hPa，合 0.17 m；静止时斜率应该在 ±0.1 m/s 以内
        val random = Random(42)
        val estimator = VerticalSpeedEstimator()
        val out = estimator.feed(30.0) { 50.0 + random.nextGaussian() * 0.17 }
        val settled = out.filter { it.first >= 4.0 }.map { it.second!! }
        assertTrue(settled.all { abs(it) < 0.1 })
    }

    @Test
    fun `a sudden step fades out after the window`() {
        // 开门、关窗时气压一跳：只在窗口里那几秒有读数，之后回到 0
        val estimator = VerticalSpeedEstimator()
        val out = estimator.feed(15.0) { if (it < 5.0) 0.0 else 3.0 }
        val during = out.first { it.first >= 6.0 }.second!!
        assertTrue(during > 0.3)
        val after = out.last().second!!
        assertEquals(0.0, after, 1e-9)
    }

    @Test
    fun `descending is negative`() {
        val estimator = VerticalSpeedEstimator()
        val out = estimator.feed(5.0) { -2.5 * it }
        assertEquals(-2.5, out.last().second!!, 1e-6)
    }

    @Test
    fun `a gap in readings starts over`() {
        val estimator = VerticalSpeedEstimator()
        estimator.feed(5.0) { it }
        assertNotNull(estimator.value)
        // 3 秒没有读数（退到后台）：从头来，前后两段不连成一条线
        val resumed = estimator.update(8_000_000_000L, 100.0)
        assertNull(resumed)
        assertNull(estimator.value)
    }

    @Test
    fun `accuracy updates keep the fit without double counting a height`() {
        val regular = VerticalSpeedEstimator()
        val duplicated = VerticalSpeedEstimator()
        repeat(2000) { i ->
            val t = 4_123_456_789L + i * stepNanos
            val h = 300.0 + i / 3.0 + (i and 7)
            val expected = regular.update(t, h)
            assertEquals(expected, duplicated.update(t, h))
            if (i % 3 == 0) assertEquals(expected, duplicated.update(t, h))
        }
        assertNotNull(duplicated.value)
        // 同一时刻却改变了高度，继续视为时序异常。
        assertNull(duplicated.update(4_123_456_789L + 1999 * stepNanos, 0.0))
    }

    @Test
    fun `time going backwards starts over`() {
        val estimator = VerticalSpeedEstimator()
        estimator.feed(5.0) { it }
        assertNull(estimator.update(1_000_000_000L, 0.0))
    }

    @Test
    fun `non finite heights keep the last value`() {
        val estimator = VerticalSpeedEstimator()
        estimator.feed(3.0) { 2.0 * it }
        val before = estimator.value
        assertNotNull(before)
        assertEquals(before, estimator.update(3_100_000_000L, Double.NaN))
    }

    @Test
    fun `slow barometers around one hertz still work`() {
        val estimator = VerticalSpeedEstimator()
        var v: Double? = null
        for (i in 0..6) v = estimator.update(i * 1_000_000_000L, 0.5 * i)
        assertEquals(0.5, v!!, 1e-9)
    }
}
