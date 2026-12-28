package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailModelTest {

    private fun info(
        type: Int,
        name: String = "LSM6DSO Accelerometer",
        vendor: String = "STMicroelectronics",
        range: Float = 78.4532f,
        resolution: Float = 0.0023956f,
        power: Float = 0.17f,
        mode: ReportingMode = ReportingMode.CONTINUOUS,
        stringType: String = "android.sensor.accelerometer",
    ) = SensorHardwareInfo(
        name = name, vendor = vendor, version = 1, maximumRange = range, resolution = resolution,
        powerMilliAmps = power, minDelayMicros = 2500, reportingMode = mode, isWakeUp = false,
        requestedPeriodMicros = 20_000, type = type, stringType = stringType,
    )

    private fun static(key: SourceKey, info: SensorHardwareInfo?): SensorStatic {
        val type = info?.type ?: (key as SourceKey.Sensor).type
        val typeInfo = SensorTypes[type]
        val layout = SensorLayouts.of(key, type, typeInfo, info?.maximumRange)
        return SensorStatic(
            title = titleOf(key, typeInfo, info?.stringType.orEmpty()),
            layout = layout,
            info = info,
            type = type,
            kind = sensorKindOf(type, typeInfo),
            basedOn = typeInfo?.takeIf { it.composite }?.basedOn?.mapNotNull { SensorTypes[it]?.title }.orEmpty(),
            permission = typeInfo?.permission,
            tools = emptyList(),
            showIdentity = key !is SourceKey.Builtin,
        )
    }

    private fun reading(vararg v: Float, rate: Float? = 50f) = SensorReading(v, 0L, SensorAccuracy.HIGH, rate)

    // ── 读不到的原因 ──

    @Test
    fun `unavailable reasons come from the source status`() {
        assertEquals(Blocker.Absent, blockerOf(false, null, null, null))
        assertEquals(
            Blocker.TriggerOnly,
            blockerOf(true, SensorStatus.Unavailable(SensorUnavailable.TRIGGER_ONLY), ReportingMode.ONE_SHOT, null),
        )
        assertEquals(
            Blocker.NeedsPermission(R.string.permission_activity_recognition, requested = true),
            blockerOf(
                true, SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION), ReportingMode.ON_CHANGE,
                SensorPermission.ACTIVITY_RECOGNITION,
            ),
        )
        assertEquals(
            Blocker.NeedsPermission(null),
            blockerOf(true, SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION), ReportingMode.ON_CHANGE, null),
        )
        assertEquals(
            Blocker.RegisterFailed,
            blockerOf(true, SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED), ReportingMode.CONTINUOUS, null),
        )
        assertNull(blockerOf(true, SensorStatus.Listening, ReportingMode.CONTINUOUS, SensorPermission.BODY_SENSORS))
    }

    @Test
    fun `before subscribing the reason is predicted from the listing`() {
        assertEquals(Blocker.TriggerOnly, blockerOf(true, SensorStatus.Idle, ReportingMode.ONE_SHOT, null))
        assertEquals(
            Blocker.NeedsPermission(R.string.permission_body_sensors),
            blockerOf(true, SensorStatus.Idle, ReportingMode.ON_CHANGE, SensorPermission.BODY_SENSORS),
        )
        assertNull(blockerOf(true, SensorStatus.Idle, ReportingMode.CONTINUOUS, null))
        assertNull(blockerOf(true, null, ReportingMode.CONTINUOUS, null))
    }

    @Test
    fun `activity recognition is requested like the pedometer, body sensors are not`() {
        assertEquals(AppPermission.ACTIVITY_RECOGNITION, requestablePermission(SensorPermission.ACTIVITY_RECOGNITION))
        assertTrue(AppPermission.ACTIVITY_RECOGNITION.supportedInThisVersion)
        assertNull(requestablePermission(SensorPermission.BODY_SENSORS))
        assertNull(requestablePermission(null))
        // 计步器、步伐检测要的是会申请的那个；心率仍是「这一版不申请」
        assertEquals(SensorPermission.ACTIVITY_RECOGNITION, SensorTypes[19]?.permission)
        assertEquals(SensorPermission.ACTIVITY_RECOGNITION, SensorTypes[18]?.permission)
        assertEquals(
            Blocker.NeedsPermission(R.string.permission_body_sensors, requested = false),
            blockerOf(true, SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION), ReportingMode.ON_CHANGE, SensorPermission.BODY_SENSORS),
        )
    }

    // ── 硬件信息 ──

    @Test
    fun `known sensors list the design fields in order`() {
        val s = static(DataSourceId.ACCELEROMETER.key, info(1))
        val fields = sensorInfoFields(s.info!!, s.layout, s.kind, s.basedOn, reading(0f, 0f, 9.8f).toLive(), false)
        assertEquals(
            listOf(
                InfoKind.NAME, InfoKind.VENDOR, InfoKind.KIND, InfoKind.RANGE, InfoKind.RESOLUTION, InfoKind.RATE,
                InfoKind.POWER, InfoKind.REPORTING, InfoKind.ACCURACY,
            ),
            fields.map { it.kind },
        )
        assertEquals(InfoValue.Quantity("78.45", R.string.unit_m_s2, RangeStyle.SYMMETRIC), fields[3].value)
        assertEquals(InfoValue.Quantity("0.002396", R.string.unit_m_s2), fields[4].value)
        assertEquals(InfoValue.Quantity("50", R.string.datasource_hz), fields[5].value)
        assertEquals(InfoValue.Quantity("0.17", R.string.unit_milliamp), fields[6].value)
        assertEquals(InfoValue.Res(R.string.sensor_kind_hardware), fields[2].value)
        assertEquals(InfoValue.Res(R.string.accuracy_high), fields[8].value)
    }

    @Test
    fun `invalid hardware values are left out`() {
        val s = static(DataSourceId.ACCELEROMETER.key, info(1, name = " ", vendor = "", range = 0f, resolution = Float.NaN, power = -1f))
        val kinds = sensorInfoFields(s.info!!, s.layout, s.kind, s.basedOn, null, false).map { it.kind }
        assertEquals(listOf(InfoKind.KIND, InfoKind.RATE, InfoKind.REPORTING), kinds)
    }

    @Test
    fun `fused sensors name their sources and the magnetometer calls accuracy calibration`() {
        val gravity = static(DataSourceId.GRAVITY.key, info(9))
        val fields = sensorInfoFields(gravity.info!!, gravity.layout, gravity.kind, gravity.basedOn, null, false)
        assertEquals(InfoValue.Res(R.string.sensor_kind_composite), fields.first { it.kind == InfoKind.KIND }.value)
        assertEquals(
            InfoValue.ResList(listOf(R.string.source_accelerometer, R.string.source_gyroscope)),
            fields.first { it.kind == InfoKind.BASED_ON }.value,
        )
        val mag = static(DataSourceId.MAGNETIC_FIELD.key, info(2))
        val magFields = sensorInfoFields(mag.info!!, mag.layout, mag.kind, mag.basedOn, reading(1f, 2f, 3f).toLive(), false)
        assertTrue(magFields.any { it.kind == InfoKind.CALIBRATION })
        assertFalse(magFields.any { it.kind == InfoKind.ACCURACY })
    }

    @Test
    fun `on change sensors without a rate say so`() {
        assertEquals(InfoValue.Res(R.string.datasource_rate_on_change), rateValue(null, ReportingMode.ON_CHANGE))
        assertEquals(InfoValue.Missing, rateValue(null, ReportingMode.CONTINUOUS))
        assertEquals(InfoValue.Quantity("4.5", R.string.datasource_hz), rateValue(4.46f, ReportingMode.ON_CHANGE))
    }

    @Test
    fun `raw sensors add type number, string type and array length`() {
        val key = SourceKey.Sensor(33_171_095, "vendor.sensor.long_name Non-wakeup", "Vendor", false)
        val s = static(key, info(33_171_095, name = key.name, vendor = "Vendor", range = 1f, resolution = 1f, stringType = "vendor.sensor.long_name"))
        assertEquals(DetailTitle.Raw("long_name"), s.title)
        assertEquals(SensorKind.VENDOR, s.kind)
        val fields = sensorInfoFields(s.info!!, s.layout, s.kind, s.basedOn, reading(*FloatArray(16)).toLive(), true)
        assertEquals(InfoValue.Text("33171095"), fields.first { it.kind == InfoKind.TYPE_NUMBER }.value)
        assertEquals(InfoValue.Text("vendor.sensor.long_name"), fields.first { it.kind == InfoKind.STRING_TYPE }.value)
        assertEquals(InfoValue.Text("16"), fields.first { it.kind == InfoKind.ARRAY_LENGTH }.value)
        assertEquals(InfoValue.Quantity("1", null, RangeStyle.PLAIN), fields.first { it.kind == InfoKind.RANGE }.value)
    }

    // ── 工具 ──

    @Test
    fun `tool pills are ready, todo or unsupported with missing hardware first`() {
        val tools = ToolCatalog.usingSource(DataSourceId.ACCELEROMETER)
        val chips = toolChips(tools) { it.id != ToolId.VIBRATION_SPECTRUM }
        assertEquals(tools.map { it.id }, chips.map { it.id })
        val byId = chips.associateBy { it.id }
        assertEquals(ToolState.UNSUPPORTED, byId.getValue(ToolId.VIBRATION_SPECTRUM).state)
        tools.filter { it.id != ToolId.VIBRATION_SPECTRUM }.forEach {
            assertEquals(if (it.implemented) ToolState.READY else ToolState.TODO, byId.getValue(it.id).state)
        }
    }

    // ── 分量、名字、资料卡 ──

    @Test
    fun `components the chart leaves out are listed with their meanings`() {
        val uncal = SensorLayouts.of(SourceKey.Sensor(16, "G", "V", false), 16, SensorTypes[16], 1f)
        val extras = extraValues(uncal, listOf(0.1f, 0.2f, 0.3f, 0.01f, 0.02f, 0.03f))
        assertEquals(listOf(3, 4, 5), extras.map { it.index })
        assertEquals(R.string.axis_x_drift, extras.first().meaning)
        assertEquals(0.01f, extras.first().value)
        // 只报三个分量的设备没有多出来的
        assertTrue(extraValues(uncal, listOf(0.1f, 0.2f, 0.3f)).isEmpty())
        // 三条线都画了的、一个分量一行的没有
        val accel = SensorLayouts.of(DataSourceId.ACCELEROMETER.key, 1, SensorTypes[1], 1f)
        assertTrue(extraValues(accel, listOf(1f, 2f, 3f, 4f)).isEmpty())
        val vendor = SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", false), 70_000, null, 1f)
        assertTrue(extraValues(vendor, List(40) { 1f }).isEmpty())
    }

    @Test
    fun `lanes stay between one and the limit`() {
        assertEquals(1, laneCount(0))
        assertEquals(6, laneCount(6))
        assertEquals(SensorLayouts.MAX_LANES, laneCount(70))
    }

    @Test
    fun `short names keep what follows the sensor prefix`() {
        assertEquals("amd_lite", shortSensorName("qti.sensor.amd_lite Wakeup", "qti.sensor.amd_lite"))
        assertEquals("light.raw", shortSensorName("x", " com.vendor.sensor.light.raw "))
        // 字符串类型没有、不按惯例写时用系统给的名字
        assertEquals("Ambient fusion", shortSensorName(" Ambient fusion ", ""))
        assertEquals("Ambient fusion", shortSensorName("Ambient fusion", "vendor_type"))
        assertEquals("vendor_type", shortSensorName(" ", "vendor_type"))
    }

    @Test
    fun `the fact card keeps a few fields and picks rate or reporting`() {
        val accel = static(DataSourceId.ACCELEROMETER.key, info(1))
        val fields = sensorInfoFields(accel.info!!, accel.layout, accel.kind, accel.basedOn, reading(0f, 0f, 9.8f).toLive(), false)
        assertEquals(
            listOf(InfoKind.NAME, InfoKind.VENDOR, InfoKind.RATE, InfoKind.RANGE, InfoKind.RESOLUTION),
            cardFields(fields, raw = false).map { it.kind },
        )
        val key = SourceKey.Sensor(70_000, "V", "V", false)
        val vendor = static(key, info(70_000, range = 0f, resolution = 0f, mode = ReportingMode.ON_CHANGE))
        val raw = sensorInfoFields(vendor.info!!, vendor.layout, vendor.kind, vendor.basedOn, null, true)
        assertEquals(
            listOf(InfoKind.NAME, InfoKind.VENDOR, InfoKind.TYPE_NUMBER, InfoKind.REPORTING),
            cardFields(raw, raw = true).map { it.kind },
        )
    }

    // ── 页面状态 ──

    @Test
    fun `a listening sensor shows its reading and fields`() {
        val s = static(DataSourceId.ACCELEROMETER.key, info(1))
        val state = s.reduce(SensorStatus.Listening, reading(0.3f, 0.2f, 9.8f), waitedLong = false)
        assertTrue(state.readable)
        assertFalse(state.waiting)
        assertEquals(listOf(0.3f, 0.2f, 9.8f), state.reading!!.values)
        assertEquals(DetailTitle.Res(R.string.source_accelerometer), state.title)
        assertTrue(state.fields.isNotEmpty())
    }

    @Test
    fun `a blocked sensor hides any reading`() {
        val step = static(DataSourceId.STEP_COUNTER.key, info(19, mode = ReportingMode.ON_CHANGE))
        val state = step.reduce(
            SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION), reading(12f), waitedLong = true,
        )
        assertEquals(Blocker.NeedsPermission(R.string.permission_activity_recognition, requested = true), state.blocker)
        assertNull(state.reading)
        assertFalse(state.waiting)
        // 硬件信息照样有
        assertTrue(state.fields.any { it.kind == InfoKind.NAME })
    }

    @Test
    fun `waiting only shows while registered`() {
        val temp = static(SourceKey.Sensor(13, "Ambient Temperature", "AOSP", false), info(13, mode = ReportingMode.ON_CHANGE))
        assertTrue(temp.reduce(SensorStatus.Listening, null, waitedLong = true).waiting)
        assertFalse(temp.reduce(SensorStatus.Idle, null, waitedLong = true).waiting)
        assertFalse(temp.reduce(SensorStatus.Listening, null, waitedLong = false).waiting)
    }

    @Test
    fun `a missing sensor is absent without fields`() {
        val s = static(SourceKey.Sensor(65_600, "Gone", "V", false), null)
        val state = s.reduce(null, null, false)
        assertFalse(state.present)
        assertEquals(Blocker.Absent, state.blocker)
        assertTrue(state.fields.isEmpty())
    }
}
