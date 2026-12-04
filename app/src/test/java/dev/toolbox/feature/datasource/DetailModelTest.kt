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
            title = titleOf(key, typeInfo),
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
        val key = SourceKey.Sensor(33_171_095, "xiaomi.sensor.long_name Non-wakeup", "xiaomi", false)
        val s = static(key, info(33_171_095, name = key.name, vendor = "xiaomi", range = 1f, resolution = 1f, stringType = "xiaomi.sensor.long_name"))
        assertEquals(DetailTitle.Raw(key.name), s.title)
        assertEquals(SensorKind.VENDOR, s.kind)
        val fields = sensorInfoFields(s.info!!, s.layout, s.kind, s.basedOn, reading(*FloatArray(16)).toLive(), true)
        assertEquals(InfoValue.Text("33171095"), fields.first { it.kind == InfoKind.TYPE_NUMBER }.value)
        assertEquals(InfoValue.Text("xiaomi.sensor.long_name"), fields.first { it.kind == InfoKind.STRING_TYPE }.value)
        assertEquals(InfoValue.Text("16"), fields.first { it.kind == InfoKind.ARRAY_LENGTH }.value)
        assertEquals(InfoValue.Quantity("1", null, RangeStyle.PLAIN), fields.first { it.kind == InfoKind.RANGE }.value)
    }

    @Test
    fun `long values go first and take a whole row`() {
        assertTrue(isWideValue(13))
        assertFalse(isWideValue(12))
        assertEquals(listOf(0, 2, 1, 3, 4, 5, 6), infoOrder(listOf(30, 4, 31, 5, 6, 7, 8)))
        assertEquals(listOf(0, 1, 2), infoOrder(listOf(1, 2, 3)))
        assertEquals(emptyList<Int>(), infoOrder(emptyList()))
    }

    @Test
    fun `chinese text counts double so long source lists get their own row`() {
        assertEquals(16, displayWidth("加速度计、陀螺仪"))
        assertEquals(10, displayWidth("硬件传感器"))
        assertEquals(11, displayWidth("±19.61 m/s²"))
        assertEquals(0, displayWidth(""))
        val widths = listOf("AOSP", "融合传感器", "加速度计、陀螺仪").map(::displayWidth)
        assertEquals(listOf(2, 0, 1), infoOrder(widths))
        assertEquals(listOf(false, false, true), widths.map { isWideValue(it) })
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

    // ── 分量格 ──

    private val vendor = SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", false), 70_000, null, 1f)

    @Test
    fun `vendor cells collapse to sixteen and keep the selected one`() {
        val values = List(40) { it.toFloat() }
        val collapsed = valueCells(vendor, values, selected = 30, expanded = false)
        assertEquals((0 until 16).toList() + 30, collapsed.map { it.index })
        assertTrue(collapsed.last().selected)
        assertEquals(1, collapsed.count { it.selected })
        assertEquals(40, valueCells(vendor, values, selected = 30, expanded = true).size)
        assertEquals((0 until 16).toList(), valueCells(vendor, values, selected = 3, expanded = false).map { it.index })
    }

    @Test
    fun `selection is clamped when the array shrinks`() {
        val cells = valueCells(vendor, listOf(1f, 2f, 3f), selected = 9, expanded = false)
        assertEquals(listOf(false, false, true), cells.map { it.selected })
        assertEquals(2, effectiveChannel(9, 3))
        assertEquals(0, effectiveChannel(5, 0))
        assertEquals(SensorLayouts.MAX_CHANNELS - 1, effectiveChannel(500, 200))
    }

    @Test
    fun `bars are relative to the largest magnitude in the array`() {
        val cells = valueCells(vendor, listOf(-4f, 2f, 0f, Float.NaN), selected = 0, expanded = false)
        assertEquals(listOf(1f, 0.5f, 0f, 0f), cells.map { it.bar })
        val zeros = valueCells(vendor, listOf(0f, 0f), selected = 0, expanded = false)
        assertEquals(listOf(0f, 0f), zeros.map { it.bar })
    }

    @Test
    fun `components past the channel limit are listed but not selectable`() {
        val cells = valueCells(vendor, List(70) { 1f }, selected = 0, expanded = true)
        assertTrue(cells[SensorLayouts.MAX_CHANNELS - 1].selectable)
        assertFalse(cells[SensorLayouts.MAX_CHANNELS].selectable)
        assertEquals(SensorLayouts.MAX_CHANNELS, channelCount(70))
        assertEquals(1, channelCount(0))
    }

    @Test
    fun `generic cells start after the main components and carry meanings`() {
        val uncal = SensorLayouts.of(SourceKey.Sensor(16, "G", "V", false), 16, SensorTypes[16], 1f)
        val cells = valueCells(uncal, listOf(0.1f, 0.2f, 0.3f, 0.01f, 0.02f, 0.03f), selected = 0, expanded = false)
        assertEquals(listOf(3, 4, 5), cells.map { it.index })
        assertEquals(R.string.axis_x_drift, cells.first().meaning)
        assertTrue(cells.all { it.bar == null && !it.selectable && it.line == null })
        // 只报三个分量的设备没有多出来的格子
        assertTrue(valueCells(uncal, listOf(0.1f, 0.2f, 0.3f), 0, false).isEmpty())

        val orientation = SensorLayouts.of(SourceKey.Sensor(3, "O", "V", false), 3, SensorTypes[3], 1f)
        val o = valueCells(orientation, listOf(120f, -5f, 2f), selected = 0, expanded = false)
        assertEquals(listOf(0, 1, 2), o.map { it.line })
        assertEquals(R.string.axis_azimuth, o.first().meaning)
    }

    @Test
    fun `known pages have no cells`() {
        val accel = SensorLayouts.of(DataSourceId.ACCELEROMETER.key, 1, SensorTypes[1], 1f)
        assertTrue(valueCells(accel, listOf(1f, 2f, 3f, 4f), 0, true).isEmpty())
    }

    // ── 页面状态 ──

    @Test
    fun `a listening sensor shows its reading and fields`() {
        val s = static(DataSourceId.ACCELEROMETER.key, info(1))
        val state = s.reduce(SensorStatus.Listening, reading(0.3f, 0.2f, 9.8f), waitedLong = false, flags = DetailFlags())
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
            SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION), reading(12f), waitedLong = true, flags = DetailFlags(),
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
        assertTrue(temp.reduce(SensorStatus.Listening, null, waitedLong = true, flags = DetailFlags()).waiting)
        assertFalse(temp.reduce(SensorStatus.Idle, null, waitedLong = true, flags = DetailFlags()).waiting)
        assertFalse(temp.reduce(SensorStatus.Listening, null, waitedLong = false, flags = DetailFlags()).waiting)
    }

    @Test
    fun `a missing sensor is absent without fields`() {
        val s = static(SourceKey.Sensor(65_600, "Gone", "V", false), null)
        val state = s.reduce(null, null, false, DetailFlags())
        assertFalse(state.present)
        assertEquals(Blocker.Absent, state.blocker)
        assertTrue(state.fields.isEmpty())
    }

    @Test
    fun `cell count and channel follow the latest reading`() {
        val s = static(SourceKey.Sensor(70_000, "V", "V", false), info(70_000, range = 1f, resolution = 1f))
        val state = s.reduce(SensorStatus.Listening, reading(*FloatArray(20)), false, DetailFlags(selectedChannel = 25))
        assertEquals(20, state.cellCount)
        assertEquals(19, state.channel)
        assertEquals(17, state.cells.size)
    }
}
