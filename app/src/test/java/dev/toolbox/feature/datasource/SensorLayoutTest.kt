package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.ui.components.ChartRange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorLayoutTest {

    private fun builtin(id: DataSourceId, maxRange: Float? = null): SensorLayout {
        val type = SensorTypes.typeOf(id)!!
        return SensorLayouts.of(id.key, type, SensorTypes[type], maxRange)
    }

    private fun instance(type: Int, name: String = "Sensor $type"): SensorLayout =
        SensorLayouts.of(SourceKey.Sensor(type, name, "Vendor", wakeUp = false), type, SensorTypes[type], 10f)

    @Test
    fun `accelerometer shows the magnitude and three axes`() {
        val l = builtin(DataSourceId.ACCELEROMETER)
        assertEquals(LayoutFamily.KNOWN, l.family)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(ChartKind.AXES, l.chart)
        assertEquals(3, l.chartAxes)
        assertEquals(listOf(R.string.axis_x, R.string.axis_y, R.string.axis_z), l.axisLabels)
        assertEquals(ChartRange.AtLeast(-5f, 15f), l.axis)
        assertEquals(2, l.number.decimals)
        assertEquals(SensorLayout.NO_EXTRAS, l.extrasFrom)
        assertEquals(RangeStyle.SYMMETRIC, l.rangeStyle)
    }

    @Test
    fun `each known sensor gets its own range and decimals`() {
        assertEquals(ChartRange.AtLeast(-3f, 3f), builtin(DataSourceId.LINEAR_ACCELERATION).axis)
        assertEquals(ChartRange.AtLeast(-1f, 1f), builtin(DataSourceId.GYROSCOPE).axis)
        assertEquals(3, builtin(DataSourceId.GYROSCOPE).number.decimals)
        assertEquals(ChartRange.AtLeast(-60f, 60f), builtin(DataSourceId.MAGNETIC_FIELD).axis)
        assertTrue(builtin(DataSourceId.MAGNETIC_FIELD).calibrationLabel)
        assertEquals(ChartRange.AtLeast(0f, 100f, padding = 0.2f), builtin(DataSourceId.LIGHT).axis)
        assertEquals(1, builtin(DataSourceId.LIGHT).chartAxes)
        assertEquals(ChartRange.Auto(minSpan = 1.5f), builtin(DataSourceId.PRESSURE).axis)
        assertEquals(2, builtin(DataSourceId.PRESSURE).number.decimals)
        assertEquals(RangeStyle.FROM_ZERO, builtin(DataSourceId.PRESSURE).rangeStyle)
    }

    @Test
    fun `rotation vector shows w with lowercase axes`() {
        val l = builtin(DataSourceId.ROTATION_VECTOR)
        assertEquals(PanelKind.QUATERNION_W, l.panel)
        assertEquals(ChartKind.QUATERNION, l.chart)
        assertEquals(4, l.chartAxes)
        assertEquals(listOf(R.string.axis_qx, R.string.axis_qy, R.string.axis_qz), l.axisLabels)
        assertNull(l.unit)
    }

    @Test
    fun `proximity axis follows the reported range`() {
        val l = builtin(DataSourceId.PROXIMITY, maxRange = 5f)
        assertEquals(ChartRange.AtLeast(0f, 5f), l.axis)
        assertEquals(5f, l.proximityMaxRange)
        assertNull(l.number.decimals)
        val broken = builtin(DataSourceId.PROXIMITY, maxRange = 0f)
        assertEquals(ChartRange.Auto(2f), broken.axis)
        assertNull(broken.proximityMaxRange)
    }

    @Test
    fun `a second instance of a known type uses the generic layout`() {
        val l = instance(1, "Gyroscope Bias (debug)")
        assertEquals(LayoutFamily.GENERIC, l.family)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(ChartRange.AtLeast(-5f, 15f), l.axis)
        assertEquals(ChartRange.AtLeast(-1f, 1f), instance(16).axis)
        assertEquals(ChartRange.Auto(), instance(65_537).axis)
        assertEquals(R.string.datasource_generic_reference, l.note)
    }

    @Test
    fun `uncalibrated sensors list the bias after the three axes`() {
        val l = instance(16)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(3, l.extrasFrom)
        assertEquals(R.string.axis_x_drift, l.cellMeanings[3])
        assertEquals(3, l.number.decimals)
        assertEquals(R.string.unit_rad_s, l.unit)
    }

    @Test
    fun `game and geomagnetic rotation vectors show w and list extra components`() {
        for (type in listOf(15, 20)) {
            val l = instance(type)
            assertEquals(PanelKind.QUATERNION_W, l.panel)
            assertEquals(ChartRange.AtLeast(-1f, 1f), l.axis)
            assertEquals(4, l.extrasFrom)
        }
        assertEquals(R.string.axis_heading_accuracy_rad, instance(20).cellMeanings[4])
    }

    @Test
    fun `single value types show the first component with its meaning`() {
        val temp = instance(13)
        assertEquals(PanelKind.SCALAR, temp.panel)
        assertEquals(R.string.unit_celsius, temp.unit)
        assertEquals(ChartKind.AXES, temp.chart)
        assertEquals(1, temp.chartAxes)
        assertEquals(1, temp.extrasFrom)
        assertEquals(RangeStyle.PLAIN, temp.rangeStyle)
        assertEquals(RangeStyle.FROM_ZERO, instance(12).rangeStyle)
    }

    @Test
    fun `step counter is not a design page but keeps its title meaning`() {
        val l = builtin(DataSourceId.STEP_COUNTER)
        assertEquals(LayoutFamily.GENERIC, l.family)
        assertEquals(PanelKind.SCALAR, l.panel)
        assertEquals(0, l.number.decimals)
    }

    @Test
    fun `types without a main value get one lane per component`() {
        for (type in listOf(3, 28)) {
            val l = instance(type)
            assertEquals(PanelKind.NONE, l.panel)
            assertEquals(ChartKind.LANES, l.chart)
            assertEquals(SensorLayout.NO_EXTRAS, l.extrasFrom)
        }
        assertEquals(R.string.axis_azimuth, instance(3).cellMeanings[0])
        assertEquals(R.string.axis_pose_tx, instance(28).cellMeanings[4])
    }

    @Test
    fun `vendor and unknown types show the raw array only`() {
        val vendor = instance(65_537)
        assertEquals(LayoutFamily.VENDOR, vendor.family)
        assertEquals(ChartKind.LANES, vendor.chart)
        assertFalse(vendor.showTools)
        assertNull(vendor.note)
        assertEquals(RangeStyle.PLAIN, vendor.rangeStyle)
        assertNull(vendor.number.decimals)

        val unknown = instance(99)
        assertEquals(LayoutFamily.UNKNOWN_TYPE, unknown.family)
        assertEquals(ChartKind.LANES, unknown.chart)
    }

    @Test
    fun `panel value is the magnitude, w or the first component`() {
        assertEquals(13f, panelValue(builtin(DataSourceId.ACCELEROMETER), listOf(3f, 4f, 12f))!!, 1e-5f)
        assertEquals(318f, panelValue(builtin(DataSourceId.LIGHT), listOf(318f, 0f))!!, 0f)
        val rot = builtin(DataSourceId.ROTATION_VECTOR)
        assertEquals(0.5f, panelValue(rot, listOf(0.5f, 0.5f, 0.5f, 0.5f, 0.1f))!!, 0f)
        // 只有 x、y、z 时按平方和为 1 补出 w
        assertEquals(0.5f, panelValue(rot, listOf(0.5f, 0.5f, 0.5f))!!, 1e-5f)
        assertNull(panelValue(instance(3), listOf(1f, 2f, 3f)))
        assertNull(panelValue(builtin(DataSourceId.ACCELEROMETER), emptyList()))
        assertNull(panelValue(builtin(DataSourceId.ACCELEROMETER), listOf(1f, Float.NaN, 0f)))
    }

    @Test
    fun `history gets a w component only when the quaternion lacks one`() {
        val rot = builtin(DataSourceId.ROTATION_VECTOR)
        val three = floatArrayOf(0.5f, 0.5f, 0.5f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f), historyValues(rot, three), 1e-5f)
        val four = floatArrayOf(0f, 0f, 0f, 1f)
        assertSame(four, historyValues(rot, four))
        val accel = floatArrayOf(1f, 2f, 3f)
        assertSame(accel, historyValues(builtin(DataSourceId.ACCELEROMETER), accel))
    }

    private fun vendor(stringType: String): SensorLayout =
        SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", wakeUp = false), 70_000, SensorTypes.of(70_000, stringType), 10f)

    @Test
    fun `back light looks like the front one`() {
        val l = vendor(SensorTypes.BACK_LIGHT)
        val front = builtin(DataSourceId.LIGHT)
        assertEquals(PanelKind.SCALAR, l.panel)
        assertEquals(listOf(front.unit, front.number, front.axis, front.chart), listOf(l.unit, l.number, l.axis, l.chart))
        assertFalse(hasExtras(l))
        assertEquals(R.string.source_back_light_reference, l.note)
    }

    @Test
    fun `back colour temperature charts kelvin and lists the lux of the same reading`() {
        val l = vendor(SensorTypes.BACK_CCT)
        assertEquals(R.string.unit_kelvin, l.unit)
        assertEquals(1, l.chartAxes)
        val good = floatArrayOf(318f, 4870f, 12f)
        val dark = floatArrayOf(3f, 4870f, 12f)
        assertEquals(4870f, panelValue(l, good.toList()))
        assertNull(panelValue(l, dark.toList()))
        assertArrayEquals(floatArrayOf(4870f), historyValues(l, good), 0f)
        assertTrue(historyValues(l, dark).single().isNaN())
        assertEquals(listOf(ExtraValue(0, R.string.axis_illuminance, 318f, R.string.unit_lux)), extraValues(l, good.toList()))
        assertTrue(extraValues(l, emptyList()).isEmpty())
    }

    @Test
    fun `laser distance charts only distances it can trust`() {
        val l = vendor(SensorTypes.TOF)
        assertEquals(R.string.unit_mm, l.unit)
        assertEquals(1, l.chartAxes)
        assertFalse(hasExtras(l))
        val good = floatArrayOf(2327f, 0f, 2320f, 2334f, 0.0447f, 2.39f)
        val bad = floatArrayOf(1346f, 0f, 1294.25f, 1397.75f, 0.002f, 17.28f)
        assertEquals(2327f, panelValue(l, good.toList()))
        assertArrayEquals(floatArrayOf(2327f), historyValues(l, good), 0f)
        assertTrue(historyValues(l, bad).single().isNaN())
    }

    @Test
    fun `unknown vendor sensors stay raw`() {
        assertEquals(LayoutFamily.VENDOR, vendor("xiaomi.sensor.back_cct").family)
    }
}
