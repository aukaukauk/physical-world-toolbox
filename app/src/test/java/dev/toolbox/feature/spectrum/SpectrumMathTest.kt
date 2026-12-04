package dev.toolbox.feature.spectrum

import dev.toolbox.feature.sound.PowerSpectrum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

/** [SpectrumMath]：频段、峰值频率和电平、坐标、格式化。FFT 用合成的正弦、谐波。 */
class SpectrumMathTest {

    private val rate = 48_000
    private val binHz = SpectrumMath.binHz(rate)
    private val power = PowerSpectrum(SpectrumMath.FFT_SIZE)

    private fun spectrumOf(signal: (Int) -> Double): DoubleArray =
        power.compute(FloatArray(SpectrumMath.FFT_SIZE) { signal(it).toFloat() })

    private fun sine(hz: Double, amplitude: Double, phase: Double = 0.3) =
        spectrumOf { amplitude * sin(2 * PI * hz * it / rate + phase) }

    @Test
    fun `log and linear band edges cover the range`() {
        val log = SpectrumMath.bandEdges(FrequencyAxis.LOG, 24_000f)
        assertEquals(SpectrumMath.BANDS + 1, log.size)
        assertEquals(20f, log.first(), 1e-3f)
        assertEquals(24_000f, log.last(), 0.5f)
        // 每段的比例一样
        val ratio = log[1] / log[0]
        for (i in 1 until log.size) assertEquals(ratio, log[i] / log[i - 1], 1e-3f)
        val linear = SpectrumMath.bandEdges(FrequencyAxis.LINEAR, 24_000f)
        assertEquals(0f, linear.first(), 0f)
        assertEquals(600f, linear[1], 1e-3f)
        assertEquals(24_000f, linear.last(), 1e-2f)
    }

    @Test
    fun `peak frequency of a sine is within a hertz`() {
        for (hz in listOf(100.0, 440.0, 1000.0, 1005.86, 3333.3, 12_000.0, 19_876.5)) {
            val peak = SpectrumMath.findPeak(sine(hz, 0.2), binHz)!!
            assertTrue("$hz Hz 测得 ${peak.frequencyHz}", abs(peak.frequencyHz - hz) < 1.0)
        }
    }

    @Test
    fun `peak level is the tone's mean square wherever it falls between bins`() {
        for (hz in listOf(440.0, 1000.0, 1005.86, 7031.25)) {
            for (amplitude in listOf(0.5, 0.01)) {
                val peak = SpectrumMath.findPeak(sine(hz, amplitude), binHz)!!
                val expected = 10 * log10(amplitude * amplitude / 2)
                assertEquals("$hz Hz, A = $amplitude", expected, SpectrumMath.levelDb(peak.meanSquare, 0f).toDouble(), 0.1)
            }
        }
        // 偏移直接加上去
        val peak = SpectrumMath.findPeak(sine(1000.0, 0.1), binHz)!!
        assertEquals(10 * log10(0.005) + 112.35, SpectrumMath.levelDb(peak.meanSquare, 112.35f).toDouble(), 0.1)
    }

    @Test
    fun `harmonics peak at the fundamental`() {
        // 锯齿波：n 次谐波幅度 1/n
        val p = spectrumOf { i -> (1..10).sumOf { n -> 0.2 / n * sin(2 * PI * 220.0 * n * i / rate) } }
        assertEquals(220f, SpectrumMath.findPeak(p, binHz)!!.frequencyHz, 1f)
    }

    @Test
    fun `peak search skips dc and very low bins`() {
        val p = DoubleArray(SpectrumMath.FFT_SIZE / 2) { 1e-10 }
        p[0] = 1.0
        p[1] = 0.5
        p[50] = 1e-4
        p[49] = 2e-5
        p[51] = 2e-5
        val peak = SpectrumMath.findPeak(p, binHz)!!
        assertEquals(50 * binHz, peak.frequencyHz, 0.01f)
        assertNull(SpectrumMath.findPeak(DoubleArray(2048), binHz))
    }

    @Test
    fun `smoothing coefficient`() {
        assertEquals(1 - exp(-0.2), SpectrumMath.smoothing(0.02, 0.1), 1e-12)
        assertEquals(1.0, SpectrumMath.smoothing(0.02, 0.0), 0.0)
    }

    @Test
    fun `positions and bands`() {
        assertEquals(0f, SpectrumMath.position(20f, FrequencyAxis.LOG, 24_000f), 0f)
        assertEquals(1f, SpectrumMath.position(24_000f, FrequencyAxis.LOG, 24_000f), 1e-6f)
        assertEquals((ln(100.0) / ln(1200.0)).toFloat(), SpectrumMath.position(2_000f, FrequencyAxis.LOG, 24_000f), 1e-5f)
        assertEquals(0.5f, SpectrumMath.position(12_000f, FrequencyAxis.LINEAR, 24_000f), 0f)
        val log = SpectrumMath.bandEdges(FrequencyAxis.LOG, 24_000f)
        assertEquals(22, SpectrumMath.bandOf(1000f, log))
        assertEquals(0, SpectrumMath.bandOf(20f, log))
        assertEquals(39, SpectrumMath.bandOf(24_000f, log))
        assertEquals(-1, SpectrumMath.bandOf(10f, log))
        val linear = SpectrumMath.bandEdges(FrequencyAxis.LINEAR, 24_000f)
        assertEquals(1, SpectrumMath.bandOf(1000f, linear))
        assertEquals(39, SpectrumMath.bandOf(23_999f, linear))
    }

    @Test
    fun `display fraction`() {
        assertEquals(0f, SpectrumMath.fraction(SpectrumMath.DISPLAY_FLOOR_DB), 0f)
        assertEquals(1f, SpectrumMath.fraction(SpectrumMath.DISPLAY_CEIL_DB), 0f)
        assertEquals(0.5f, SpectrumMath.fraction(50f), 1e-6f)
        assertEquals(0f, SpectrumMath.fraction(Float.NaN), 0f)
        assertEquals(0f, SpectrumMath.fraction(-200f), 0f)
        assertEquals(1f, SpectrumMath.fraction(140f), 0f)
    }

    @Test
    fun `axis marks`() {
        assertEquals(listOf(20f, 200f, 2_000f, 20_000f), SpectrumMath.axisMarks(FrequencyAxis.LOG, 24_000f))
        assertEquals(listOf(20f, 200f, 2_000f), SpectrumMath.axisMarks(FrequencyAxis.LOG, 8_000f))
        assertEquals(listOf(0f, 6_000f, 12_000f, 18_000f, 24_000f), SpectrumMath.axisMarks(FrequencyAxis.LINEAR, 24_000f))
        assertEquals("20", SpectrumMath.axisNumber(20f))
        assertEquals("200", SpectrumMath.axisNumber(200f))
        assertEquals("2", SpectrumMath.axisNumber(2_000f))
        assertEquals("5.5", SpectrumMath.axisNumber(5_512.5f))
        assertEquals("22.1", SpectrumMath.axisNumber(22_050f))
        assertEquals("0", SpectrumMath.axisNumber(0f))
    }

    @Test
    fun `formatting`() {
        assertEquals("55.3" to false, SpectrumMath.formatFrequency(55.31f))
        assertEquals("441" to false, SpectrumMath.formatFrequency(441.2f))
        assertEquals("1.23" to true, SpectrumMath.formatFrequency(1_234f))
        assertEquals("12.3" to true, SpectrumMath.formatFrequency(12_345f))
        assertEquals("−12.3", SpectrumMath.formatLevel(-12.34f))
        assertEquals("78.4", SpectrumMath.formatLevel(78.4f))
        assertEquals("11.7", SpectrumMath.formatResolution(SpectrumMath.binHz(48_000)))
        assertEquals("10.8", SpectrumMath.formatResolution(SpectrumMath.binHz(44_100)))
    }
}
