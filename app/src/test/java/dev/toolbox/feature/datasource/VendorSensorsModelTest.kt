package dev.toolbox.feature.datasource

import android.hardware.Sensor
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VendorSensorsModelTest {

    private fun raw(
        type: Int,
        name: String,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        stringType: String = "com.vendor.sensor.$type",
        vendor: String = "Vendor",
        minDelayMicros: Int = 10_000,
        default: Boolean = false,
    ) = RawSensor(
        type, stringType, name, vendor, false, mode, default,
        SensorHardwareInfo(
            name = name, vendor = vendor, version = 1, maximumRange = 1f, resolution = 1f,
            powerMilliAmps = 0.1f, minDelayMicros = minDelayMicros, reportingMode = mode, isWakeUp = false,
            requestedPeriodMicros = 20_000, type = type, stringType = stringType,
        ),
    )

    @Test
    fun `only vendor sensors, readable ones first, then by name`() {
        val entries = SensorListing.build(
            listOf(
                raw(Sensor.TYPE_ACCELEROMETER, "Accel", stringType = "android.sensor.accelerometer", default = true),
                raw(65_600, "pickup gesture", mode = ReportingMode.ONE_SHOT, minDelayMicros = -1),
                raw(65_571, "qti.sensor.amd_lite", mode = ReportingMode.ON_CHANGE, minDelayMicros = 0),
                raw(65_572, "Ambient fusion"),
                raw(65_573, "ambient Fusion", stringType = "com.vendor.sensor.b"),
            ),
        )
        val rows = vendorSensorRows(entries)
        assertEquals(
            listOf("Ambient fusion", "ambient Fusion", "qti.sensor.amd_lite", "pickup gesture"),
            rows.map { it.name },
        )
        // 名字不分大小写相同时按字符串类型
        assertEquals(listOf("com.vendor.sensor.65572", "com.vendor.sensor.b"), rows.take(2).map { it.stringType })
        assertTrue(rows.all { it.key is SourceKey.Sensor })
    }

    @Test
    fun `one vendor sensor is still a list and none is empty`() {
        val one = SensorListing.build(listOf(raw(65_572, "Ambient fusion")))
        assertEquals(1, vendorSensorRows(one).size)
        val none = SensorListing.build(listOf(raw(Sensor.TYPE_LIGHT, "Light", stringType = "android.sensor.light")))
        assertTrue(vendorSensorRows(none).isEmpty())
    }

    @Test
    fun `rows carry vendor, type and rate or mode`() {
        val rows = vendorSensorRows(
            SensorListing.build(
                listOf(
                    raw(65_572, " Ambient fusion ", vendor = " Xiaomi ", minDelayMicros = 10_000),
                    raw(65_571, "amd", mode = ReportingMode.ON_CHANGE, stringType = "", vendor = "", minDelayMicros = 0),
                    raw(65_574, "stream", minDelayMicros = 0),
                ),
            ),
        ).associateBy { it.type }
        val fusion = rows.getValue(65_572)
        assertEquals("Ambient fusion", fusion.name)
        assertEquals("Xiaomi", fusion.vendor)
        assertEquals("com.vendor.sensor.65572", fusion.stringType)
        assertEquals(VendorRate.Max(100f), fusion.rate)
        val amd = rows.getValue(65_571)
        // 没有字符串类型时界面写类型编号
        assertNull(amd.stringType)
        assertEquals("", amd.vendor)
        assertEquals(VendorRate.Mode(ReportingMode.ON_CHANGE), amd.rate)
        // 连续上报但没有给最快间隔：写上报方式
        assertEquals(VendorRate.Mode(ReportingMode.CONTINUOUS), rows.getValue(65_574).rate)
    }

    @Test
    fun `rate tag only for continuous sensors with a known rate`() {
        assertEquals(VendorRate.Max(50f), vendorRate(ReportingMode.CONTINUOUS, 50f))
        assertEquals(VendorRate.Mode(ReportingMode.CONTINUOUS), vendorRate(ReportingMode.CONTINUOUS, null))
        assertEquals(VendorRate.Mode(ReportingMode.CONTINUOUS), vendorRate(ReportingMode.CONTINUOUS, Float.NaN))
        assertEquals(VendorRate.Mode(ReportingMode.SPECIAL), vendorRate(ReportingMode.SPECIAL, 50f))
        assertEquals(VendorRate.Mode(ReportingMode.ONE_SHOT), vendorRate(ReportingMode.ONE_SHOT, null))
    }
}
