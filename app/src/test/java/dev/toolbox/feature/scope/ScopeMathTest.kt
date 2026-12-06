package dev.toolbox.feature.scope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** [ScopeMath]：上升沿、触发后的波形、峰峰值、RMS、频率、量程，全部用合成信号。 */
class ScopeMathTest {

    private val rate = 48_000
    private val bufferSize = (ScopeMath.BUFFER_SECONDS * rate).toInt()

    private fun sine(hz: Double, amplitude: Double = 0.5, phase: Double = 0.0, dc: Double = 0.0, n: Int = bufferSize) =
        FloatArray(n) { (dc + amplitude * sin(2 * PI * hz * it / rate + phase)).toFloat() }

    private fun crossings(x: FloatArray, hysteresis: Double = 0.1): DoubleArray {
        val out = DoubleArray(x.size)
        val n = ScopeMath.risingCrossings(x, x.size, 0.0, hysteresis, out)
        return out.copyOf(n)
    }

    @Test
    fun `rising crossings of a sine land on whole periods with sub-sample accuracy`() {
        // 1 kHz：一个周期 48 个采样；从 0 相位开始，第一个上升沿要先低于回差才算，所以在第 48 个采样
        val c = crossings(sine(1000.0))
        assertEquals(199, c.size)
        for ((k, t) in c.withIndex()) assertEquals(48.0 * (k + 1), t, 1e-3)
    }

    @Test
    fun `crossings between samples are interpolated`() {
        // 441.3 Hz：周期 108.77… 个采样，不是整数
        val period = rate / 441.3
        val c = crossings(sine(441.3))
        for (k in 1 until c.size) assertEquals(period, c[k] - c[k - 1], 1e-3)
    }

    @Test
    fun `hysteresis ignores noise riding on the edge`() {
        val random = Random(7)
        val x = sine(500.0).also { for (i in it.indices) it[i] += (random.nextFloat() - 0.5f) * 0.05f }
        val c = crossings(x, hysteresis = 0.2 * 0.5)
        // 0.2 秒 100 个周期；第一个周期等回差准备好
        assertTrue("上升沿 ${c.size} 个", c.size in 99..100)
    }

    @Test
    fun `frequency from crossings is accurate for sine, square and sawtooth`() {
        assertEquals(441.3, freqOf(sine(441.3))!!, 441.3 * 1e-4)
        assertEquals(50.0, freqOf(sine(50.0))!!, 50.0 * 1e-4)
        assertEquals(12_000.0, freqOf(sine(12_000.0))!!, 12_000.0 * 1e-3)
        val square = FloatArray(bufferSize) { if (sin(2 * PI * 300.0 * it / rate) >= 0) 0.4f else -0.4f }
        assertEquals(300.0, freqOf(square)!!, 300.0 * 2e-3)
        val saw = FloatArray(bufferSize) { (((it * 700.0 / rate) % 1.0) - 0.5).toFloat() }
        // 锯齿波每个周期只有一次从下往上越过平均值（陡降那一下是下降沿）
        assertEquals(700.0, freqOf(saw)!!, 700.0 * 2e-3)
    }

    private fun freqOf(x: FloatArray): Double? = ScopeMath.analyze(x, x.size, rate, Timebase.MS_5)?.frequencyHz

    @Test
    fun `too few or irregular crossings give no frequency`() {
        // 10 Hz：0.2 秒里只有两个周期
        assertNull(freqOf(sine(10.0)))
        val random = Random(11)
        val noise = FloatArray(bufferSize) { random.nextFloat() - 0.5f }
        assertNull(freqOf(noise))
        assertNull(ScopeMath.frequencyFromCrossings(doubleArrayOf(0.0, 100.0), 2, rate))
        assertNull(ScopeMath.frequencyFromCrossings(doubleArrayOf(0.0, 100.0, 160.0, 260.0), 4, rate))
    }

    @Test
    fun `triggered trace always starts at the same phase`() {
        // 同一个 441.3 Hz 的音，缓冲从不同的相位开始：触发后的波形应该一样。
        // 用 1 ms / 格（每个点不到一个采样，纯插值）看触发点本身准不准；更长的时基每个点取几个采样的包络，
        // 陡的地方上下沿会随采样落点差一个采样的斜率，那是画法，不是触发抖动
        val reference = ScopeMath.analyze(sine(441.3), bufferSize, rate, Timebase.MS_1)!!
        assertTrue(reference.triggered)
        for (phase in listOf(0.7, 2.1, 3.3, 5.9)) {
            val s = ScopeMath.analyze(sine(441.3, phase = phase), bufferSize, rate, Timebase.MS_1)!!
            assertTrue(s.triggered)
            var worst = 0f
            for (k in 0 until s.trace.size) worst = maxOf(worst, abs(s.trace.max[k] - reference.trace.max[k]))
            // 缓冲里不是整数个周期，均值（触发电平）随相位差一点点，波形差不到幅度的 2%；不触发的话会差到整个幅度
            assertTrue("相位 $phase 时波形差 $worst", worst < 0.01f)
        }
        // 从上升沿开始：第一个点在 0 附近，接着往上走
        assertEquals(0f, reference.trace.min[0], 0.002f)
        assertTrue(reference.trace.max[3] > reference.trace.max[0])
    }

    @Test
    fun `trace removes dc and keeps the full window`() {
        val s = ScopeMath.analyze(sine(1000.0, amplitude = 0.3, dc = 0.25), bufferSize, rate, Timebase.MS_1)!!
        assertTrue(s.triggered)
        assertEquals(ScopeMath.TRACE_POINTS, s.trace.size)
        assertEquals(0.3f, s.trace.peakAbs(), 0.003f)
        // 4 ms 的窗口里正好 4 个周期：最后一个点又回到起点的相位
        assertEquals(s.trace.max[0], s.trace.max[s.trace.size - 1], 0.01f)
    }

    @Test
    fun `peak to peak and rms of a sine`() {
        val s = ScopeMath.analyze(sine(220.0, amplitude = 0.5), bufferSize, rate, Timebase.MS_5)!!
        assertEquals(1.0f, s.peakToPeak, 0.005f)
        // 正弦的均方 = A² / 2
        assertEquals(0.125, s.meanSquare, 0.002)
        assertEquals(10 * log10(0.125), ScopeMath.meanSquareToDbfs(s.meanSquare).toDouble(), 0.1)
        assertEquals(0.5 / sqrt(2.0), ScopeMath.rms(s.meanSquare), 0.002)
    }

    @Test
    fun `envelope keeps spikes when the window has more samples than points`() {
        // 5 kHz、80 ms：3840 个采样画 400 个点，每个点覆盖约一个周期。只抽点的话每个点只有一个值，
        // 落在周期里的哪儿都有可能；取包络后每个点上下都接近幅度
        val s = ScopeMath.analyze(sine(5000.0, amplitude = 0.5), bufferSize, rate, Timebase.MS_20)!!
        val inner = 1 until s.trace.size - 1
        assertTrue(inner.all { s.trace.max[it] > 0.4f && s.trace.min[it] < -0.4f })
        // 一个孤立的尖峰也留在包络里
        val x = FloatArray(bufferSize) { if (it == bufferSize - 1000) 0.8f else 0f }
        val spike = ScopeMath.analyze(x, bufferSize, rate, Timebase.MS_20)!!
        assertTrue(spike.trace.peakAbs() > 0.79f)
        assertEquals(0.8f, spike.peakToPeak, 1e-4f)
    }

    @Test
    fun `silence free-runs with a flat trace`() {
        val s = ScopeMath.analyze(FloatArray(bufferSize), bufferSize, rate, Timebase.MS_5)!!
        assertFalse(s.triggered)
        assertEquals(0f, s.peakToPeak, 0f)
        assertNull(s.frequencyHz)
        assertEquals(0f, s.trace.peakAbs(), 0f)
    }

    @Test
    fun `buffer shorter than the window gives nothing`() {
        val x = sine(1000.0, n = 3000)
        assertNull(ScopeMath.analyze(x, x.size, rate, Timebase.MS_20))
        assertNotNull(ScopeMath.analyze(x, x.size, rate, Timebase.MS_5))
    }

    @Test
    fun `untriggerable signal shows the latest window`() {
        // 一直往下的斜坡：没有上升沿
        val x = FloatArray(bufferSize) { 0.5f - it.toFloat() / bufferSize }
        val s = ScopeMath.analyze(x, bufferSize, rate, Timebase.MS_5)!!
        assertFalse(s.triggered)
        // 最后一个点是缓冲里最新的采样（去掉直流后）
        val mean = x.average().toFloat()
        assertEquals(x.last() - mean, s.trace.min.last(), 1e-4f)
    }

    @Test
    fun `scale fits the trace with a margin`() {
        assertEquals(0.5f, ScopeMath.fitScale(0.5f), 0f)
        assertEquals(0.2f, ScopeMath.fitScale(0.3f), 0f)
        // 0.1 FS / 格放得下 ±0.18（两格的 90%）
        assertEquals(0.1f, ScopeMath.fitScale(0.17f), 0f)
        assertEquals(0.2f, ScopeMath.fitScale(0.19f), 0f)
        // 满幅正弦（峰 1 FS）放不进 0.5 FS / 格（±0.9），用 1 FS / 格
        assertEquals(1f, ScopeMath.fitScale(0.91f), 0f)
        assertEquals(1f, ScopeMath.fitScale(1.0f), 0f)
        // 满幅又带直流偏置，去掉直流后峰值 1.6 FS 也放得下（±1.8）
        assertEquals(1f, ScopeMath.fitScale(1.6f), 0f)
        assertEquals(0.0001f, ScopeMath.fitScale(0f), 0f)
        assertEquals("1", ScopeMath.formatScale(1f))
    }

    @Test
    fun `scale grows at once and shrinks only after a while`() {
        val t = ScaleTracker()
        assertEquals(0.2f, t.update(0.3f, 0.02), 0f)
        assertEquals(0.5f, t.update(0.6f, 0.02), 0f)
        // 声音变小：0.5 秒还不换，0.7 秒时已经换了
        repeat(25) { assertEquals(0.5f, t.update(0.05f, 0.02), 0f) }
        val later = (1..10).map { t.update(0.05f, 0.02) }
        assertEquals(0.5f, later.first(), 0f)
        assertEquals(0.05f, later.last(), 0f)
        // 中途又大回来，计时清零
        val u = ScaleTracker()
        u.update(0.6f, 0.02)
        repeat(20) { u.update(0.05f, 0.02) }
        u.update(0.6f, 0.02)
        repeat(20) { assertEquals(0.5f, u.update(0.05f, 0.02), 0f) }
    }

    @Test
    fun `axis labels mark the edges and grid lines from top to bottom`() {
        // 0.05 FS / 格：上沿 +0.10，第一条横格线 +0.05，中线 0，往下对称
        assertEquals(listOf("+0.10", "+0.05", "0", "−0.05", "−0.10"), ScopeMath.axisLabels(0.05f))
        assertEquals(listOf("+0.2", "+0.1", "0", "−0.1", "−0.2"), ScopeMath.axisLabels(0.1f))
        assertEquals(listOf("+1.0", "+0.5", "0", "−0.5", "−1.0"), ScopeMath.axisLabels(0.5f))
        assertEquals(listOf("+2", "+1", "0", "−1", "−2"), ScopeMath.axisLabels(1f))
        assertEquals(listOf("+0.0010", "+0.0005", "0", "−0.0005", "−0.0010"), ScopeMath.axisLabels(0.0005f))
        assertEquals(listOf("+0.0002", "+0.0001", "0", "−0.0001", "−0.0002"), ScopeMath.axisLabels(0.0001f))
        // 不在档位里的量程按四位小数
        assertEquals(listOf("+0.0600", "+0.0300", "0", "−0.0300", "−0.0600"), ScopeMath.axisLabels(0.03f))
    }

    @Test
    fun `axis labels agree with every scale step`() {
        val half = ScopeMath.DIVISIONS_Y / 2
        for (s in ScopeMath.SCALE_STEPS) {
            val labels = ScopeMath.axisLabels(s)
            assertEquals(ScopeMath.DIVISIONS_Y + 1, labels.size)
            assertEquals("0", labels[half])
            // 第一条横格线上的刻度就是量程本身，和下面「每格多少 FS」的写法一致
            assertEquals("+" + ScopeMath.formatScale(s), labels[half - 1])
            for ((i, text) in labels.withIndex()) {
                val k = half - i
                assertEquals(text, k * s.toDouble(), text.replace('−', '-').toDouble(), s * 1e-3)
                // 上下对称，只差符号；负号是 U+2212，不是连字符
                if (k > 0) assertEquals("−" + text.removePrefix("+"), labels[ScopeMath.DIVISIONS_Y - i])
                assertFalse(text, text.contains('-'))
            }
            // 同一组刻度的小数位数一样，上下排时小数点对齐
            val decimals = labels.filter { it != "0" }.map { it.substringAfter('.', "").length }.toSet()
            assertEquals(labels.toString(), 1, decimals.size)
        }
    }

    @Test
    fun `axis labels change with the auto range`() {
        val t = ScaleTracker()
        assertEquals("+0.4", ScopeMath.axisLabels(t.update(0.3f, 0.02)).first())
        // 声音变大立即换大一档，刻度跟着变
        assertEquals("+1.0", ScopeMath.axisLabels(t.update(0.6f, 0.02)).first())
        // 变小要等一会儿才换回去
        assertEquals("+1.0", ScopeMath.axisLabels(t.update(0.05f, 0.02)).first())
        repeat(40) { t.update(0.05f, 0.02) }
        assertEquals("+0.10", ScopeMath.axisLabels(t.scale).first())
    }

    @Test
    fun `formatting`() {
        assertEquals("0.05", ScopeMath.formatScale(0.05f))
        assertEquals("0.0002", ScopeMath.formatScale(0.0002f))
        assertEquals("0.84", ScopeMath.formatPeakToPeak(0.8412f))
        assertEquals("0.012", ScopeMath.formatPeakToPeak(0.0123f))
        assertEquals("0.0007", ScopeMath.formatPeakToPeak(0.00071f))
        assertEquals("−12.3", ScopeMath.formatDb(-12.34f))
        assertEquals("0.0", ScopeMath.formatDb(0f))
        assertEquals("55.3" to false, ScopeMath.formatFrequency(55.31))
        assertEquals("441" to false, ScopeMath.formatFrequency(441.3))
        assertEquals("1.23" to true, ScopeMath.formatFrequency(1234.0))
        assertEquals("12.3" to true, ScopeMath.formatFrequency(12_345.0))
        assertEquals(-120f, ScopeMath.meanSquareToDbfs(0.0), 0f)
        assertEquals(0f, ScopeMath.meanSquareToDbfs(1.0), 1e-6f)
    }
}
