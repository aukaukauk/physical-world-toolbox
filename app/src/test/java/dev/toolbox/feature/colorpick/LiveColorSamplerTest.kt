package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.YuvMean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.pow

class LiveColorSamplerTest {

    private fun mean(y: Double) = YuvMean(y = y, u = 128.0, v = 128.0, count = 100)

    @Test
    fun `reset drops the smoothed colour of the old scene`() {
        val s = LiveColorSampler(publishIntervalNanos = 100)
        var n = 0L
        repeat(20) {
            s.beginFrame()
            s.add(mean(200.0), n)
            n += 33
        }
        // 取消冻结 / 相机重开：新场景的第一帧直接发布，不和旧场景的 200 平均
        s.reset()
        s.beginFrame()
        assertEquals(50.0, s.add(mean(50.0), n)!!.y, 1e-9)
    }

    @Test
    fun `without reset the old colour is smoothed in`() {
        val s = LiveColorSampler(publishIntervalNanos = 100)
        s.beginFrame()
        s.add(mean(200.0), 0)
        s.beginFrame()
        val next = s.add(mean(50.0), 200)!!
        assertNotEquals(50.0, next.y, 1e-6)
    }

    @Test
    fun `the colour settles equally fast at 30 and 60 frames per second`() {
        fun after(fps: Int): Double {
            val s = LiveColorSampler(publishIntervalNanos = 0)
            s.beginFrame()
            var last = s.add(mean(200.0), 0)!!
            for (i in 1..fps / 10) last = s.add(mean(50.0), i * 1_000_000_000L / fps)!!
            return last.y
        }
        // 十分之一秒：30 帧时三帧，每帧 35%
        assertEquals(50 + 150 * 0.65.pow(3), after(30), 1e-3)
        assertEquals(after(30), after(60), 1e-3)
    }

    @Test
    fun `publishes at most every interval`() {
        val s = LiveColorSampler(publishIntervalNanos = 100)
        val g = s.beginFrame()
        s.add(mean(100.0), 0)
        assertNull(s.add(mean(100.0), 50))
        s.add(mean(100.0), 100).let { assertEquals(100.0, it!!.y, 1e-9) }
        s.reset()
        assertEquals(g + 1, s.generation)
    }
}
