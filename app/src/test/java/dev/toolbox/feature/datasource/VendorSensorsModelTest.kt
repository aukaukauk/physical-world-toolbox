package dev.toolbox.feature.datasource

import android.hardware.Sensor
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import org.junit.Assert.assertEquals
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
                raw(65_600, "Pickup gesture", mode = ReportingMode.ONE_SHOT, stringType = "com.vendor.sensor.a_pickup"),
                raw(65_571, "Motion detector", mode = ReportingMode.ON_CHANGE, stringType = "com.vendor.sensor.motion"),
                raw(65_573, "Fusion 2", stringType = "com.vendor.sensor.Fusion"),
                raw(65_572, "Fusion 1", stringType = "com.vendor.sensor.fusion"),
                raw(65_574, " Ambient ", stringType = ""),
            ),
        )
        val rows = vendorSensorRows(entries)
        // 不分大小写，同名的按类型编号；一次性触发的在最后
        assertEquals(listOf("Ambient", "fusion", "Fusion", "motion", "a_pickup"), rows.map { it.name })
        assertEquals(listOf(true, true, true, true, false), rows.map { it.readable })
        assertTrue(rows.all { it.key is SourceKey.Sensor })
    }

    @Test
    fun `one vendor sensor is still a list and none is empty`() {
        val one = SensorListing.build(listOf(raw(65_572, "Ambient fusion")))
        assertEquals(1, vendorSensorRows(one).size)
        val none = SensorListing.build(listOf(raw(Sensor.TYPE_LIGHT, "Light", stringType = "android.sensor.light")))
        assertTrue(vendorSensorRows(none).isEmpty())
    }
}
