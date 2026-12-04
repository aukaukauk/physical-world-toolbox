package dev.toolbox.core.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioLevelTest {

    @Test
    fun `db and gain convert both ways`() {
        assertEquals(1f, AudioLevel.dbToGain(0.0), 1e-6f)
        assertEquals(0.5012f, AudioLevel.dbToGain(-6.0), 1e-4f)
        assertEquals(0.2512f, AudioLevel.dbToGain(-12.0), 1e-4f)
        assertEquals(-12.0, AudioLevel.gainToDb(AudioLevel.dbToGain(-12.0).toDouble()), 1e-4)
        // 低于范围当作静音
        assertEquals(0f, AudioLevel.dbToGain(AudioLevel.MIN_DB - 2.0), 0f)
        assertEquals(Double.NEGATIVE_INFINITY, AudioLevel.gainToDb(0.0), 0.0)
    }

    @Test
    fun `level steps snap to the grid and stay in range`() {
        assertEquals(-9, AudioLevel.stepDb(-12, up = true))
        assertEquals(-15, AudioLevel.stepDb(-12, up = false))
        assertEquals(0, AudioLevel.stepDb(0, up = true))
        assertEquals(AudioLevel.MIN_DB, AudioLevel.stepDb(AudioLevel.MIN_DB, up = false))
        // 不在格点上：先对齐到最近的格点
        assertEquals(-9, AudioLevel.stepDb(-10, up = true))
        assertEquals(-12, AudioLevel.stepDb(-10, up = false))
        assertEquals("−12 dB", AudioLevel.formatDb(-12))
        assertEquals("0 dB", AudioLevel.formatDb(0))
    }

    @Test
    fun `fade follows a raised cosine with flat ends`() {
        val ramp = GainRamp(0f)
        ramp.fadeTo(1f, 100)
        val values = FloatArray(100) { ramp.next() }
        assertEquals(1f, values.last(), 0f)
        assertFalse(ramp.moving)
        // 单调上升，中点在 0.5，起点和终点的斜率很小（不会「咔」）
        for (i in 1 until values.size) assertTrue(values[i] >= values[i - 1])
        assertEquals(0.5f, values[49], 0.02f)
        assertTrue(values[0] < 0.001f)
        assertTrue(abs(values[99] - values[98]) < 0.001f)
        assertTrue(values[50] - values[49] > 0.015f)

        ramp.fadeTo(0f, 10)
        repeat(10) { ramp.next() }
        assertEquals(0f, ramp.value, 0f)
    }

    @Test
    fun `glide moves linearly and stops at the target`() {
        val ramp = GainRamp(1f)
        ramp.glideTo(0.5f, 0.1f)
        assertTrue(ramp.moving)
        assertEquals(0.9f, ramp.next(), 1e-6f)
        assertEquals(0.8f, ramp.next(), 1e-6f)
        repeat(10) { ramp.next() }
        assertEquals(0.5f, ramp.value, 0f)
        assertFalse(ramp.moving)
        // 立即到位
        ramp.fadeTo(0.2f, 0)
        assertEquals(0.2f, ramp.value, 0f)
    }

    @Test
    fun `frame clock extrapolates from the timestamp and never runs past written frames`() {
        val clock = FrameClock(frame = 48_000, nanos = 1_000_000_000L, sampleRate = 48_000, written = 60_000)
        assertEquals(48_000, clock.frameAt(1_000_000_000L))
        assertEquals(52_800, clock.frameAt(1_100_000_000L))
        assertEquals(60_000, clock.frameAt(5_000_000_000L))
        assertEquals(0, clock.frameAt(0L))
        assertEquals(1_100_000_000L, clock.nanosOf(52_800))
        assertEquals(0L, clock.nanosOf(0))
    }

    @Test
    fun `output routes are classified and guessed by priority`() {
        assertEquals(OutputRoute.SPEAKER, OutputRoute.fromDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(OutputRoute.EARPIECE, OutputRoute.fromDeviceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals(OutputRoute.WIRED, OutputRoute.fromDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals(OutputRoute.BLUETOOTH, OutputRoute.fromDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(OutputRoute.BLUETOOTH.external)
        assertFalse(OutputRoute.SPEAKER.external)
        assertEquals(
            OutputRoute.BLUETOOTH,
            OutputRoute.guess(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)),
        )
        assertEquals(
            OutputRoute.WIRED,
            OutputRoute.guess(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADSET)),
        )
        assertEquals(OutputRoute.SPEAKER, OutputRoute.guess(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
    }
}
