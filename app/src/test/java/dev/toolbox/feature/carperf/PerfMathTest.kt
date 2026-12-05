package dev.toolbox.feature.carperf

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfMathTest {

    private val second = 1_000_000_000L

    /** [from, to] 秒之间按 60 Hz 取样的加速度。 */
    private fun samples(from: Double, to: Double, a: (Double) -> Double): Pair<LongArray, DoubleArray> {
        val n = ((to - from) * 60).toInt() + 1
        val times = LongArray(n) { ((from + it / 60.0) * second).toLong() }
        val values = DoubleArray(n) { a(from + it / 60.0) }
        return times to values
    }

    private fun seconds(nanos: Long) = nanos / 1e9

    @Test
    fun `constant acceleration gives the true crossing either way`() {
        // v = 4t：t=4 时 16，t=5 时 20；16.667 在 4.1667 s
        val (t, a) = samples(4.0, 5.0) { 4.0 }
        val shape = PerfMath.crossingNanos(4 * second, 16.0, 5 * second, 20.0, PerfMath.SPEED_60, t, a)
        val linear = PerfMath.linearCrossing(4 * second, 16.0, 5 * second, 20.0, PerfMath.SPEED_60)
        assertEquals(4.1667, seconds(shape), 0.01)
        assertEquals(4.1667, seconds(linear), 0.01)
    }

    /** 5 m/s²，4.2–4.6 s 换挡断档；t=4 时 20 m/s。 */
    private fun shifted(t: Double): Double = if (t >= 4.2 && t < 4.6) 0.0 else 5.0

    @Test
    fun `a gear change inside the second is followed by the shape`() {
        // v(5) = 20 + 5·0.6 = 23；22 m/s 的真实时刻：4.6 + (22 − 21)/5 = 4.8 s
        val (t, a) = samples(4.0, 5.0, ::shifted)
        val shape = PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, t, a)
        val linear = PerfMath.linearCrossing(4 * second, 20.0, 5 * second, 23.0, 22.0)
        assertEquals(4.8, seconds(shape), 0.03)
        assertTrue("线性插值应当明显偏", kotlin.math.abs(seconds(linear) - 4.8) > 0.1)
    }

    @Test
    fun `scale error and bias in the accelerometer barely matter`() {
        val (t, a) = samples(4.0, 5.0) { 1.1 * shifted(it) + 0.2 }
        val shape = PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, t, a)
        assertEquals(4.8, seconds(shape), 0.03)
    }

    @Test
    fun `negative or tiny integral falls back to linear`() {
        val linear = PerfMath.linearCrossing(4 * second, 20.0, 5 * second, 23.0, 22.0)
        val (t1, a1) = samples(4.0, 5.0) { -1.0 }
        assertEquals(linear, PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, t1, a1))
        val (t2, a2) = samples(4.0, 5.0) { 0.01 }
        assertEquals(linear, PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, t2, a2))
        // 太多也不信
        val (t3, a3) = samples(4.0, 5.0) { 30.0 }
        assertEquals(linear, PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, t3, a3))
        // 没有样本
        assertEquals(linear, PerfMath.crossingNanos(4 * second, 20.0, 5 * second, 23.0, 22.0, LongArray(0), DoubleArray(0)))
    }

    @Test
    fun `longitudinal and lateral are found in any phone attitude`() {
        val random = Random(7)
        repeat(20) {
            val r = CarPerfSignals.rotation(random.nextDouble(-3.0, 3.0), random.nextDouble(-1.5, 1.5), random.nextDouble(-3.0, 3.0))
            val gRef = CarPerfSignals.toBody(r, doubleArrayOf(0.0, 0.0, CarPerfSignals.G))
            // 前向 3 m/s²、向右 2 m/s²（世界 −y）
            val reading = CarPerfSignals.toBody(r, doubleArrayOf(3.0, -2.0, CarPerfSignals.G))
            val forward = CarPerfSignals.toBody(r, doubleArrayOf(1.0, 0.0, 0.0))
            val up = PerfMath.normalized(gRef)!!
            val lin = DoubleArray(3) { reading[it] - gRef[it] }
            val aH = PerfMath.horizontal(lin, up)
            val right = PerfMath.rightOf(forward, up)
            assertNotNull(right)
            assertEquals(3.0, PerfMath.dot(aH, forward), 0.05)
            assertEquals(2.0, PerfMath.dot(aH, right!!), 0.05)
        }
    }

    @Test
    fun `helpers handle degenerate vectors`() {
        assertNull(PerfMath.normalized(doubleArrayOf(0.0, 0.0, 0.0)))
        assertNull(PerfMath.rightOf(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0)))
        assertEquals(90.0, PerfMath.angleDegrees(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 2.0, 0.0)), 1e-9)
        assertEquals(0.0, PerfMath.angleDegrees(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 2.0, 0.0)), 1e-9)
    }

    @Test
    fun `formatting`() {
        assertEquals("100.0", PerfMath.formatKmh(27.778))
        assertEquals("80", PerfMath.formatKmhWhole(22.2))
        assertEquals("4.32", PerfMath.formatSeconds(4.3249))
        assertEquals("3.2", PerfMath.formatTimer(3.24))
        assertEquals("42.9", PerfMath.formatMeters(42.87))
        assertEquals("0.52", PerfMath.formatG(0.5168))
        assertEquals("0.00", PerfMath.formatG(-0.004))
        assertEquals("−0.50", PerfMath.formatG(-0.5))
        assertEquals(1.0, PerfMath.toG(PerfMath.STANDARD_G), 1e-12)
    }
}
