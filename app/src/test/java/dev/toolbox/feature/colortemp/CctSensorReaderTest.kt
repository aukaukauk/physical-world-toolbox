package dev.toolbox.feature.colortemp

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
