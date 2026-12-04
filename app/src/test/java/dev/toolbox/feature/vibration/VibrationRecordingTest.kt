package dev.toolbox.feature.vibration

import dev.toolbox.feature.sound.PowerSpectrum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class VibrationRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = VibrationRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun noAnalysisYetGivesAnEmptyRow() {
        val row = DoubleArray(VibrationRecording.COLUMNS.size) { 1.0 }
        VibrationRecording.fill(null, row)
        assertTrue(row.all { it.isNaN() })
    }

    @Test
    fun rowCarriesTheSummary() {
        val s = VibrationSpectrum(200.0, 100.0, 0.39, FloatArray(VibrationMath.BARS), 49.6, 0.042, 0.11, 0.03)
        val row = DoubleArray(VibrationRecording.COLUMNS.size)
        VibrationRecording.fill(s, row)
        assertEquals(listOf(49.6, 0.03, 0.042, 0.11, 200.0), row.toList())
    }

    @Test
    fun noDominantLeavesThoseCellsEmptyButKeepsRms() {
        val s = VibrationSpectrum(200.0, 100.0, 0.39, FloatArray(VibrationMath.BARS), null, 0.001, 0.004)
        val row = DoubleArray(VibrationRecording.COLUMNS.size)
        VibrationRecording.fill(s, row)
        assertTrue(row[0].isNaN())
        assertTrue(row[1].isNaN())
        assertEquals(0.001, row[2], 0.0)
        assertEquals(0.004, row[3], 0.0)
        assertEquals(200.0, row[4], 0.0)
    }

    @Test
    fun bandRmsOfASineIsAmplitudeOverRootTwo() {
        val n = 512
        val rate = 200.0
        val amplitude = 0.05
        val f = 37.3
        val x = FloatArray(n) { (amplitude * sin(2 * PI * f * it / rate)).toFloat() }
        val power = PowerSpectrum(n).compute(x)
        val rms = VibrationMath.bandRms(power, f, rate / n)
        assertEquals(amplitude / sqrt(2.0), rms, amplitude * 0.03)
    }
}
