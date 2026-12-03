package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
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
    fun `accelerometer follows the design`() {
        val l = builtin(DataSourceId.ACCELEROMETER)
        assertEquals(LayoutFamily.KNOWN, l.family)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(R.string.datasource_magnitude_a, l.panelLabel)
        assertEquals(ChartKind.AXES_WITH_MAGNITUDE, l.chart)
        assertEquals(AxisPolicy.Fixed(-4f, 12f), l.axis)
        assertEquals(listOf(0f, 9.81f), l.referenceLines)
        assertEquals(ScaleKind.ACCELERATION, l.scale)
        assertEquals(2, l.number.decimals)
        assertFalse(l.hasCells)
        assertEquals(RangeStyle.SYMMETRIC, l.rangeStyle)
    }

    @Test
    fun `each known sensor gets its own fixed axis and decimals`() {
        assertEquals(AxisPolicy.Fixed(-3f, 3f), builtin(DataSourceId.LINEAR_ACCELERATION).axis)
        assertEquals(AxisPolicy.Fixed(-1f, 1f), builtin(DataSourceId.GYROSCOPE).axis)
        assertEquals(3, builtin(DataSourceId.GYROSCOPE).number.decimals)
        assertEquals(AxisPolicy.Fixed(-60f, 100f), builtin(DataSourceId.MAGNETIC_FIELD).axis)
        assertTrue(builtin(DataSourceId.MAGNETIC_FIELD).calibrationLabel)
        assertEquals(ScaleKind.MAGNETIC, builtin(DataSourceId.MAGNETIC_FIELD).scale)
        assertEquals(R.string.datasource_magnitude_g, builtin(DataSourceId.GRAVITY).panelLabel)
        assertEquals(AxisPolicy.Light, builtin(DataSourceId.LIGHT).axis)
        assertEquals(AxisPolicy.Pressure, builtin(DataSourceId.PRESSURE).axis)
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
        assertEquals(R.string.datasource_legend_w, l.thickLegend)
    }

    @Test
    fun `proximity axis follows the reported range`() {
        val l = builtin(DataSourceId.PROXIMITY, maxRange = 5f)
        assertEquals(AxisPolicy.Proximity(5f), l.axis)
        assertEquals(5f, l.proximityMaxRange)
        assertNull(l.number.decimals)
        val broken = builtin(DataSourceId.PROXIMITY, maxRange = 0f)
        assertEquals(AxisPolicy.Nice(2f), broken.axis)
        assertNull(broken.proximityMaxRange)
    }

    @Test
    fun `a second instance of a known type uses the generic layout`() {
        val l = instance(1, "Gyroscope Bias (debug)")
        assertEquals(LayoutFamily.GENERIC, l.family)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(AxisPolicy.Nice(1f), l.axis)
        assertEquals(AxisPolicy.Nice(0.2f), instance(16).axis)
        assertEquals(AxisPolicy.Nice(), instance(65_537).axis)
        assertEquals(R.string.datasource_magnitude, l.panelLabel)
        assertEquals(R.string.datasource_generic_reference, l.note)
    }

    @Test
    fun `uncalibrated sensors list the bias after the three axes`() {
        val l = instance(16)
        assertEquals(PanelKind.MAGNITUDE, l.panel)
        assertEquals(3, l.firstCell)
        assertEquals(R.string.axis_x_drift, l.cellMeanings[3])
        assertEquals(3, l.number.decimals)
        assertEquals(R.string.unit_rad_s, l.unit)
    }

    @Test
    fun `game and geomagnetic rotation vectors show w and list extra components`() {
        for (type in listOf(15, 20)) {
            val l = instance(type)
            assertEquals(PanelKind.QUATERNION_W, l.panel)
            assertEquals(AxisPolicy.Fixed(-1f, 1f), l.axis)
            assertEquals(4, l.firstCell)
        }
        assertEquals(R.string.axis_heading_accuracy_rad, instance(20).cellMeanings[4])
    }

    @Test
    fun `single value types show the first component with its meaning`() {
        val temp = instance(13)
        assertEquals(PanelKind.SCALAR, temp.panel)
        assertEquals(R.string.axis_temperature, temp.panelLabel)
        assertEquals(R.string.unit_celsius, temp.unit)
        assertEquals(ChartKind.AXES, temp.chart)
        assertEquals(1, temp.chartAxes)
        assertEquals(1, temp.firstCell)
        assertEquals(RangeStyle.PLAIN, temp.rangeStyle)
        assertEquals(RangeStyle.FROM_ZERO, instance(12).rangeStyle)
    }

    @Test
    fun `step counter is not a design page but keeps its title meaning`() {
        val l = builtin(DataSourceId.STEP_COUNTER)
        assertEquals(LayoutFamily.GENERIC, l.family)
        assertEquals(R.string.axis_steps_since_boot, l.panelLabel)
        assertEquals(0, l.number.decimals)
    }

    @Test
    fun `types without a main value list every component`() {
        val orientation = instance(3)
        assertEquals(PanelKind.NONE, orientation.panel)
        assertEquals(ChartKind.AXES, orientation.chart)
        assertEquals(3, orientation.chartAxes)
        assertEquals(0, orientation.firstCell)
        assertFalse(orientation.channelMode)

        val pose = instance(28)
        assertEquals(PanelKind.NONE, pose.panel)
        assertTrue(pose.channelMode)
        assertEquals(R.string.axis_pose_tx, pose.cellMeanings[4])
    }

    @Test
    fun `vendor and unknown types show the raw array only`() {
        val vendor = instance(65_537)
        assertEquals(LayoutFamily.VENDOR, vendor.family)
        assertTrue(vendor.channelMode)
        assertFalse(vendor.showTools)
        assertNull(vendor.note)
        assertEquals(RangeStyle.PLAIN, vendor.rangeStyle)
        assertNull(vendor.number.decimals)

        val unknown = instance(99)
        assertEquals(LayoutFamily.UNKNOWN_TYPE, unknown.family)
        assertTrue(unknown.channelMode)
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

    @Test
    fun `proximity is near below the maximum range`() {
        assertEquals(true, proximityIsNear(0f, 5f))
        assertEquals(false, proximityIsNear(5f, 5f))
        assertEquals(true, proximityIsNear(3.2f, 10f))
        assertNull(proximityIsNear(0f, 0f))
        assertNull(proximityIsNear(0f, null))
        assertNull(proximityIsNear(Float.NaN, 5f))
    }

    @Test
    fun `reference scales map values onto the bar`() {
        assertEquals(0.4905f, scalePosition(ScaleKind.ACCELERATION, 9.81f), 1e-4f)
        assertEquals(0.5f, scalePosition(ScaleKind.MAGNETIC, 60f), 1e-6f)
        assertEquals(0f, scalePosition(ScaleKind.LIGHT, 0f), 0f)
        assertEquals(0.6f, scalePosition(ScaleKind.LIGHT, 1000f), 1e-5f)
        assertEquals(1f, scalePosition(ScaleKind.LIGHT, 100_000f), 1e-5f)
    }
}
