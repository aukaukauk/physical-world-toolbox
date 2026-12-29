package dev.toolbox.feature.colortemp

import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.Smoothing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CctSensorReaderTest {

    private fun CctSensorReader.lux(lux: Float, kelvin: Float = 5000f) = read(floatArrayOf(lux, kelvin, 204f, 16_089f))!!

    @Test
    fun `first value is lux, second is colour temperature`() {
        val s = CctSensorReader().read(floatArrayOf(31.5f, 5266f, 316f, 22_171f))!!
        assertEquals(31.5f, s.lux, 0f)
        assertEquals(5266f, s.kelvin!!, 0f)
        assertEquals(5266f, s.usableKelvin!!, 0f)
        assertFalse(s.dark)
    }

    @Test
    fun `dark hides the colour temperature and has hysteresis`() {
        val r = CctSensorReader()
        assertFalse(r.lux(8f).dark)
        val dark = r.lux(7.9f, 3457f)
        assertTrue(dark.dark)
        // 原值还在（录制要用），只是不拿来显示
        assertEquals(3457f, dark.kelvin!!, 0f)
        assertNull(dark.usableKelvin)
        // 在 8 和 10 之间来回时保持太暗，过了 10 才恢复；恢复以后回到 9 也不算太暗
        assertTrue(r.lux(9.9f).dark)
        assertFalse(r.lux(10f).dark)
        assertFalse(r.lux(9f).dark)
        assertTrue(r.lux(0f).dark)
    }

    @Test
    fun `values that are not a temperature are dropped but lux stays`() {
        val r = CctSensorReader()
        for (bad in listOf(4_294_967_296f, 662_000f, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val s = r.lux(100f, bad)
            assertNull("$bad", s.kelvin)
            assertNull("$bad", s.usableKelvin)
            assertEquals(100f, s.lux, 0f)
        }
        assertEquals(20_000f, r.lux(100f, 20_000f).kelvin!!, 0f)
    }

    @Test
    fun `broken arrays are skipped`() {
        val r = CctSensorReader()
        assertNull(r.read(floatArrayOf()))
        assertNull(r.read(floatArrayOf(100f)))
        assertNull(r.read(floatArrayOf(Float.NaN, 5000f)))
        assertNull(r.read(floatArrayOf(-1f, 5000f)))
    }

    @Test
    fun `smoothing the three numbers together gives the same values as one filter each`() {
        val together = CctSmoother()
        val lux = OneEuroFilter(Smoothing.LUX)
        val kelvin = OneEuroFilter(Smoothing.LUX)
        val front = OneEuroFilter(Smoothing.LUX)
        val ms = 1_000_000L
        val readings = listOf(
            0L to CctInput(back = CctSample(200f, 5000f, dark = false)),
            30 * ms to CctInput(front = 90f),
            100 * ms to CctInput(back = CctSample(260f, 5600f, dark = false)),
            180 * ms to CctInput(front = 140f),
            // 不是正常的数，不进滤波器
            190 * ms to CctInput(front = Float.NaN),
            200 * ms to CctInput(back = CctSample(255f, 5400f, dark = false)),
        )
        for ((t, r) in readings) {
            r.back?.let {
                lux.update(it.lux, t)
                kelvin.update(it.kelvin!!, t)
            }
            r.front?.takeIf { it.isFinite() }?.let { front.update(it, t) }
            val s = together.update(r, t)
            for (later in listOf(0L, 5 * ms, 40 * ms, 2_000 * ms)) {
                val at = s.at(t + later)
                assertEquals(lux.state?.at(t + later), at.lux)
                assertEquals(kelvin.state?.at(t + later), at.kelvin)
                assertEquals(front.state?.at(t + later), at.front)
            }
        }
    }

    @Test
    fun `the smoothed colour temperature is hidden while it cannot be used and settling waits for every number`() {
        val s = CctSmoother()
        val second = 1_000_000_000L
        // 只有正面的读数：别的还没有
        assertEquals(CctReading(null, null, 90f), s.update(CctInput(front = 90f), 0).at(0))
        assertEquals(5000f, s.update(CctInput(back = CctSample(200f, 5000f, dark = false)), second).at(second).kelvin!!, 1f)
        val dark = s.update(CctInput(back = CctSample(4f, 3457f, dark = true)), 2 * second)
        assertTrue(dark.dark)
        assertNull(dark.at(2 * second).kelvin)
        // 照度一下掉了几十倍，还在往下走
        assertFalse(dark.isSettled(2 * second))
        assertTrue(dark.isSettled(10 * second))
        // 亮回来但没测出色温：不算太暗，也没有色温
        val unknown = s.update(CctInput(back = CctSample(200f, null, dark = false)), 20 * second)
        assertFalse(unknown.dark)
        assertNull(unknown.at(20 * second).kelvin)
    }

    @Test
    fun `recording keeps the raw values, dark ones too`() {
        val columns = CctSensorRecording.COLUMNS
        assertEquals(listOf("cct", "lux"), columns.map { it.key })
        assertEquals(listOf("K", "lx"), columns.map { it.unit })
        val row = DoubleArray(columns.size)
        CctSensorRecording.fill(row, CctSample(lux = 4f, kelvin = 3457f, dark = true))
        assertEquals(3457.0, row[0], 0.0)
        assertEquals(4.0, row[1], 0.0)
        CctSensorRecording.fill(row, CctSample(lux = 40f, kelvin = null, dark = false))
        assertTrue(row[0].isNaN())
        assertEquals(40.0, row[1], 0.0)
    }
}
