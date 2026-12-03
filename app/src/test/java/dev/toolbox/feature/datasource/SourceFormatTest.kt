package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.DataSourceId
import org.junit.Assert.assertEquals
import org.junit.Test

/** 首页数据源一栏用的格式，行为不变。 */
class SourceFormatTest {

    @Test
    fun `numbers use the real minus sign and no negative zero`() {
        assertEquals("−40.0", SourceFormat.format(DataSourceId.MAGNETIC_FIELD, -40f))
        assertEquals("0.00", SourceFormat.format(DataSourceId.ACCELEROMETER, -0.001f))
        assertEquals("9.81", SourceFormat.format(DataSourceId.GRAVITY, 9.8066f))
        assertEquals("0.021", SourceFormat.format(DataSourceId.GYROSCOPE, 0.0214f))
        assertEquals("1013.3", SourceFormat.format(DataSourceId.PRESSURE, 1013.25f))
    }

    @Test
    fun `light keeps a decimal only below 10 lux`() {
        assertEquals("318", SourceFormat.format(DataSourceId.LIGHT, 318.4f))
        assertEquals("4.5", SourceFormat.format(DataSourceId.LIGHT, 4.46f))
    }

    @Test
    fun `hardware numbers keep four significant digits without exponent`() {
        assertEquals("40000", SourceFormat.hardwareNumber(40000f))
        assertEquals("5", SourceFormat.hardwareNumber(5f))
        assertEquals("19.61", SourceFormat.hardwareNumber(19.6133f))
        assertEquals("0.0001", SourceFormat.hardwareNumber(1.0E-4f))
    }
}
