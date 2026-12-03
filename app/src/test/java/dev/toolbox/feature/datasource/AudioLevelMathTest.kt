package dev.toolbox.feature.datasource

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioLevelMathTest {

    private fun sine(amplitude: Float, n: Int = 48_000, hz: Double = 1000.0) =
        FloatArray(n) { (amplitude * sin(2 * PI * hz * it / 48_000)).toFloat() }

    @Test
    fun `full scale sine is about minus 3 dBFS`() {
        assertEquals(-3.01f, AudioLevelMath.levelDbfs(sine(1f)), 0.02f)
    }

    @Test
    fun `halving the amplitude drops 6 dB`() {
        val full = AudioLevelMath.levelDbfs(sine(1f))
        val half = AudioLevelMath.levelDbfs(sine(0.5f))
        assertEquals(-6.02f, half - full, 0.02f)
    }

    @Test
    fun `full scale square is 0 dBFS`() {
        val square = FloatArray(100) { if (it % 2 == 0) 1f else -1f }
        assertEquals(0f, AudioLevelMath.levelDbfs(square), 1e-4f)
    }

    @Test
    fun `silence and empty frames sit at the floor instead of minus infinity`() {
        assertEquals(AudioLevelMath.FLOOR_DBFS, AudioLevelMath.levelDbfs(FloatArray(480)), 0f)
        assertEquals(AudioLevelMath.FLOOR_DBFS, AudioLevelMath.levelDbfs(FloatArray(0)), 0f)
        assertEquals(AudioLevelMath.FLOOR_DBFS, AudioLevelMath.dbfs(1e-9f), 0f)
    }

    @Test
    fun `rms of a constant is its absolute value`() {
        assertEquals(0.25f, AudioLevelMath.rms(FloatArray(10) { -0.25f }), 1e-6f)
    }

    @Test
    fun `peak is the largest absolute sample`() {
        assertEquals(0.9f, AudioLevelMath.peak(floatArrayOf(0.1f, -0.9f, 0.5f)), 0f)
        assertEquals(0f, AudioLevelMath.peak(FloatArray(0)), 0f)
        assertEquals(0.4f, AudioLevelMath.peak(sine(0.4f, n = 4800, hz = 440.0)), 1e-3f)
    }
}
