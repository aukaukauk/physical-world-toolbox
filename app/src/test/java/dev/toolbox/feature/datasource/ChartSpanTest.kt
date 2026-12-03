package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.RollingHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChartSpanTest {

    private fun history(vararg points: FloatArray): HistorySnapshot {
        val h = RollingHistory(points.first().size)
        points.forEachIndexed { i, p -> h.add(i * 100_000_000L, p) }
        return h.snapshot()
    }

    @Test
    fun `fixed axes ignore the data`() {
        assertEquals(ChartSpan(-4f, 12f), resolveSpan(AxisPolicy.Fixed(-4f, 12f), null, null))
        assertEquals(ChartSpan(-4f, 12f), resolveSpan(AxisPolicy.Fixed(-4f, 12f), -100f, 100f))
    }

    @Test
    fun `adaptive axes need data`() {
        assertNull(resolveSpan(AxisPolicy.Nice(), null, null))
        assertNull(resolveSpan(AxisPolicy.Light, Float.NaN, Float.NaN))
    }

    @Test
    fun `light starts at zero and grows in 1 2 5 steps above 600 lux`() {
        assertEquals(ChartSpan(0f, 600f), resolveSpan(AxisPolicy.Light, 10f, 318f))
        assertEquals(ChartSpan(0f, 600f), resolveSpan(AxisPolicy.Light, 600f, 600f))
        assertEquals(ChartSpan(0f, 1000f), resolveSpan(AxisPolicy.Light, 0f, 601f))
        assertEquals(ChartSpan(0f, 2000f), resolveSpan(AxisPolicy.Light, 0f, 1234f))
        assertEquals(ChartSpan(0f, 50_000f), resolveSpan(AxisPolicy.Light, 0f, 32_000f))
    }

    @Test
    fun `pressure centres on the reading with at least one and a half hectopascal`() {
        assertEquals(ChartSpan(1012.5f, 1014f), resolveSpan(AxisPolicy.Pressure, 1013.2f, 1013.3f))
        assertEquals(ChartSpan(1004f, 1006f), resolveSpan(AxisPolicy.Pressure, 1005f, 1005f))
        val wide = resolveSpan(AxisPolicy.Pressure, 1000f, 1010f)!!
        // 变化大时留两成余量：1000–1010 → 999–1011
        assertEquals(999f, wide.lo, 1e-3f)
        assertEquals(1011f, wide.hi, 1e-3f)
    }

    @Test
    fun `proximity spans one past the range and grows when readings exceed it`() {
        assertEquals(ChartSpan(-1f, 6f), resolveSpan(AxisPolicy.Proximity(5f), null, null))
        assertEquals(ChartSpan(-1f, 6f), resolveSpan(AxisPolicy.Proximity(5f), 0f, 5f))
        // 模拟器报量程 1 cm，读数却是 3 cm
        assertEquals(ChartSpan(-1f, 4f), resolveSpan(AxisPolicy.Proximity(1f), 3f, 3f))
        assertEquals(ChartSpan(-1f, 5f), resolveSpan(AxisPolicy.Proximity(1f), 0f, 3.2f))
    }

    @Test
    fun `nice axes round to readable steps`() {
        assertEquals(ChartSpan(20f, 24f), niceSpan(22f, 22f))
        assertEquals(ChartSpan(-1f, 1f), niceSpan(0f, 0f))
        assertEquals(ChartSpan(38f, 42f), niceSpan(40f, 40f))
        assertEquals(ChartSpan(0f, 10f), resolveSpan(AxisPolicy.Nice(), 0.2f, 9.807f, listOf(0f)))
        assertEquals(ChartSpan(-50f, 150f), niceSpan(-5.2f, 123.4f))
    }

    @Test
    fun `a minimum span keeps sensor noise flat`() {
        // 静止的未校准陀螺仪：±0.001 rad/s 的噪声，纵轴至少 0.2 宽，以 0 为中心
        assertEquals(ChartSpan(-0.1f, 0.1f), resolveSpan(AxisPolicy.Nice(0.2f), -0.0008f, 0.0015f, listOf(0f)))
        // 恒定的温度：至少 2 °C 宽，围绕读数
        assertEquals(ChartSpan(4f, 6f), resolveSpan(AxisPolicy.Nice(2f), 5f, 5f))
        // 数据本身比最小宽度宽时不受影响
        assertEquals(ChartSpan(-50f, 150f), niceSpan(-5.2f, 123.4f, minSpan = 10f))
    }

    @Test
    fun `nice steps are 1 2 2_5 or 5 times a power of ten`() {
        assertEquals(1f, niceStep(0.8f), 0f)
        assertEquals(2f, niceStep(1.5f), 0f)
        assertEquals(2.5f, niceStep(2.49f), 1e-6f)
        assertEquals(5f, niceStep(3f), 0f)
        assertEquals(10f, niceStep(6f), 0f)
        assertEquals(0.05f, niceStep(0.04f), 1e-7f)
        assertEquals(1f, niceStep(0f), 0f)
    }

    @Test
    fun `three axis charts include the magnitude line`() {
        val type = SensorTypes.typeOf(DataSourceId.ACCELEROMETER)!!
        val generic = SensorLayouts.of(SourceKey.Sensor(type, "Second", "V", false), type, SensorTypes[type], 1f)
        val span = chartSpan(generic, history(floatArrayOf(0.3f, 0.2f, 9.8f), floatArrayOf(0.3f, 0.2f, 9.8f)), 0)
        assertEquals(ChartSpan(0f, 10f), span)
    }

    @Test
    fun `channel charts use the selected component and clamp it`() {
        val vendor = SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", false), 70_000, null, 1f)
        val h = history(floatArrayOf(0f, 100f), floatArrayOf(1f, 200f))
        assertEquals(niceSpan(0f, 1f), chartSpan(vendor, h, 0))
        assertEquals(niceSpan(100f, 200f), chartSpan(vendor, h, 1))
        assertEquals(niceSpan(100f, 200f), chartSpan(vendor, h, 9))
    }

    @Test
    fun `empty history gives no adaptive axis but keeps fixed ones`() {
        val accel = SensorLayouts.of(DataSourceId.ACCELEROMETER.key, 1, SensorTypes[1], 1f)
        assertEquals(ChartSpan(-4f, 12f), chartSpan(accel, HistorySnapshot.empty(3), 0))
        val light = SensorLayouts.of(DataSourceId.LIGHT.key, 5, SensorTypes[5], 1f)
        assertNull(chartSpan(light, HistorySnapshot.empty(1), 0))
    }
}
