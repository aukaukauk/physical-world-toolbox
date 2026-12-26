package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaroMathTest {

    // ── 气压 ↔ 高度 ──

    @Test
    fun `standard pressure is sea level`() {
        assertEquals(0.0, BaroMath.altitude(BaroMath.STANDARD_HPA)!!, 1e-9)
    }

    @Test
    fun `altitude follows the standard atmosphere`() {
        // 参考值按 h = 44330.77 · (1 − (p / p0)^0.190263) 独立算出
        assertEquals(110.884, BaroMath.altitude(1000.0)!!, 0.001)
        assertEquals(988.500, BaroMath.altitude(900.0)!!, 0.001)
        // 气压比参考高时在海平面以下
        assertTrue(BaroMath.altitude(1020.0)!! < 0.0)
        // 和 SensorManager.getAltitude 的近似常数只差万分之一点五左右
        val android = 44330.0 * (1 - Math.pow(900.0 / 1013.25, 1 / 5.255))
        assertEquals(android, BaroMath.altitude(900.0)!!, 0.2)
    }

    @Test
    fun `a lower reference pressure lowers the altitude`() {
        val standard = BaroMath.altitude(1000.0)!!
        val calibrated = BaroMath.altitude(1000.0, 1011.94)!!
        assertEquals(100.0, calibrated, 0.01)
        assertTrue(calibrated < standard)
    }

    @Test
    fun `sea level pressure from a known altitude`() {
        assertEquals(1011.940, BaroMath.seaLevelPressure(1000.0, 100.0)!!, 0.001)
        assertEquals(1000.0, BaroMath.seaLevelPressure(1000.0, 0.0)!!, 1e-9)
        assertEquals(BaroMath.STANDARD_HPA, BaroMath.seaLevelPressure(1000.0, BaroMath.altitude(1000.0)!!)!!, 1e-6)
    }

    @Test
    fun `pressure and altitude round trip`() {
        for (h in listOf(-430.0, 0.0, 52.4, 1234.5, 4500.0, 8849.0)) {
            for (p in listOf(320.0, 700.0, 1000.0, 1050.0)) {
                val qnh = BaroMath.seaLevelPressure(p, h)!!
                assertEquals(h, BaroMath.altitude(p, qnh)!!, 1e-6)
            }
        }
    }

    @Test
    fun `invalid inputs give null`() {
        assertNull(BaroMath.altitude(Double.NaN))
        assertNull(BaroMath.altitude(0.0))
        assertNull(BaroMath.altitude(-5.0))
        assertNull(BaroMath.altitude(1000.0, 0.0))
        assertNull(BaroMath.seaLevelPressure(1000.0, Double.NaN))
        // 超过公式的「大气顶」
        assertNull(BaroMath.seaLevelPressure(1000.0, 50_000.0))
    }

    // ── 沸点、含氧量 ──

    @Test
    fun `water boils as in the steam tables`() {
        // 饱和蒸汽表里的饱和温度
        assertEquals(100.0, BaroMath.boilingPoint(1013.25)!!, 0.05)
        assertEquals(96.7, BaroMath.boilingPoint(900.0)!!, 0.1)
        assertEquals(89.9, BaroMath.boilingPoint(700.0)!!, 0.1)
        assertEquals(81.3, BaroMath.boilingPoint(500.0)!!, 0.1)
        assertEquals(69.1, BaroMath.boilingPoint(300.0)!!, 0.1)
    }

    @Test
    fun `oxygen is relative to the standard sea level`() {
        assertEquals(100.0, BaroMath.relativeOxygen(BaroMath.STANDARD_HPA)!!, 1e-9)
        assertEquals(64.02, BaroMath.relativeOxygen(648.7)!!, 0.01)
        assertTrue(BaroMath.relativeOxygen(1030.0)!! > 100.0)
    }

    @Test
    fun `boiling point and oxygen need a real pressure`() {
        for (bad in listOf(0.0, -5.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(BaroMath.boilingPoint(bad))
            assertNull(BaroMath.relativeOxygen(bad))
        }
    }

    // ── 参考气压步进器 ──

    @Test
    fun `stepper snaps to the 0_1 hPa grid`() {
        assertEquals(1013.3, BaroMath.stepUp(1013.25), 1e-9)
        assertEquals(1013.2, BaroMath.stepDown(1013.25), 1e-9)
        assertEquals(1013.4, BaroMath.stepUp(1013.3), 1e-9)
        assertEquals(1013.2, BaroMath.stepDown(1013.3), 1e-9)
        // 校准算出来的值也先对齐
        assertEquals(1012.0, BaroMath.stepUp(1011.94), 1e-9)
        assertEquals(1011.9, BaroMath.stepDown(1011.94), 1e-9)
    }

    @Test
    fun `stepper stays within range`() {
        assertEquals(BaroMath.QNH_MAX, BaroMath.stepUp(BaroMath.QNH_MAX), 0.0)
        assertEquals(BaroMath.QNH_MIN, BaroMath.stepDown(BaroMath.QNH_MIN), 0.0)
        assertTrue(BaroMath.isPlausibleQnh(1013.25))
        assertFalse(BaroMath.isPlausibleQnh(899.9))
        assertFalse(BaroMath.isPlausibleQnh(1100.1))
        assertFalse(BaroMath.isPlausibleQnh(Double.NaN))
    }

    // ── 格式 ──

    @Test
    fun `reference pressure keeps two decimals off the grid`() {
        assertEquals("1013.25", BaroMath.formatQnh(1013.25))
        assertEquals("1013.3", BaroMath.formatQnh(1013.3))
        assertEquals("1011.94", BaroMath.formatQnh(1011.9401737))
        assertEquals("1000.0", BaroMath.formatQnh(1000.0))
    }

    @Test
    fun `readings format with real minus signs`() {
        assertEquals("1013.2", BaroMath.formatPressure(1013.24))
        assertNull(BaroMath.formatPressure(Double.NaN))
        assertEquals("−12.3", BaroMath.formatAltitude(-12.34))
        assertEquals("0.0", BaroMath.formatAltitude(-0.04))
        assertEquals("+0.3", BaroMath.formatSigned(0.3))
        assertEquals("−1.2", BaroMath.formatSigned(-1.24))
        assertEquals("0.0", BaroMath.formatSigned(-0.04))
        assertEquals("0.0", BaroMath.formatSigned(0.04))
        assertNull(BaroMath.formatSigned(Double.POSITIVE_INFINITY))
        assertEquals("88.0", BaroMath.formatBoilingPoint(88.04))
        assertNull(BaroMath.formatBoilingPoint(Double.NaN))
        assertEquals("64", BaroMath.formatOxygen(64.02))
        assertNull(BaroMath.formatOxygen(Double.NaN))
    }
}
