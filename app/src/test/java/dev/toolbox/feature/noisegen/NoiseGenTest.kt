package dev.toolbox.feature.noisegen

import dev.toolbox.feature.sound.PowerSpectrum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

class NoiseGenTest {

    private val rate = 48_000

    private fun render(gen: NoiseGenerator, frames: Int, startFrame: Long = 0, block: Int = 256): FloatArray {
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

    private fun noise(kind: NoiseKind, frames: Int): FloatArray {
        val gen = NoiseGenerator(rate).apply { this.kind = kind }
        // 跳过开头：滤波器从零起步、换类型的交叉淡变
        return render(gen, frames + 9_600).copyOfRange(9_600, frames + 9_600)
    }

    /** Welch 平均功率谱（Hann 窗、不重叠），每倍频程一段求和，返回各倍频程中心频率处的分贝。 */
    private fun octaveBandsDb(x: FloatArray, centers: List<Double>): List<Double> {
        val size = 8_192
        val spectrum = PowerSpectrum(size)
        val sum = DoubleArray(size / 2)
        val out = DoubleArray(size / 2)
        var segments = 0
        var start = 0
        while (start + size <= x.size) {
            spectrum.compute(x.copyOfRange(start, start + size), out)
            for (k in sum.indices) sum[k] += out[k]
            segments++
            start += size
        }
        val binHz = rate.toDouble() / size
        return centers.map { fc ->
            val lo = fc / sqrt(2.0)
            val hi = fc * sqrt(2.0)
            var p = 0.0
            for (k in sum.indices) {
                val f = k * binHz
                if (f >= lo && f < hi) p += sum[k] / segments
            }
            10 * log10(p)
        }
    }

    /** 最小二乘斜率：每倍频程多少 dB。 */
    private fun slopePerOctave(centers: List<Double>, db: List<Double>): Double {
        val xs = centers.map { ln(it) / ln(2.0) }
        val mx = xs.average()
        val my = db.average()
        val num = xs.indices.sumOf { (xs[it] - mx) * (db[it] - my) }
        val den = xs.sumOf { (it - mx) * (it - mx) }
        return num / den
    }

    private val centers = listOf(125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0)

    // ── 频谱斜率 ──
    // 每倍频程的总功率：白噪每升一个倍频程 +3 dB（带宽翻倍），粉噪不变，布朗噪 −3 dB。
    // 换成谱密度就是 0、−3、−6 dB/倍频程。

    @Test
    fun `white noise spectrum is flat`() {
        val slope = slopePerOctave(centers, octaveBandsDb(noise(NoiseKind.WHITE, 1 shl 20), centers)) - 3.01
        assertEquals(0.0, slope, 0.5)
    }

    @Test
    fun `pink noise falls 3 dB per octave`() {
        val slope = slopePerOctave(centers, octaveBandsDb(noise(NoiseKind.PINK, 1 shl 20), centers)) - 3.01
        assertEquals(-3.01, slope, 0.5)
    }

    @Test
    fun `brown noise falls 6 dB per octave`() {
        val slope = slopePerOctave(centers, octaveBandsDb(noise(NoiseKind.BROWN, 1 shl 20), centers)) - 3.01
        assertEquals(-6.02, slope, 0.5)
    }

    @Test
    fun `pink bands stay within a dB of a straight line`() {
        val db = octaveBandsDb(noise(NoiseKind.PINK, 1 shl 20), centers)
        val mean = db.average()
        // 每倍频程功率相同：各段和平均值的差都在 ±1 dB 内
        db.forEach { assertEquals(mean, it, 1.0) }
    }

    @Test
    fun `all noise kinds and the sweep have the same rms`() {
        for (kind in NoiseKind.entries) {
            val x = noise(kind, 1 shl 20)
            val rms = sqrt(x.sumOf { it.toDouble() * it } / x.size)
            assertEquals(kind.name, NoiseGenerator.TARGET_RMS, rms, NoiseGenerator.TARGET_RMS * 0.1)
            // 白噪和扫频的峰值有界；粉噪、布朗噪近似高斯，4σ 以上（满幅）极少
            val over = x.count { abs(it) > 1f }.toDouble() / x.size
            if (kind == NoiseKind.WHITE || kind == NoiseKind.SWEEP) assertEquals(kind.name, 0.0, over, 0.0)
            assertTrue(kind.name, over < 1e-3)
        }
    }

    @Test
    fun `same seed gives the same noise`() {
        val a = NoiseGenerator(rate, seed = 42).let { render(it, 1_000) }
        val b = NoiseGenerator(rate, seed = 42).let { render(it, 1_000) }
        assertTrue(a.contentEquals(b))
    }

    // ── 扫频 ──

    @Test
    fun `sweep plan maps progress to frequency`() {
        val log = SweepPlan(startFrame = 1_000, durationFrames = 48_000, mode = SweepMode.LOG)
        assertEquals(20.0, log.frequencyAt(1_000), 1e-9)
        assertEquals(20.0, log.frequencyAt(0), 1e-9)
        assertEquals(sqrt(20.0 * 20_000.0), log.frequencyAt(1_000 + 24_000), 1e-6)
        // 扫完从头再来
        assertEquals(20.0, log.frequencyAt(1_000 + 48_000), 1e-9)
        assertEquals(0.25, log.progressAt(1_000 + 48_000 + 12_000), 1e-12)

        val linear = SweepPlan(startFrame = 0, durationFrames = 48_000, mode = SweepMode.LINEAR)
        assertEquals(10_010.0, linear.frequencyAt(24_000), 1e-6)
        assertEquals(20.0 + 19_980.0 / 4, linear.frequencyAt(12_000), 1e-6)
    }

    @Test
    fun `sweep instantaneous frequency follows the plan`() {
        for (mode in SweepMode.entries) {
            val gen = NoiseGenerator(rate).apply {
                kind = NoiseKind.SWEEP
                sweep = SweepSettings(mode, seconds = 10)
            }
            val x = render(gen, 10 * rate)
            val plan = gen.plan!!
            // 开头 20 ms 是从默认的白噪交叉淡变过来的，跳过
            val crossings = buildList {
                for (i in 2_000 until x.size) if (x[i - 1] < 0f && x[i] >= 0f) add(i - 1 + x[i - 1] / (x[i - 1] - x[i]).toDouble())
            }
            // 每 8 个周期一段：段内的周期数 / 时长 = 段内瞬时频率的平均值
            var checked = 0
            var i = 0
            while (i + 8 < crossings.size) {
                val a = crossings[i]
                val b = crossings[i + 8]
                val measured = 8 / ((b - a) / rate)
                var expected = 0.0
                var n = 0
                for (f in kotlin.math.ceil(a).toLong()..kotlin.math.floor(b).toLong()) {
                    expected += plan.frequencyAt(f)
                    n++
                }
                expected /= n
                if (expected < 10_000.0) {
                    assertEquals("$mode @ ${a.toLong()}", expected, measured, expected * 0.01)
                    checked++
                }
                i += 8
            }
            assertTrue(checked > 50)
        }
    }

    @Test
    fun `changing sweep settings restarts without a phase jump`() {
        val amplitude = NoiseGenerator.TARGET_RMS * sqrt(2.0)
        val gen = NoiseGenerator(rate).apply {
            kind = NoiseKind.SWEEP
            sweep = SweepSettings(SweepMode.LOG, seconds = 10)
        }
        val before = render(gen, 2 * rate)
        // 2 s 时约 80 Hz；换成线性后从 20 Hz 重新扫
        gen.sweep = SweepSettings(SweepMode.LINEAR, seconds = 10)
        // 线性扫频每秒走约 2 kHz：只看换之后的 20 ms（到 60 Hz 左右）
        val after = render(gen, 960, startFrame = 2L * rate)
        assertEquals(2L * rate, gen.plan!!.startFrame)
        assertEquals(SweepMode.LINEAR, gen.plan!!.mode)
        val joined = before + after
        val bound = 2 * PI * 100.0 / rate * amplitude
        for (k in before.size - 4_800 until joined.size) {
            assertTrue("跳变在 $k", abs(joined[k] - joined[k - 1]) <= bound)
        }
    }

    @Test
    fun `a new playback restarts the sweep from frame 0`() {
        val gen = NoiseGenerator(rate).apply { sweep = SweepSettings(SweepMode.LOG, seconds = 10) }
        // 先放白噪，10 s 时切到扫频，再放 1 s 后停止
        render(gen, 10 * rate)
        gen.kind = NoiseKind.SWEEP
        render(gen, rate, startFrame = 10L * rate)
        assertEquals(10L * rate, gen.plan!!.startFrame)
        // 再放一次：帧号从 0 重新数，这一轮扫频也从第 0 帧起
        render(gen, 2 * rate)
        assertEquals(0L, gen.plan!!.startFrame)
        // 2 s 时对数扫频（10 s 一轮）在 20 Hz × 1000^0.2 ≈ 80 Hz，不是卡在 20 Hz
        assertEquals(20.0 * Math.pow(1000.0, 0.2), gen.plan!!.frequencyAt(2L * rate), 1e-6)
    }

    // ── 理论谱形和格式 ──

    @Test
    fun `theoretical densities and bars`() {
        assertEquals(0.0, NoiseMath.densityDb(NoiseKind.WHITE, 1_000.0)!!, 1e-9)
        assertEquals(
            -3.01,
            NoiseMath.densityDb(NoiseKind.PINK, 2_000.0)!! - NoiseMath.densityDb(NoiseKind.PINK, 1_000.0)!!,
            0.01,
        )
        assertEquals(
            -6.02,
            NoiseMath.densityDb(NoiseKind.BROWN, 2_000.0)!! - NoiseMath.densityDb(NoiseKind.BROWN, 1_000.0)!!,
            0.01,
        )
        assertNull(NoiseMath.densityDb(NoiseKind.SWEEP, 1_000.0))
        assertEquals(0, NoiseMath.barIndex(20.0))
        assertEquals(NoiseMath.BARS - 1, NoiseMath.barIndex(20_000.0))
        assertEquals(-1, NoiseMath.barIndex(19.0))
        val pink = NoiseMath.barHeights(NoiseKind.PINK)
        for (i in 1 until pink.size) assertTrue(pink[i] <= pink[i - 1])
        assertEquals("1.2 kHz", NoiseMath.formatHz(1_234.0))
        assertEquals("345 Hz", NoiseMath.formatHz(345.4))
        assertEquals(1, NoiseMath.stepSweepSeconds(1, up = false))
        assertEquals(60, NoiseMath.stepSweepSeconds(60, up = true))
    }
}
