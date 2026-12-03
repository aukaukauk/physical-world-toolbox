package dev.toolbox.feature.datasource

import org.junit.Assert.assertArrayEquals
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
    fun `rolling buffer keeps only the newest samples`() {
        val a = floatArrayOf(1f, 2f, 3f)
        val b = floatArrayOf(4f, 5f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f, 5f), AudioLevelMath.appendRolling(a, b, 10), 0f)
        assertArrayEquals(floatArrayOf(2f, 3f, 4f, 5f), AudioLevelMath.appendRolling(a, b, 4), 0f)
        // 新的一帧比容量还长：只留它的尾巴
        assertArrayEquals(floatArrayOf(4f, 5f), AudioLevelMath.appendRolling(a, b, 2), 0f)
        assertArrayEquals(floatArrayOf(5f), AudioLevelMath.appendRolling(a, b, 1), 0f)
    }

    @Test
    fun `envelope gives min and max per bucket`() {
        val samples = floatArrayOf(0f, 0.5f, -0.2f, 0.1f, -0.9f, 0.3f)
        val env = AudioLevelMath.minMaxEnvelope(samples, 3)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -0.2f, 0.1f, -0.9f, 0.3f), env, 0f)
        val two = AudioLevelMath.minMaxEnvelope(samples, 2)
        assertArrayEquals(floatArrayOf(-0.2f, 0.5f, -0.9f, 0.3f), two, 0f)
    }

    @Test
    fun `envelope of a sine spans its amplitude`() {
        val env = AudioLevelMath.minMaxEnvelope(sine(0.4f, n = 4800, hz = 440.0), 120)
        assertEquals(240, env.size)
        // 每段 40 个采样，不足一个周期（约 109 个采样），但整体的极值等于振幅
        assertEquals(-0.4f, env.filterIndexed { i, _ -> i % 2 == 0 }.min(), 1e-3f)
        assertEquals(0.4f, env.filterIndexed { i, _ -> i % 2 == 1 }.max(), 1e-3f)
    }

    @Test
    fun `envelope with fewer samples than buckets uses one bucket per sample`() {
        val env = AudioLevelMath.minMaxEnvelope(floatArrayOf(0.1f, -0.2f), 120)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, -0.2f, -0.2f), env, 0f)
    }

    @Test
    fun `envelope of nothing is empty and clips out of range samples`() {
        assertEquals(0, AudioLevelMath.minMaxEnvelope(FloatArray(0), 10).size)
        assertArrayEquals(floatArrayOf(-1f, 1f), AudioLevelMath.minMaxEnvelope(floatArrayOf(-1.5f, 1.2f), 1), 0f)
    }
}
