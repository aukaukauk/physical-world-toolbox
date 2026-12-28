package dev.toolbox.feature.compass

import dev.toolbox.core.source.SensorAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `waiting for the first heading is not mistaken for an upright phone`() {
        val smoother = CompassSmoother(fromVectors = false)
        // 磁力计先到、旋转向量还没来：没有方向角，但不能说手机竖着
        val early = smoother.update(CompassInput.Field(floatArrayOf(30f, 0f, -40f), SensorAccuracy.HIGH), ms(0))!!
        assertNull(early.heading)
        assertFalse(early.upright)
        assertTrue(smoother.update(CompassInput.Heading(null), ms(10))!!.upright)
        assertFalse(smoother.update(CompassInput.Heading(90f), ms(20))!!.upright)
        // 退路算法只来了一个传感器时也一样；一上来就竖着要认得出来
        assertNull(CompassSmoother(fromVectors = true).update(CompassInput.Gravity(floatArrayOf(0f, 9.81f, 0f)), ms(0)))
        assertTrue(CompassSmoother(fromVectors = false).update(CompassInput.Heading(null), ms(0))!!.upright)
    }

    @Test
    fun `reopened sensors keep the old value of each part until its own first reading`() {
        val first = CompassSmoother(fromVectors = false)
        first.update(CompassInput.Heading(90f), ms(0))
        val last = first.update(CompassInput.Field(floatArrayOf(30f, 0f, -40f), SensorAccuracy.HIGH), ms(10))!!.frozenAt(ms(10))

        // 磁场先到：方向还是关掉之前的
        val again = CompassSmoother(fromVectors = false, before = last)
        val half = again.update(CompassInput.Field(floatArrayOf(0f, 60f, 0f), SensorAccuracy.LOW), ms(60_000))!!
        assertEquals(CompassValues(90f, 60f), half.at(ms(60_000)))
        assertEquals(SensorAccuracy.LOW, half.accuracy)
        // 方向到了直接是新的，不从旧的慢慢转过去
        val whole = again.update(CompassInput.Heading(200f), ms(60_010))!!
        assertEquals(200f, whole.at(ms(60_010)).heading!!, 0f)

        // 重新打开时手机竖着：知道了没有方向角，旧的就不再写；磁场还没到，接着用旧的
        val upright = CompassSmoother(fromVectors = false, before = last).update(CompassInput.Heading(null), ms(60_000))!!
        assertTrue(upright.upright)
        assertEquals(CompassValues(null, 50f), upright.at(ms(60_000)))
        assertEquals(SensorAccuracy.HIGH, upright.accuracy)

        // 两个传感器合算方向的那种：只到了一个还算不出来，也接着用旧的
        val vectors = CompassSmoother(fromVectors = true, before = last).update(CompassInput.Gravity(floatArrayOf(0f, 0f, 9.81f)), ms(60_000))!!
        assertEquals(CompassValues(90f, 50f), vectors.at(ms(60_000)))
    }

    @Test
    fun `a frozen reading no longer drifts towards the last sample`() {
        val smoother = CompassSmoother(fromVectors = false)
        smoother.update(CompassInput.Heading(10f), ms(0))
        val moving = smoother.update(CompassInput.Heading(40f), ms(10))!!
        val shown = moving.at(ms(30)).heading!!
        val frozen = moving.frozenAt(ms(30))
        assertEquals(shown, frozen.at(ms(5_000)).heading!!, 1e-3f)
        assertTrue(frozen.isSettled(ms(30)))
        assertTrue(moving.at(ms(5_000)).heading!! > shown + 1f)
    }

    @Test
    fun `the layout part of the state ignores the numbers`() {
        val a = CompassUiState(heading = 41f, fieldMicroTesla = 48.2f)
        assertEquals(a.frame, a.copy(heading = 233f, fieldMicroTesla = 51.7f).frame)
        assertEquals(DialCenter.HEADING, a.frame.center)
        assertFalse(a.frame == a.copy(heading = null, upright = true).frame)
        assertFalse(a.frame == a.copy(fieldMicroTesla = null).frame)
        assertFalse(a.frame == a.copy(held = true).frame)
    }

    @Test
    fun `the dial centre stays empty until something is known`() {
        assertEquals(DialCenter.EMPTY, CompassUiState().center)
        assertEquals(DialCenter.EMPTY, CompassUiState(fieldMicroTesla = 48f).center)
        assertEquals(DialCenter.UPRIGHT, CompassUiState(upright = true).center)
        assertEquals(DialCenter.HEADING, CompassUiState(heading = 3f).center)
        assertEquals("0", CompassMath.formatDial(359.7f))
        assertEquals("241", CompassMath.formatDial(241.2f))
    }
}
