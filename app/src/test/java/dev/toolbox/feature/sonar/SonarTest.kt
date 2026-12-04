package dev.toolbox.feature.sonar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class SonarTest {

    private val rate = 48_000
    private val period = SonarMath.periodSamples(rate)

    /** 和 [SonarMath.chirp] 同一条连续时间的 chirp，可以放在小数采样位置上（模拟不是整数采样的延迟）。 */
    private fun chirpAt(t: Double, amplitude: Double): Double {
        val n = (SonarMath.CHIRP_SECONDS * rate).toInt()
        val length = (n - 1).toDouble() / rate
        if (t < 0 || t > length) return 0.0
        val k = (SonarMath.CHIRP_HIGH_HZ - SonarMath.CHIRP_LOW_HZ) / SonarMath.CHIRP_SECONDS
        val window = 0.5 - 0.5 * cos(2 * PI * t / length)
        return amplitude * window * sin(2 * PI * (SonarMath.CHIRP_LOW_HZ * t + k * t * t / 2))
    }

    /**
     * 合成的录音：从 [firstPing] 采样起每 P 一声，直达声幅度 [direct]，各回波 (延迟采样数, 幅度) 叠加，再加高斯白噪。
     */
    private fun recording(
        seconds: Double,
        firstPing: Double,
        direct: Double,
        echoes: List<Pair<Double, Double>>,
        noise: Double,
        seed: Int = 7,
    ): FloatArray {
        val n = (seconds * rate).toInt()
        val x = DoubleArray(n)
        val random = Random(seed)
        val chirpLen = SonarMath.CHIRP_SECONDS * rate + 2
        var start = firstPing
        while (start < n) {
            val arrivals = listOf(0.0 to direct) + echoes
            for ((delay, amp) in arrivals) {
                val s = start + delay
                val from = maxOf(0, s.toInt())
                val to = minOf(n, (s + chirpLen).toInt())
                for (i in from until to) x[i] += chirpAt((i - s) / rate, amp)
            }
            start += period
        }
        return FloatArray(n) { (x[it] + noise * random.nextGaussian()).toFloat() }
    }

    private fun Random.nextGaussian(): Double {
        // Box–Muller
        val u = nextDouble().coerceAtLeast(1e-12)
        val v = nextDouble()
        return kotlin.math.sqrt(-2 * kotlin.math.ln(u)) * cos(2 * PI * v)
    }

    private fun detect(x: FloatArray, chunk: Int = 960): List<PingResult> {
        val detector = EchoDetector(rate)
        val results = mutableListOf<PingResult>()
        var i = 0
        while (i < x.size) {
            results += detector.push(x.copyOfRange(i, minOf(x.size, i + chunk)))
            i += chunk
        }
        return results
    }

    // ── 互相关估计延迟 ──

    @Test
    fun `matched filter peaks where the chirp starts`() {
        val template = SonarMath.chirp(rate)
        val filter = MatchedFilter(template, 4_096)
        val x = FloatArray(4_096)
        template.copyInto(x, 1_000)
        val env = DoubleArray(4_096)
        filter.envelope(x, 0, env)
        val peak = (0 until 4_096 - template.size).maxBy { env[it] }
        assertEquals(1_000, peak)
        // 包络的峰值等于模板能量（解析信号的模）
        val energy = template.sumOf { it.toDouble() * it }
        assertEquals(energy, env[peak], energy * 0.02)
        // 和模板完全错开的地方是 0
        assertEquals(0.0, env[3_000], energy * 1e-6)
    }

    @Test
    fun `echo delay is estimated to a fraction of a sample`() {
        val speed = SonarMath.speedOfSound(20.0)
        val distance = 2.0
        val delaySamples = SonarMath.delayFor(distance, speed) * rate // ≈ 559.1
        val x = recording(
            seconds = 3.0,
            firstPing = 7_777.37,
            direct = 0.5,
            echoes = listOf(delaySamples to 0.02, delaySamples * 2 to 0.005),
            noise = 0.002,
        )
        val heard = detect(x).filter { it.heard }
        assertTrue("听到 ${heard.size} 声", heard.size >= 10)
        heard.forEach { r ->
            assertNotNull(r.delaySeconds)
            val d = r.delaySeconds!!
            assertEquals(delaySamples, d * rate, 0.3)
            assertEquals(distance, SonarMath.distance(d, speed), 0.005)
            assertTrue(r.snrDb!! > 20)
            val trace = r.trace!!
            assertEquals(SonarMath.TRACE_POINTS, trace.points.size)
            assertEquals(1f, trace.points.first(), 0.01f)
            assertEquals((delaySamples / (SonarMath.TRACE_SECONDS * rate)).toFloat(), trace.echoAt!!, 0.01f)
        }
    }

    @Test
    fun `near and far echoes inside the range are found`() {
        val speed = SonarMath.speedOfSound(20.0)
        for (distance in listOf(0.4, 1.0, 5.0)) {
            val delaySamples = SonarMath.delayFor(distance, speed) * rate
            val x = recording(2.0, firstPing = 1_234.5, direct = 0.5, echoes = listOf(delaySamples to 0.03), noise = 0.002)
            val heard = detect(x).filter { it.heard }
            assertTrue(heard.size >= 5)
            heard.forEach { assertEquals("$distance m", distance, SonarMath.distance(it.delaySeconds!!, speed), 0.01) }
        }
    }

    @Test
    fun `strongest echo wins over a weaker earlier one`() {
        val speed = SonarMath.speedOfSound(20.0)
        val near = SonarMath.delayFor(0.8, speed) * rate
        val far = SonarMath.delayFor(3.0, speed) * rate
        val x = recording(2.0, firstPing = 500.0, direct = 0.5, echoes = listOf(near to 0.01, far to 0.04), noise = 0.001)
        detect(x).filter { it.heard }.forEach {
            assertEquals(3.0, SonarMath.distance(it.delaySeconds!!, speed), 0.01)
        }
    }

    @Test
    fun `direct sound without an echo reports no distance`() {
        val x = recording(2.0, firstPing = 3_000.0, direct = 0.5, echoes = emptyList(), noise = 0.002)
        val results = detect(x)
        assertTrue(results.count { it.heard } >= 5)
        results.forEach {
            assertNull(it.delaySeconds)
            assertNull(it.snrDb)
        }
    }

    @Test
    fun `noise or silence alone is not taken for our own ping`() {
        val noise = recording(2.0, firstPing = 1e9, direct = 0.0, echoes = emptyList(), noise = 0.01)
        val results = detect(noise)
        assertTrue(results.isNotEmpty())
        assertTrue(results.none { it.heard })
        assertTrue(detect(FloatArray(2 * rate)).none { it.heard })
    }

    @Test
    fun `generator pings through a delayed path are measured end to end`() {
        // 扬声器 → 麦克风之间有一段未知的延迟（这里 3 171 个采样），回波再晚 600 个采样
        val gen = PingGenerator(rate)
        val played = FloatArray(3 * rate)
        val buf = FloatArray(256)
        var done = 0
        while (done < played.size) {
            val n = minOf(buf.size, played.size - done)
            gen.render(buf, n, done.toLong())
            buf.copyInto(played, done, 0, n)
            done += n
        }
        val latency = 3_171
        val echo = 600
        val random = Random(11)
        val mic = FloatArray(played.size) { i ->
            val d = if (i >= latency) played[i - latency] * 0.8f else 0f
            val e = if (i >= latency + echo) played[i - latency - echo] * 0.05f else 0f
            d + e + 0.001f * random.nextGaussian().toFloat()
        }
        val heard = detect(mic, chunk = 1_024).filter { it.heard }
        assertTrue(heard.size >= 8)
        heard.forEach { assertEquals(echo.toDouble(), it.delaySeconds!! * rate, 0.2) }
    }

    // ── 发声 ──

    @Test
    fun `ping generator places chirps on the schedule and stops after the count`() {
        val gen = PingGenerator(rate, pings = 3)
        val x = FloatArray(rate)
        val buf = FloatArray(192)
        var done = 0
        while (done < x.size) {
            val n = minOf(buf.size, x.size - done)
            gen.render(buf, n, done.toLong())
            buf.copyInto(x, done, 0, n)
            done += n
        }
        val chirp = SonarMath.chirp(rate, SonarMath.CHIRP_AMPLITUDE)
        val starts = (0 until 3).map { gen.frameOf(it).toInt() }
        assertEquals(listOf(4_800, 4_800 + period, 4_800 + 2 * period), starts)
        starts.forEach { assertArrayEquals(chirp, x.copyOfRange(it, it + chirp.size), 0f) }
        // 其余全是静音（包括第 3 声之后）
        val loud = x.indices.filter { x[it] != 0f }
        assertTrue(loud.all { i -> starts.any { i in it until it + chirp.size } })
        assertTrue(x.all { abs(it) <= SonarMath.CHIRP_AMPLITUDE.toFloat() })
    }

    @Test
    fun `chirp is windowed and sweeps upward`() {
        val c = SonarMath.chirp(rate)
        assertEquals(240, c.size)
        assertEquals(0f, c.first(), 1e-6f)
        assertEquals(0f, c.last(), 1e-3f)
        // 前一段的过零比后一段稀：频率在升高
        fun crossings(from: Int, to: Int) = (from + 1 until to).count { (c[it - 1] < 0f) != (c[it] < 0f) }
        assertTrue(crossings(20, 80) < crossings(160, 220))
    }

    // ── 换算和格式 ──

    @Test
    fun `speed of sound and distance`() {
        assertEquals(343.42, SonarMath.speedOfSound(20.0), 0.01)
        assertEquals(331.3, SonarMath.speedOfSound(0.0), 1e-9)
        assertEquals(1.7171, SonarMath.distance(0.01, 343.42), 1e-4)
        assertEquals(0.01, SonarMath.delayFor(1.7171, 343.42), 1e-6)
        // 找回波的范围覆盖 0.25–6 m（任何气温）
        assertTrue(SonarMath.minLagSamples(rate) <= SonarMath.delayFor(0.25, SonarMath.speedOfSound(-10.0)) * rate)
        assertTrue(SonarMath.maxLagSamples(rate) >= SonarMath.delayFor(6.0, SonarMath.speedOfSound(40.0)) * rate)
    }

    @Test
    fun `peak interpolation and median`() {
        // y = −(x − 0.3)²，在 −1、0、1 处取样
        assertEquals(0.3, SonarMath.parabolicOffset(-1.69, -0.09, -0.49), 1e-9)
        assertEquals(0.0, SonarMath.parabolicOffset(1.0, 1.0, 1.0), 0.0)
        assertEquals(2.0, SonarMath.median(doubleArrayOf(5.0, 1.0, 2.0), 0, 3), 0.0)
        assertEquals(2.5, SonarMath.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 0.0)
        assertNull(SonarMath.median(emptyList()))
        assertEquals(1024, SonarMath.nextPowerOfTwo(1000))
        assertEquals(1024, SonarMath.nextPowerOfTwo(1024))
    }

    @Test
    fun `formats`() {
        assertEquals("2.37", SonarMath.formatDistance(2.3712))
        assertEquals("2.37 m", SonarMath.formatDistanceWithUnit(2.3712))
        assertNull(SonarMath.formatDistance(null))
        assertEquals("13.8", SonarMath.formatDelayMillis(0.01381))
        assertEquals("343 m/s", SonarMath.formatSpeed(343.42))
        assertEquals("14 dB", SonarMath.formatSnr(14.2))
        assertEquals("−5 °C", SonarMath.formatTemp(-5))
        assertEquals("20 °C", SonarMath.formatTemp(20))
    }

    // ── 录音断档 ──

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

    @Test
    fun `ui state derives distance and status`() {
        val idle = SonarUiState()
        assertEquals(SonarStatus.READY, idle.status)
        assertNull(idle.distance)
        val measuring = SonarUiState(
            tempC = 20,
            measure = SonarMeasure(
                mode = SonarMode.CONTINUOUS,
                lastPing = PingResult(heard = true, delaySeconds = 0.01, snrDb = 15.0),
                delaySeconds = 0.01,
                recent = listOf(0.01, 0.011, 0.009),
            ),
        )
        assertEquals(SonarStatus.MEASURING, measuring.status)
        assertEquals(1.7171, measuring.distance!!, 1e-4)
        assertEquals(1.7171, measuring.recentMedian!!, 1e-4)
        // 改气温立即重算
        assertEquals(SonarMath.distance(0.01, SonarMath.speedOfSound(0.0)), measuring.copy(tempC = 0).distance!!, 1e-9)
        assertEquals(SonarStatus.STARTING, SonarUiState(measure = SonarMeasure(mode = SonarMode.SINGLE)).status)
        assertEquals(SonarStatus.NOT_HEARD, SonarUiState(measure = SonarMeasure(lastPing = PingResult(heard = false))).status)
        assertEquals(
            SonarStatus.NO_ECHO,
            SonarUiState(measure = SonarMeasure(mode = SonarMode.CONTINUOUS, lastPing = PingResult(heard = true))).status,
        )
        assertEquals(
            SonarStatus.LAST_RESULT,
            SonarUiState(measure = SonarMeasure(lastPing = PingResult(heard = true, delaySeconds = 0.01), delaySeconds = 0.01)).status,
        )
    }
}
