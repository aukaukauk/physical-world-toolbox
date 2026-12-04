package dev.toolbox.feature.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PitchMathTest {

    @Test
    fun `a4 is midi 69 at either reference`() {
        assertEquals(69, PitchMath.nearestMidi(440.0, 440.0))
        assertEquals(69, PitchMath.nearestMidi(442.0, 442.0))
        assertEquals(0.0, PitchMath.centsFrom(442.0, 69, 442.0), 1e-9)
        // 442 Hz 在 440 的参考下高约 7.85 音分
        assertEquals(7.85, PitchMath.centsFrom(442.0, 69, 440.0), 0.01)
    }

    @Test
    fun `note names and octaves follow scientific pitch notation`() {
        assertEquals("A4", PitchMath.noteLabel(69))
        assertEquals("C4", PitchMath.noteLabel(60))
        assertEquals("B3", PitchMath.noteLabel(59))
        assertEquals("C♯4", PitchMath.noteLabel(61))
        assertEquals("A♯4", PitchMath.noteLabel(70))
        assertEquals("E2", PitchMath.noteLabel(40))
        assertEquals("C−1", PitchMath.noteLabel(0))
        assertEquals("4", PitchMath.formatOctave(69))
        assertEquals("0", PitchMath.formatOctave(23))
    }

    @Test
    fun `frequencies map to the nearest note`() {
        assertEquals(60, PitchMath.nearestMidi(261.63, 440.0))
        assertEquals(70, PitchMath.nearestMidi(466.16, 440.0))
        assertEquals(40, PitchMath.nearestMidi(82.41, 440.0))
        // 445 Hz 是 A4 高 19.6 音分
        assertEquals(19.56, PitchMath.centsFrom(445.0, 69, 440.0), 0.01)
        // 正好在两个音中间（+50 音分）时按四舍五入到上面的音
        val halfway = 440.0 * Math.pow(2.0, 0.5 / 12)
        assertEquals(69.5, PitchMath.midiFloat(halfway, 440.0)!!, 1e-9)
        assertEquals(440.0, PitchMath.noteFrequency(69, 440.0), 1e-9)
        assertEquals(261.6256, PitchMath.noteFrequency(60, 440.0), 1e-3)
    }

    @Test
    fun `invalid frequencies have no note`() {
        assertNull(PitchMath.midiFloat(0.0, 440.0))
        assertNull(PitchMath.midiFloat(-5.0, 440.0))
        assertNull(PitchMath.midiFloat(Double.NaN, 440.0))
        assertNull(PitchMath.nearestMidi(Double.POSITIVE_INFINITY, 440.0))
    }

    @Test
    fun `formats use the true minus sign`() {
        assertEquals("+18", PitchMath.formatCents(18))
        assertEquals("−7", PitchMath.formatCents(-7))
        assertEquals("0", PitchMath.formatCents(0))
        assertEquals("440.0", PitchMath.formatHz(440.0))
        assertEquals("82.4", PitchMath.formatHz(82.41))
        assertEquals("1319", PitchMath.formatHz(1318.51))
        assertEquals("92%", PitchMath.formatClarity(0.923f))
        assertEquals("100%", PitchMath.formatClarity(1.2f))
    }

    @Test
    fun `cents position spans the bar and clamps`() {
        assertEquals(0.5f, PitchMath.centsPosition(0.0), 1e-6f)
        assertEquals(0f, PitchMath.centsPosition(-50.0), 1e-6f)
        assertEquals(1f, PitchMath.centsPosition(50.0), 1e-6f)
        assertEquals(1f, PitchMath.centsPosition(80.0), 1e-6f)
        assertEquals(0.68f, PitchMath.centsPosition(18.0), 1e-6f)
    }
}
