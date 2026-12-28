package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.SensorAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorRecordingTest {

    /** 假的资源：分量含义按资源号给出可辨认的名字，单位同理。 */
    private val text: (Int) -> String = { id ->
        when (id) {
            R.string.axis_x -> "X"
            R.string.axis_y -> "Y"
            R.string.axis_z -> "Z"
            R.string.axis_qx -> "x"
            R.string.axis_qw -> "w"
            R.string.unit_m_s2 -> "m/s²"
            R.string.unit_lux -> "lx"
            R.string.unit_kelvin -> "K"
            R.string.unit_rad_s -> "rad/s"
            else -> "res$id"
        }
    }

    private fun builtin(id: DataSourceId): Triple<SensorLayout, Int, dev.toolbox.core.catalog.SensorTypeInfo?> {
        val type = SensorTypes.typeOf(id)!!
        return Triple(SensorLayouts.of(id.key, type, SensorTypes[type], 10f), type, SensorTypes[type])
    }

    private fun vendorLayout() =
        SensorLayouts.of(SourceKey.Sensor(65_570, "Motion Gesture", "oplus", wakeUp = false), 65_570, null, 1f)

    private fun assertValid(columns: List<RecordColumn>, spec: SensorRowSpec) {
        assertEquals(spec.width, columns.size)
        assertEquals(columns.size, columns.map { it.key }.toSet().size)
        assertTrue(columns.all { Regex("[a-z0-9_]+").matches(it.key) })
    }

    @Test
    fun `accelerometer records three axes, magnitude and accuracy`() {
        val (layout, _, info) = builtin(DataSourceId.ACCELEROMETER)
        val spec = SensorRecording.spec(layout, 3)
        assertEquals(SensorRowSpec(components = 3, magnitude = true, lengthColumn = false), spec)
        val columns = SensorRecording.columns(spec, info, "加速度计", text)
        assertValid(columns, spec)
        assertEquals(listOf("x", "y", "z", "magnitude", "accuracy"), columns.map { it.key })
        assertEquals("加速度计 X 轴（设备坐标系）", columns[0].label)
        assertEquals("m/s²", columns[0].unit)
        assertEquals("m/s²", columns[3].unit)
        assertNull(columns[4].unit)

        val out = DoubleArray(spec.width)
        SensorRecording.fill(spec, floatArrayOf(3f, 4f, 0f), SensorAccuracy.MEDIUM, out)
        assertEquals(listOf(3.0, 4.0, 0.0, 5.0, 2.0), out.toList())
    }

    @Test
    fun `light is a single value with no magnitude`() {
        val (layout, _, info) = builtin(DataSourceId.LIGHT)
        val spec = SensorRecording.spec(layout, 1)
        assertEquals(SensorRowSpec(1, magnitude = false, lengthColumn = false), spec)
        val columns = SensorRecording.columns(spec, info, "光线", text)
        assertValid(columns, spec)
        assertEquals("illuminance", columns[0].key)
        assertEquals("lx", columns[0].unit)
    }

    @Test
    fun `rotation vector records every component it reports`() {
        val (layout, _, info) = builtin(DataSourceId.ROTATION_VECTOR)
        val spec = SensorRecording.spec(layout, 5)
        assertFalse(spec.magnitude)
        val columns = SensorRecording.columns(spec, info, "旋转向量", text)
        assertValid(columns, spec)
        assertEquals(listOf("qx", "qy", "qz", "qw", "v4", "accuracy"), columns.map { it.key })
        assertEquals("旋转向量 四元数 x 分量", columns[0].label)
        assertEquals("旋转向量 四元数 w 分量", columns[3].label)
        // 航向精度的单位已经写在含义里，不再另给单位
        assertNull(columns[4].unit)
        // 早期设备只报三个分量：只录三个，不补出 w
        assertEquals(3, SensorRecording.spec(layout, 3).components)
    }

    @Test
    fun `uncalibrated gyroscope keeps the bias components`() {
        val type = android.hardware.Sensor.TYPE_GYROSCOPE_UNCALIBRATED
        val info = SensorTypes[type]
        val layout = SensorLayouts.of(SourceKey.Sensor(type, "Gyro Uncal", "ST", false), type, info, 34f)
        val spec = SensorRecording.spec(layout, 6)
        assertTrue(spec.magnitude)
        val columns = SensorRecording.columns(spec, info, "陀螺仪（未校准）", text)
        assertValid(columns, spec)
        assertEquals(listOf("x", "y", "z", "v3", "v4", "v5", "magnitude", "accuracy"), columns.map { it.key })
        assertTrue(columns.take(6).all { it.unit == "rad/s" })
    }

    @Test
    fun `limited axes flags have no unit`() {
        val type = SensorTypes.TYPE_ACCELEROMETER_LIMITED_AXES
        val info = SensorTypes[type]
        val layout = SensorLayouts.of(SourceKey.Sensor(type, "Acc Limited", "ST", false), type, info, 34f)
        val spec = SensorRecording.spec(layout, 6)
        val columns = SensorRecording.columns(spec, info, "加速度计（部分轴）", text)
        assertValid(columns, spec)
        assertEquals("m/s²", columns[0].unit)
        assertNull(columns[3].unit)
    }

    @Test
    fun `vendor sensors record values i and the array length`() {
        val layout = vendorLayout()
        val spec = SensorRecording.spec(layout, 16)
        assertEquals(SensorRowSpec(16, magnitude = false, lengthColumn = true), spec)
        val columns = SensorRecording.columns(spec, null, "Motion Gesture", text)
        assertValid(columns, spec)
        assertEquals("Motion Gesture values[0]", columns[0].label)
        assertEquals("Motion Gesture values[15]", columns[15].label)
        assertTrue(columns.take(16).all { it.unit == null })
        assertEquals("array_length", columns.last().key)
        assertTrue(columns.last().label.contains("16"))
    }

    @Test
    fun `a quantity named like its sensor is written once`() {
        // 相对湿度传感器的量也叫「相对湿度」：列名不写成「相对湿度 相对湿度」
        val type = 12 // Sensor.TYPE_RELATIVE_HUMIDITY
        val info = SensorTypes[type]!!
        val layout = SensorLayouts.of(SourceKey.Sensor(type, "Humidity", "AOSP", wakeUp = false), type, info, 100f)
        val spec = SensorRecording.spec(layout, 1)
        val quantity = text(info.axes[0])
        assertEquals(quantity, SensorRecording.columns(spec, info, quantity, text)[0].label)
        assertEquals("湿度计 $quantity", SensorRecording.columns(spec, info, "湿度计", text)[0].label)
    }

    @Test
    fun `array length changes during a recording`() {
        val spec = SensorRecording.spec(vendorLayout(), 3)
        val out = DoubleArray(spec.width)
        // 变短：缺的格子是 NaN，长度一列照实写
        SensorRecording.fill(spec, floatArrayOf(1f, 2f), SensorAccuracy.HIGH, out)
        assertEquals(1.0, out[0], 0.0)
        assertEquals(2.0, out[1], 0.0)
        assertTrue(out[2].isNaN())
        assertEquals(3.0, out[3], 0.0)
        assertEquals(2.0, out[4], 0.0)
        // 变长：多出的分量不录
        SensorRecording.fill(spec, floatArrayOf(1f, 2f, 3f, 4f, 5f), SensorAccuracy.LOW, out)
        assertEquals(listOf(1.0, 2.0, 3.0, 1.0, 5.0), out.toList())
    }

    @Test
    fun `non finite components and short three axis readings become nan`() {
        val (layout, _, _) = builtin(DataSourceId.MAGNETIC_FIELD)
        val spec = SensorRecording.spec(layout, 3)
        val out = DoubleArray(spec.width)
        SensorRecording.fill(spec, floatArrayOf(Float.NaN, 1f, 2f), SensorAccuracy.UNRELIABLE, out)
        assertTrue(out[0].isNaN())
        assertTrue(out[3].isNaN()) // 合成值
        assertEquals(0.0, out[4], 0.0)
    }

    @Test
    fun `accuracy codes follow SensorManager`() {
        assertEquals(-1.0, SensorRecording.accuracyCode(SensorAccuracy.NO_CONTACT), 0.0)
        assertEquals(0.0, SensorRecording.accuracyCode(SensorAccuracy.UNRELIABLE), 0.0)
        assertEquals(1.0, SensorRecording.accuracyCode(SensorAccuracy.LOW), 0.0)
        assertEquals(2.0, SensorRecording.accuracyCode(SensorAccuracy.MEDIUM), 0.0)
        assertEquals(3.0, SensorRecording.accuracyCode(SensorAccuracy.HIGH), 0.0)
    }

    @Test
    fun `components are capped at the channel limit`() {
        val spec = SensorRecording.spec(vendorLayout(), 500)
        assertEquals(SensorRecording.MAX_COMPONENTS, spec.components)
        assertValid(SensorRecording.columns(spec, null, "x", text), spec)
    }

    @Test
    fun `every standard type gets valid unique columns`() {
        for (info in SensorTypes.all) {
            val layout = SensorLayouts.of(SourceKey.Sensor(info.type, "S", "V", false), info.type, info, 1f)
            for (length in listOf(1, 3, info.axes.size, info.axes.size + 2)) {
                if (length < 1) continue
                val spec = SensorRecording.spec(layout, length)
                assertValid(SensorRecording.columns(spec, info, "S", text), spec)
            }
        }
    }

    @Test
    fun `back colour temperature records the whole array with a unit for each known value`() {
        val info = SensorTypes.of(65_570, SensorTypes.BACK_CCT)
        val layout = SensorLayouts.of(SourceKey.Sensor(65_570, "cct", "V", wakeUp = false), 65_570, info, 1f)
        val spec = SensorRecording.spec(layout, 4)
        val columns = SensorRecording.columns(spec, info, "后置色温", text)
        assertValid(columns, spec)
        assertEquals(listOf("illuminance", "cct", "v2", "v3", "accuracy"), columns.map { it.key })
        assertEquals(listOf("lx", "K", null, null, null), columns.map { it.unit })
        // 太暗时的色温也照原样录
        val out = DoubleArray(spec.width)
        SensorRecording.fill(spec, floatArrayOf(3f, 662_000f, 1f, 2f), SensorAccuracy.HIGH, out)
        assertEquals(listOf(3.0, 662_000.0, 1.0, 2.0, 3.0), out.toList())
    }
}
