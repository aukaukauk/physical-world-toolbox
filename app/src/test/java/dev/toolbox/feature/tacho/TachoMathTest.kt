package dev.toolbox.feature.tacho

import dev.toolbox.feature.sound.PowerSpectrum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TachoMathTest {

    private val rate = 48_000
    private val size = TachoAnalyzer.FFT_SIZE
    private val binHz = rate.toDouble() / size

    private fun spectrum(signal: FloatArray): DoubleArray = PowerSpectrum(size).compute(signal)

    private fun lineNear(lines: List<SpectralLine>, hz: Double, tolerance: Double = 0.3): SpectralLine? =
        lines.firstOrNull { abs(it.frequencyHz - hz) <= tolerance }

    @Test
    fun `a fan tone with two harmonics is found and scores highest`() {
        val lines = TachoMath.findLines(spectrum(toneSignal(rate, size, fanTones, sigma = 0.01)), binHz)
        val fundamental = lineNear(lines, 105.0)
        assertNotNull("105 Hz 应在谱线里：$lines", fundamental)
        assertEquals(2, fundamental!!.harmonics)
        assertEquals(fundamental, lines.maxByOrNull { it.score })
        assertTrue(lines.size <= TachoMath.MAX_LINES)
        assertEquals(lines.sortedBy { it.frequencyHz }, lines)
        assertNotNull(lineNear(lines, 210.0))
        assertNotNull(lineNear(lines, 315.0))
    }

    @Test
    fun `averaged white noise has no lines`() {
        val segments = 8
        val noise = toneSignal(rate, size * segments, emptyList(), sigma = 0.01, seed = 3)
        val avg = DoubleArray(size / 2)
        for (s in 0 until segments) {
            val p = spectrum(noise.copyOfRange(s * size, (s + 1) * size))
            for (k in avg.indices) avg[k] += p[k] / segments
        }
        assertEquals(emptyList<SpectralLine>(), TachoMath.findLines(avg, binHz))
    }

    @Test
    fun `silence gives no lines and does not crash`() {
        assertEquals(emptyList<SpectralLine>(), TachoMath.findLines(DoubleArray(size / 2), binHz))
        assertEquals(emptyList<SpectralLine>(), TachoMath.findLines(DoubleArray(4), binHz))
        assertEquals(emptyList<SpectralLine>(), TachoMath.findLines(DoubleArray(size / 2), 0.0))
    }

    @Test
    fun `a mains hum and an unrelated tone are both kept and told apart`() {
        val tones = listOf(Tone(100.0, 0.1), Tone(733.0, 0.03))
        val lines = TachoMath.findLines(spectrum(toneSignal(rate, size, tones, sigma = 0.005, seed = 5)), binHz)
        val hum = lineNear(lines, 100.0)
        val other = lineNear(lines, 733.0)
        assertNotNull("100 Hz：$lines", hum)
        assertNotNull("733 Hz：$lines", other)
        assertTrue(hum!!.nearMains)
        assertFalse(other!!.nearMains)
    }

    @Test
    fun `lines above 10 kHz are ignored`() {
        val tones = listOf(Tone(12_000.0, 0.1), Tone(1_000.0, 0.05))
        val lines = TachoMath.findLines(spectrum(toneSignal(rate, size, tones, sigma = 0.002, seed = 9)), binHz)
        assertNotNull(lineNear(lines, 1_000.0))
        assertTrue("$lines", lines.none { it.frequencyHz > TachoMath.MAX_LINE_HZ })
    }

    @Test
    fun `events per revolution`() {
        assertEquals(7.0, TachoMath.eventsPerRev(TachoKind.BLADES, 7), 0.0)
        assertEquals(2.0, TachoMath.eventsPerRev(TachoKind.FOUR_STROKE, 4), 0.0)
        assertEquals(0.5, TachoMath.eventsPerRev(TachoKind.FOUR_STROKE, 1), 0.0)
        assertEquals(2.0, TachoMath.eventsPerRev(TachoKind.TWO_STROKE, 2), 0.0)
    }

    @Test
    fun `rpm conversion and step`() {
        assertEquals(900.0, TachoMath.rpm(105.0, 7.0), 1e-9)
        assertEquals(2340.0, TachoMath.rpm(78.0, 2.0), 1e-9)
        // 48 kHz、每转 1 次：一个 bin 约 88 rpm
        assertEquals(87.890625, TachoMath.stepRpm(binHz, 1.0), 1e-9)
    }

    @Test
    fun `count is clamped into the range of each kind`() {
        assertEquals(12, TachoMath.clampCount(TachoKind.FOUR_STROKE, 16))
        assertEquals(16, TachoMath.clampCount(TachoKind.BLADES, 16))
        assertEquals(24, TachoMath.clampCount(TachoKind.BLADES, 30))
        assertEquals(1, TachoMath.clampCount(TachoKind.TWO_STROKE, 0))
    }

    @Test
    fun `near mains`() {
        assertTrue(TachoMath.isNearMains(100.2))
        assertTrue(TachoMath.isNearMains(250.3))
        assertTrue(TachoMath.isNearMains(120.0))
        assertFalse(TachoMath.isNearMains(733.0))
        assertFalse(TachoMath.isNearMains(1000.0))
        assertFalse(TachoMath.isNearMains(103.0))
        assertFalse(TachoMath.isNearMains(20.0))
    }

    @Test
    fun `formatting`() {
        assertEquals("900", TachoMath.formatRpm(899.6))
        assertEquals("105.2", TachoMath.formatHz(105.24))
        assertEquals("15.03", TachoMath.formatRps(901.8))
        assertEquals("7", TachoMath.formatEvents(7.0))
        assertEquals("0.5", TachoMath.formatEvents(0.5))
        assertEquals("1.5", TachoMath.formatEvents(1.5))
    }
}
