package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.audio.MicrophoneInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataSourceModelTest {

    private fun sensorInfo(
        name: String = "Goldfish Light sensor",
        vendor: String = "AOSP",
        range: Float = 40000f,
        resolution: Float = 1f,
    ) = SensorHardwareInfo(
        name = name, vendor = vendor, version = 1, maximumRange = range, resolution = resolution,
        powerMilliAmps = 0.5f, minDelayMicros = 0, reportingMode = ReportingMode.ON_CHANGE,
        isWakeUp = false, requestedPeriodMicros = 20_000,
    )

    @Test
    fun `all valid sensor fields are listed in order`() {
        val fields = hardwareFields(sensorInfo(range = 39.2266f, resolution = 0.0011971008f))
        assertEquals(
            listOf(
                HardwareField(HardwareFieldKind.NAME, "Goldfish Light sensor"),
                HardwareField(HardwareFieldKind.VENDOR, "AOSP"),
                HardwareField(HardwareFieldKind.RANGE, "39.23"),
                HardwareField(HardwareFieldKind.RESOLUTION, "0.001197"),
            ),
            fields,
        )
    }

    @Test
    fun `invalid fields are left out entirely`() {
        val fields = hardwareFields(sensorInfo(name = " ", vendor = "", range = 0f, resolution = Float.NaN))
        assertTrue(fields.isEmpty())
        val negative = hardwareFields(sensorInfo(range = -1f, resolution = Float.POSITIVE_INFINITY))
        assertEquals(listOf(HardwareFieldKind.NAME, HardwareFieldKind.VENDOR), negative.map { it.kind })
    }

    @Test
    fun `microphone shows only what the source reports`() {
        assertTrue(hardwareFields(MicrophoneInfo("", "", 48_000, "")).isEmpty())
        assertEquals(
            listOf(HardwareField(HardwareFieldKind.AUDIO_SOURCE, "未处理")),
            hardwareFields(MicrophoneInfo("", "", 48_000, "未处理")),
        )
        assertTrue(hardwareFields(null).isEmpty())
        val plain = object : SourceInfo {
            override val name = "x"
            override val vendor = ""
        }
        assertEquals(listOf(HardwareField(HardwareFieldKind.NAME, "x")), hardwareFields(plain))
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
    fun `three axis readings keep x y z and the magnitude`() {
        val reading = SensorReading(floatArrayOf(3f, 4f, 12f, 0.5f), 0L, SensorAccuracy.HIGH, 50f)
        val live = reading.toLive(DataSourceId.ROTATION_VECTOR)
        assertEquals(listOf(3f, 4f, 12f), live.axes)
        assertEquals(13f, live.magnitude!!, 1e-5f)
        assertEquals(50f, live.sampleRateHz)
    }

    @Test
    fun `scalar readings keep one value and no magnitude`() {
        val live = SensorReading(floatArrayOf(318f), 0L, SensorAccuracy.LOW, null).toLive(DataSourceId.LIGHT)
        assertEquals(listOf(318f), live.axes)
        assertNull(live.magnitude)
        assertNull(live.sampleRateHz)
    }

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
