package dev.toolbox.feature.compass

import dev.toolbox.core.source.SensorAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompassSmootherTest {

    private fun ms(v: Long) = v * 1_000_000L

    @Test
    fun `heading turns the short way past north and field and accuracy come along`() {
        val smoother = CompassSmoother(fromVectors = false)
        // 只有方向角时也有状态
        assertNotNull(smoother.update(CompassInput.Heading(350f), ms(0)))
        val s = smoother.update(CompassInput.Field(floatArrayOf(30f, 0f, -40f), SensorAccuracy.MEDIUM), ms(10))!!
        assertEquals(50f, s.field!!.value, 1e-4f)
        assertEquals(SensorAccuracy.MEDIUM, s.accuracy)
        val turned = smoother.update(CompassInput.Heading(10f), ms(20))!!
        // 沿 0° 转过去：中途的值都在 350°–10° 这一小段里
        for (t in 20L..2_000L step 16L) {
            val h = turned.at(ms(t)).heading!!
            assertTrue("$t ms: $h", h >= 350f || h <= 10f + 1e-3f)
        }
        assertEquals(10f, turned.at(ms(5_000)).heading!!, 0.05f)
    }

    @Test
    fun `losing the heading drops it, and it restarts from the new direction`() {
        val smoother = CompassSmoother(fromVectors = false)
        smoother.update(CompassInput.Field(floatArrayOf(30f, 0f, -40f), SensorAccuracy.HIGH), ms(0))
        smoother.update(CompassInput.Heading(90f), ms(10))
        // 手机竖起来：没有方向角
        val vertical = smoother.update(CompassInput.Heading(null), ms(20))!!
        assertNull(vertical.heading)
        assertNull(vertical.at(ms(20)).heading)
        // 放平回来时朝 200°：直接从 200° 开始，不从 90° 慢慢转过去
        val back = smoother.update(CompassInput.Heading(200f), ms(30))!!
        assertEquals(200f, back.at(ms(30)).heading!!, 0f)
    }

    @Test
    fun `the fallback computes the heading from the latest raw vectors`() {
        val smoother = CompassSmoother(fromVectors = true)
        // 只有加速度计：还算不出方向角，也没有磁场
        assertNull(smoother.update(CompassInput.Gravity(floatArrayOf(0f, 0f, 9.81f)), ms(0)))
        // 平放、磁场指向机身上方：有方向角
        val s = smoother.update(CompassInput.Field(floatArrayOf(0f, 30f, -40f), SensorAccuracy.HIGH), ms(10))!!
        val h = s.at(ms(10)).heading
        assertNotNull(h)
        assertTrue(h!! >= 0f && h < 360f)
        assertEquals(50f, s.at(ms(10)).fieldMicroTesla!!, 1e-4f)
    }
}
