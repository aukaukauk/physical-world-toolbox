package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.ui.SourceGauge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorPictureTest {

    private val accelerometer = SensorLayouts.of(DataSourceId.ACCELEROMETER.key, 1, SensorTypes[1], 78f)
    private val gyroscope = SensorLayouts.of(DataSourceId.GYROSCOPE.key, 4, SensorTypes[4], 35f)
    private val uncalibrated = SensorLayouts.of(SourceKey.Sensor(16, "Gyroscope Uncalibrated", "Vendor", false), 16, SensorTypes[16], 35f)
    private val raw = SensorLayouts.of(SourceKey.Sensor(65_600, "raw", "Vendor", false), 65_600, null, null)

    private fun state(layout: SensorLayout, gauge: SourceGauge, values: List<Float>?, panel: List<Float>? = null) = SensorDetailUiState(
        title = DetailTitle.Raw("传感器"),
        layout = layout,
        gauge = gauge,
        reading = values?.let { LiveReading(it, 50f, SensorAccuracy.HIGH) },
        panel = panel,
    )

    private fun same(a: SensorDetailUiState, b: SensorDetailUiState): Boolean = SensorPicture(a).looksLike(SensorPicture(b))

    @Test
    fun `digits nobody can see do not wake the page`() {
        val a = state(accelerometer, SourceGauge.ACCELERATION, listOf(0.231f, 0.064f, 9.79f), listOf(0.2131f, 0.0811f, 9.8021f))
        val b = state(accelerometer, SourceGauge.ACCELERATION, listOf(0.198f, 0.092f, 9.81f), listOf(0.2142f, 0.0808f, 9.8019f))
        assertEquals(listOf("9.80", "+0.21", "+0.08", "+9.80"), shownNumbers(a))
        assertTrue(same(a, b))
        // 有一位数字变了
        assertFalse(same(a, b.copy(panel = listOf(0.2160f, 0.0808f, 9.8019f))))
    }

    @Test
    fun `the gauge can move while the digits stay`() {
        // 陀螺仪转得很慢时弧长变得快：三位小数都是 0，弧已经长了一截
        val a = state(gyroscope, SourceGauge.ROTATION, listOf(0f, 0f, -0.0001f))
        val b = state(gyroscope, SourceGauge.ROTATION, listOf(0f, 0f, -0.0004f))
        assertEquals(shownNumbers(a), shownNumbers(b))
        assertFalse(same(a, b))
    }

    @Test
    fun `everything besides the reading is compared as is`() {
        val a = state(accelerometer, SourceGauge.ACCELERATION, listOf(0f, 0f, 9.8f))
        assertTrue(same(a, a.copy()))
        assertFalse(same(a, a.copy(waiting = true)))
        assertFalse(same(a, a.copy(blocker = Blocker.RegisterFailed)))
        assertFalse(same(a, a.copy(fields = listOf(InfoField(InfoKind.RATE, InfoValue.Text("50"))))))
        assertFalse(same(a, a.copy(reading = null)))
        assertFalse(same(a.copy(reading = null), a))
    }

    @Test
    fun `raw arrays compare every row on screen and nothing below`() {
        val values = List(70) { it + 0.23456f }
        fun changed(index: Int, value: Float) = state(raw, SourceGauge.VENDOR, values.toMutableList().also { it[index] = value })
        val a = state(raw, SourceGauge.VENDOR, values)
        assertEquals(SensorLayouts.MAX_LANES, shownNumbers(a).size)
        assertEquals("1.235", shownNumbers(a)[1])
        assertTrue(same(a, changed(1, 1.2347f)))
        assertFalse(same(a, changed(1, 1.2371f)))
        // 第 65 个往后不画，录制里有
        assertTrue(same(a, changed(66, 0f)))
        assertFalse(same(a, state(raw, SourceGauge.VENDOR, values.dropLast(1))))
    }

    @Test
    fun `values listed on the fact card count too`() {
        val a = state(uncalibrated, SourceGauge.ROTATION, listOf(0.01f, -0.02f, 0.003f, 0.0011f, -0.0004f, 0.0002f))
        assertEquals(listOf("0.001", "0.000", "0.000"), shownNumbers(a).takeLast(3))
        assertFalse(same(a, state(uncalibrated, SourceGauge.ROTATION, listOf(0.01f, -0.02f, 0.003f, 0.0021f, -0.0004f, 0.0002f))))
        assertTrue(same(a, state(uncalibrated, SourceGauge.ROTATION, listOf(0.01f, -0.02f, 0.003f, 0.0012f, -0.0004f, 0.0002f))))
    }
}
