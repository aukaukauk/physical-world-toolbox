package dev.toolbox.feature.armeasure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeasureFormatTest {

    @Test
    fun `lengths under a meter are centimeters with one decimal`() {
        assertEquals(MeasureText("87.3", MeasureUnit.CM), MeasureFormat.length(0.873f))
        assertEquals(MeasureText("0.0", MeasureUnit.CM), MeasureFormat.length(0f))
        assertEquals(MeasureText("5.0", MeasureUnit.CM), MeasureFormat.length(0.05f))
        assertEquals(MeasureText("99.9", MeasureUnit.CM), MeasureFormat.length(0.99949f))
    }

    @Test
    fun `lengths from a meter are meters with two decimals`() {
        assertEquals(MeasureText("1.42", MeasureUnit.M), MeasureFormat.length(1.4249f))
        assertEquals(MeasureText("12.30", MeasureUnit.M), MeasureFormat.length(12.3f))
        // 99.96 cm 四舍五入成 100.0 cm 时改用米，不显示「100.0 cm」
        assertEquals(MeasureText("1.00", MeasureUnit.M), MeasureFormat.length(0.9996f))
    }

    @Test
    fun `areas switch to square centimeters below a tenth of a square meter`() {
        assertEquals(MeasureText("1.96", MeasureUnit.M2), MeasureFormat.area(1.96f))
        assertEquals(MeasureText("850", MeasureUnit.CM2), MeasureFormat.area(0.085f))
        assertEquals(MeasureText("0.10", MeasureUnit.M2), MeasureFormat.area(0.09996f))
        assertEquals(MeasureText("0", MeasureUnit.CM2), MeasureFormat.area(0f))
    }

    @Test
    fun `missing and invalid values have no text`() {
        assertNull(MeasureFormat.length(null))
        assertNull(MeasureFormat.length(Float.NaN))
        assertNull(MeasureFormat.length(Float.POSITIVE_INFINITY))
        assertNull(MeasureFormat.length(-0.1f))
        assertNull(MeasureFormat.area(Float.NaN))
        assertNull(MeasureFormat.area(null))
    }

    @Test
    fun `headline follows the mode`() {
        assertEquals(MeasureUnit.M2, MeasureFormat.headline(MeasureMode.AREA, 2f)!!.unit)
        assertEquals(MeasureUnit.M, MeasureFormat.headline(MeasureMode.HEIGHT, 2f)!!.unit)
        assertEquals(MeasureUnit.M, MeasureFormat.headline(MeasureMode.DISTANCE, 2f)!!.unit)
    }
}
