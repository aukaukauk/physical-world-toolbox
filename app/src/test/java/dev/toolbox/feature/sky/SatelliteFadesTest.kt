package dev.toolbox.feature.sky

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.BroadcastFrameClock
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteFadesTest {

    private fun satellite(id: Int) = Satellite(Constellation.entries.first(), id, 30f + id, 45f, 90f, usedInFix = true, carrierFrequencyHz = null)

    @Test
    fun `satellites fade in when heard and fade out in place when lost`() = runTest {
        val clock = BroadcastFrameClock()
        val spec = tween<Float>(160, easing = LinearEasing)
        val (a, b) = listOf(satellite(1), satellite(2))
        val fades = SatelliteFades(backgroundScope + clock, listOf(a))
        var now = 0L
        fun frames(count: Int) = repeat(count) {
            runCurrent()
            now += 16_000_000L
            clock.sendFrame(now)
            runCurrent()
        }
        // 打开时就有的直接在，后来的从看不见开始
        fades.update(listOf(a, b), spec)
        assertEquals(1f, fades.alpha(a), 0f)
        assertEquals(0f, fades.alpha(b), 0f)
        frames(5)
        assertTrue(fades.alpha(b) in 0.1f..0.9f)

        // 淡到一半没了：从现在的样子往回淡，淡完才拿掉
        val half = fades.alpha(b)
        fades.update(listOf(a), spec)
        assertEquals(half, fades.alpha(b), 0f)
        assertEquals(listOf(a, b), fades.shown)
        frames(4)
        assertTrue(fades.alpha(b) < half)
        frames(12)
        assertEquals(listOf(a), fades.shown)

        fades.update(listOf(a, b), spec)
        assertEquals(0f, fades.alpha(b), 0f)
        frames(14)
        assertEquals(1f, fades.alpha(b), 0f)
    }
}
