package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.sqrt
import kotlin.random.Random

class OneEuroFilterTest {

    private val params = OneEuroParams(minCutoffHz = 1f, beta = 0.8f, settleTolerance = 1e-4f)

    private fun nanos(seconds: Double) = (seconds * 1e9).toLong()

    /** 以 [rateHz] 的频率喂 [seconds] 秒，返回每条读数之后的输出（时间, 输入, 输出）。 */
    private fun run(
        filter: OneEuroFilter,
        rateHz: Double,
        seconds: Double,
        start: Double = 0.0,
        signal: (Double) -> Float,
    ): List<Triple<Double, Float, Float>> {
        val n = (seconds * rateHz).toInt()
        return (0 until n).map { i ->
            val t = start + i / rateHz
            val x = signal(t)
            val s = filter.update(x, nanos(t))!!
            Triple(t, x, s.value)
        }
    }

    private fun gaussian(random: Random): Double {
        // Box–Muller
        val u = random.nextDouble().coerceAtLeast(1e-12)
        val v = random.nextDouble()
        return sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * PI * v)
    }

    @Test
    fun `a still, noisy reading settles on its mean with little jitter`() {
        val random = Random(42)
        val sigma = 0.02
        val out = run(OneEuroFilter(params), rateHz = 60.0, seconds = 6.0) { (9.81 + sigma * gaussian(random)).toFloat() }
        // 前 2 秒是起步，之后看稳态
        val steady = out.filter { it.first >= 2.0 }.map { it.third.toDouble() }
        val mean = steady.average()
        val sd = sqrt(steady.sumOf { (it - mean) * (it - mean) } / steady.size)
        assertEquals(9.81, mean, 0.01)
        // 1 Hz 的一阶低通在 60 Hz 采样下把白噪声压到约 0.23σ；速度噪声只把截止频率抬一点点
        assertTrue("sd $sd vs sigma $sigma", sd < 0.4 * sigma)
    }

    @Test
    fun `a step is followed quickly and without overshoot`() {
        val filter = OneEuroFilter(params)
        run(filter, rateHz = 60.0, seconds = 1.0) { 0f }
        val after = run(filter, rateHz = 60.0, seconds = 1.0, start = 1.0) { 1f }
        // 跳变让估计的速度跳高，截止频率随之升高：0.15 秒内走完 90%
        val reached = after.first { it.third >= 0.9f }.first - 1.0
        assertTrue("90% after $reached s", reached <= 0.15)
        assertTrue(after.all { it.third <= 1f + 1e-6f })
        // 同样参数但 beta = 0（就是 1 Hz 的低通）要慢得多
        val plain = OneEuroFilter(params.copy(beta = 0f))
        run(plain, rateHz = 60.0, seconds = 1.0) { 0f }
        val slow = run(plain, rateHz = 60.0, seconds = 1.0, start = 1.0) { 1f }
        val slowReached = slow.first { it.third >= 0.9f }.first - 1.0
        assertTrue("plain low-pass reached 90% after $slowReached s", slowReached > 2 * reached)
    }

    @Test
    fun `a steady ramp is followed with a small, bounded lag`() {
        val speed = 30.0
        val out = run(OneEuroFilter(params), rateHz = 60.0, seconds = 2.0) { (speed * it).toFloat() }
        val lag = out.filter { it.first >= 1.0 }.maxOf { abs(it.second - it.third).toDouble() }
        // 只用最低截止频率（1 Hz）时滞后 = 速度 × 时间常数 ≈ 4.8；速度把截止频率抬到 20 Hz 以上，
        // 滞后只剩不到一帧的移动量（0.5）加零阶保持的半步
        val lowPassLag = speed / (2 * PI * params.minCutoffHz)
        assertTrue("lag $lag", lag < 1.0)
        assertTrue(lag < lowPassLag / 4)
    }

    @Test
    fun `the result does not depend on the sample rate`() {
        val signal = { t: Double -> if (t < 0.5) 0f else 1f }
        val slow = OneEuroFilter(params)
        run(slow, rateHz = 50.0, seconds = 1.0, signal = signal)
        val fast = OneEuroFilter(params)
        run(fast, rateHz = 200.0, seconds = 1.0, signal = signal)
        val t = nanos(1.0)
        assertEquals(slow.state!!.at(t), fast.state!!.at(t), 0.02f)
    }

    @Test
    fun `when readings stop the output keeps going to the last reading`() {
        val filter = OneEuroFilter(params)
        filter.update(0f, nanos(0.0))
        // 「变了才报」：0.5 秒时跳到 1，之后再也没有读数
        val state = filter.update(1f, nanos(0.5))!!
        assertEquals(0f, state.value, 0f)
        assertFalse(state.isSettled(nanos(0.5)))
        val mid = state.at(nanos(0.55))
        assertTrue("mid $mid", mid > 0.1f && mid < 0.99f)
        assertEquals(1f, state.at(nanos(3.0)), 1e-4f)
        assertTrue(state.isSettled(nanos(10.0)))
        // 求值不改变状态；早于状态的时刻按状态时刻算
        assertEquals(mid, state.at(nanos(0.55)), 0f)
        assertEquals(0f, state.at(nanos(0.1)), 0f)
        // 推进后的状态在同一时刻给出同样的值
        assertEquals(mid, state.advancedTo(nanos(0.55)).value, 1e-4f)
    }

    @Test
    fun `angles wrap the short way round`() {
        val heading = OneEuroParams(
            minCutoffHz = 1f,
            beta = 0.05f,
            scale = FilterScale.Circular(360f),
            settleTolerance = 0.01f,
        )
        val filter = OneEuroFilter(heading)
        run(filter, rateHz = 60.0, seconds = 1.0) { 350f }
        // 从 350° 跳到 10°：沿 0° 转 20°，不绕 340° 的大圈，输出一直在 [0, 360) 里
        val out = run(filter, rateHz = 60.0, seconds = 2.0, start = 1.0) { 10f }
        assertTrue(out.all { it.third >= 350f || it.third <= 10f + 1e-3f })
        assertTrue(out.all { it.third >= 0f && it.third < 360f })
        assertEquals(10f, out.last().third, 0.05f)
        // 一直朝一个方向转（180°/s，好几圈）：内部的展开值不会越积越大，输出一直贴着输入。
        // 只用 1 Hz 的低通会落后约 29°
        val spin = run(OneEuroFilter(heading), rateHz = 60.0, seconds = 10.0) { ((it * 180.0) % 360.0).toFloat() }
        val worst = spin.filter { it.first >= 1.0 }.maxOf { abs(AngleMath.difference(it.second, it.third)) }
        assertTrue("worst $worst°", worst < 8f)
    }

    @Test
    fun `lux is filtered on a log scale`() {
        val lux = OneEuroParams(minCutoffHz = 1f, beta = 0.3f, scale = FilterScale.Log, settleTolerance = 5e-4f)
        val filter = OneEuroFilter(lux)
        run(filter, rateHz = 10.0, seconds = 1.0) { 100f }
        // 室内走到窗边：100 → 10000 lx，零点几秒就到（按对数算 90%）
        val out = run(filter, rateHz = 10.0, seconds = 2.0, start = 1.0) { 10_000f }
        val target = ln1p(10_000.0)
        val start = ln1p(100.0)
        val reached = out.first { (ln1p(it.third.toDouble()) - start) / (target - start) >= 0.9 }.first - 1.0
        assertTrue("90% after $reached s", reached <= 0.3)
        assertTrue(out.all { it.third >= 0f })
        // 负数按 0 算
        assertEquals(0f, OneEuroState.start(lux, -5f, 0L)!!.value, 0f)
    }

    @Test
    fun `non-finite readings are skipped`() {
        val filter = OneEuroFilter(params)
        assertNull(filter.update(Float.NaN, 0L))
        filter.update(1f, nanos(0.0))
        val s = filter.update(Float.POSITIVE_INFINITY, nanos(0.1))!!
        assertEquals(1f, s.value, 0f)
        assertEquals(nanos(0.1), s.timeNanos)
    }

    @Test
    fun `vector filter smooths each component and resets when the size changes`() {
        val filter = OneEuroVectorFilter(params, maxSize = 3)
        filter.update(floatArrayOf(0f, 0f, 9.8f, 123f), nanos(0.0))
        val s = filter.update(floatArrayOf(1f, 0f, 9.8f, 456f), nanos(0.5))!!
        assertEquals(3, s.size)
        assertEquals(1f, s.at(nanos(5.0))[0], 1e-3f)
        assertEquals(9.8f, s.at(nanos(5.0))[2], 1e-4f)
        // 有非有限值：整条不进滤波器
        val skipped = filter.update(floatArrayOf(Float.NaN, 5f, 5f), nanos(0.6))!!
        assertEquals(s.at(nanos(0.6))[1], skipped.value[1], 1e-6f)
        // 分量个数变了：从头开始
        val restarted = filter.update(floatArrayOf(7f, 8f), nanos(0.7))!!
        assertEquals(listOf(7f, 8f), restarted.value.toList())
    }

    @Test
    fun `trajectories can be mapped and held`() {
        val state = OneEuroState.start(params, 2f, 0L)!!.input(4f, nanos(0.1))
        val doubled = state.map { it * 2 }
        assertEquals(state.at(nanos(0.2)) * 2, doubled.at(nanos(0.2)), 0f)
        assertEquals(state.isSettled(nanos(0.2)), doubled.isSettled(nanos(0.2)))
        val held = Trajectory.constant(3f)
        assertEquals(3f, held.at(nanos(100.0)), 0f)
        assertTrue(held.isSettled(0L))
    }
}
