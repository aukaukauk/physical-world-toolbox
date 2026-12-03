package dev.toolbox.core.catalog

import dev.toolbox.R
import dev.toolbox.core.catalog.Category.DEVICE
import dev.toolbox.core.catalog.Category.LIGHT_COLOR
import dev.toolbox.core.catalog.Category.MOTION
import dev.toolbox.core.catalog.Category.POSITION
import dev.toolbox.core.catalog.Category.SIZE_ANGLE
import dev.toolbox.core.catalog.Category.SOUND
import dev.toolbox.core.catalog.Category.WIRELESS
import dev.toolbox.core.catalog.Direction.EMIT
import dev.toolbox.core.catalog.Direction.MEASURE
import dev.toolbox.core.permission.AppPermission.ACTIVITY_RECOGNITION
import dev.toolbox.core.permission.AppPermission.CAMERA
import dev.toolbox.core.permission.AppPermission.LOCATION_APPROXIMATE
import dev.toolbox.core.permission.AppPermission.LOCATION_PRECISE
import dev.toolbox.core.permission.AppPermission.MICROPHONE
import dev.toolbox.core.permission.AppPermission.NEARBY_DEVICES
import dev.toolbox.core.permission.AppPermission.PHONE_STATE
import dev.toolbox.core.permission.AppPermission.USB_DEVICE

/**
 * 工具目录：PRD「功能清单」里的全部 47 个工具。首页的工具数、分类页的卡片都从这里生成，页面里不写死。
 *
 * 加一个工具：在 [ToolId] 加标识，在下面的列表加一条，在 `strings_catalog.xml` 加名称和说明。
 * 每类的数量由单元测试 `ToolCatalogTest` 锁定，改数量要同时改测试。
 */
object ToolCatalog {

    private val M = setOf(MEASURE)
    private val E = setOf(EMIT)

    val all: List<Tool> = listOf(
        // ── 光与色 ──
        Tool(
            ToolId.LIGHT_METER, R.string.tool_light_meter, R.string.tool_light_meter_blurb, LIGHT_COLOR, M,
            sources = listOf(DataSourceId.LIGHT),
            requires = listOf(needs(Hardware.LIGHT)),
            implemented = true,
        ),
        Tool(
            ToolId.COLOR_PICKER, R.string.tool_color_picker, R.string.tool_color_picker_blurb, LIGHT_COLOR, M,
            permissions = setOf(CAMERA), requires = listOf(needs(Hardware.CAMERA)),
        ),
        Tool(
            ToolId.COLOR_TEMPERATURE, R.string.tool_color_temperature, R.string.tool_color_temperature_blurb,
            LIGHT_COLOR, M,
            permissions = setOf(CAMERA), requires = listOf(needs(Hardware.CAMERA)),
        ),
        Tool(
            ToolId.EXPOSURE, R.string.tool_exposure, R.string.tool_exposure_blurb, LIGHT_COLOR, M,
            permissions = setOf(CAMERA),
            sources = listOf(DataSourceId.LIGHT),
            requires = listOf(anyOf(Hardware.LIGHT, Hardware.CAMERA)),
        ),
        Tool(
            ToolId.FLICKER_DETECTOR, R.string.tool_flicker_detector, R.string.tool_flicker_detector_blurb,
            LIGHT_COLOR, M,
            permissions = setOf(CAMERA), requires = listOf(needs(Hardware.CAMERA)),
        ),
        Tool(
            ToolId.MAGNIFIER, R.string.tool_magnifier, R.string.tool_magnifier_blurb, LIGHT_COLOR, M,
            permissions = setOf(CAMERA), requires = listOf(needs(Hardware.CAMERA)),
        ),
        Tool(
            ToolId.FLASHLIGHT, R.string.tool_flashlight, R.string.tool_flashlight_blurb, LIGHT_COLOR, E,
            requires = listOf(needs(Hardware.FLASH)),
        ),
        Tool(ToolId.COLOR_GENERATOR, R.string.tool_color_generator, R.string.tool_color_generator_blurb, LIGHT_COLOR, E),
        // 闪光灯或屏幕，屏幕总是有，所以不设硬件要求
        Tool(ToolId.STROBE, R.string.tool_strobe, R.string.tool_strobe_blurb, LIGHT_COLOR, E),

        // ── 声音 ──
        mic(ToolId.SOUND_LEVEL, R.string.tool_sound_level, R.string.tool_sound_level_blurb, implemented = true),
        mic(ToolId.PITCH, R.string.tool_pitch, R.string.tool_pitch_blurb),
        mic(ToolId.OSCILLOSCOPE, R.string.tool_oscilloscope, R.string.tool_oscilloscope_blurb),
        mic(ToolId.SPECTRUM, R.string.tool_spectrum, R.string.tool_spectrum_blurb),
        mic(ToolId.ACOUSTIC_STOPWATCH, R.string.tool_acoustic_stopwatch, R.string.tool_acoustic_stopwatch_blurb),
        mic(ToolId.REVERB_RT60, R.string.tool_reverb_rt60, R.string.tool_reverb_rt60_blurb),
        mic(ToolId.TIMEGRAPHER, R.string.tool_timegrapher, R.string.tool_timegrapher_blurb),
        Tool(
            ToolId.TONE_GENERATOR, R.string.tool_tone_generator, R.string.tool_tone_generator_blurb, SOUND, E,
            requires = listOf(needs(Hardware.SPEAKER)),
        ),
        Tool(
            ToolId.NOISE_GENERATOR, R.string.tool_noise_generator, R.string.tool_noise_generator_blurb, SOUND, E,
            requires = listOf(needs(Hardware.SPEAKER)),
        ),
        Tool(
            ToolId.METRONOME, R.string.tool_metronome, R.string.tool_metronome_blurb, SOUND, E,
            requires = listOf(anyOf(Hardware.SPEAKER, Hardware.VIBRATOR)),
        ),

        // ── 运动与振动 ──
        Tool(
            ToolId.G_METER, R.string.tool_g_meter, R.string.tool_g_meter_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
        ),
        Tool(
            ToolId.ATTITUDE, R.string.tool_attitude, R.string.tool_attitude_blurb, MOTION, M,
            sources = listOf(DataSourceId.ROTATION_VECTOR),
            requires = listOf(needs(Hardware.ROTATION_VECTOR)),
        ),
        Tool(
            ToolId.VIBRATION_SPECTRUM, R.string.tool_vibration_spectrum, R.string.tool_vibration_spectrum_blurb,
            MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
        ),
        Tool(
            ToolId.PEDOMETER, R.string.tool_pedometer, R.string.tool_pedometer_blurb, MOTION, M,
            permissions = setOf(ACTIVITY_RECOGNITION),
            sources = listOf(DataSourceId.STEP_COUNTER),
            requires = listOf(needs(Hardware.STEP_COUNTER)),
        ),

        // ── 尺寸与角度 ──
        Tool(ToolId.RULER, R.string.tool_ruler, R.string.tool_ruler_blurb, SIZE_ANGLE, M),
        Tool(ToolId.PROTRACTOR, R.string.tool_protractor, R.string.tool_protractor_blurb, SIZE_ANGLE, M),
        Tool(
            ToolId.LEVEL, R.string.tool_level, R.string.tool_level_blurb, SIZE_ANGLE, M,
            sources = listOf(DataSourceId.GRAVITY, DataSourceId.ACCELEROMETER),
            requires = listOf(anyOf(Hardware.GRAVITY, Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.AR_MEASURE, R.string.tool_ar_measure, R.string.tool_ar_measure_blurb, SIZE_ANGLE, M,
            permissions = setOf(CAMERA),
            requires = listOf(needs(Hardware.CAMERA), needs(Hardware.ARCORE)),
        ),
        Tool(
            ToolId.HEIGHT_METER, R.string.tool_height_meter, R.string.tool_height_meter_blurb, SIZE_ANGLE, M,
            sources = listOf(DataSourceId.GRAVITY, DataSourceId.ACCELEROMETER),
            requires = listOf(anyOf(Hardware.GRAVITY, Hardware.ACCELEROMETER)),
        ),
        Tool(
            ToolId.SONAR, R.string.tool_sonar, R.string.tool_sonar_blurb, SIZE_ANGLE, M,
            permissions = setOf(MICROPHONE),
            sources = listOf(DataSourceId.MICROPHONE),
            requires = listOf(needs(Hardware.SPEAKER), needs(Hardware.MICROPHONE)),
        ),
        Tool(
            ToolId.WIFI_RTT, R.string.tool_wifi_rtt, R.string.tool_wifi_rtt_blurb, SIZE_ANGLE, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.WIFI),
            requires = listOf(needs(Hardware.WIFI_RTT)),
        ),
        Tool(
            ToolId.UWB_RANGING, R.string.tool_uwb_ranging, R.string.tool_uwb_ranging_blurb, SIZE_ANGLE, M,
            permissions = setOf(NEARBY_DEVICES),
            requires = listOf(needs(Hardware.UWB)),
        ),

        // ── 位置与导航 ──
        Tool(
            ToolId.COMPASS, R.string.tool_compass, R.string.tool_compass_blurb, POSITION, M,
            optionalPermissions = setOf(LOCATION_APPROXIMATE),
            sources = listOf(DataSourceId.ROTATION_VECTOR, DataSourceId.MAGNETIC_FIELD, DataSourceId.ACCELEROMETER),
            // 有旋转向量用旋转向量，没有就退回加速度计 + 磁力计；磁力计两种方案都要
            requires = listOf(needs(Hardware.MAGNETOMETER), anyOf(Hardware.ROTATION_VECTOR, Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        gnss(ToolId.GPS, R.string.tool_gps, R.string.tool_gps_blurb),
        gnss(ToolId.SKY_VIEW, R.string.tool_sky_view, R.string.tool_sky_view_blurb, implemented = true),
        Tool(
            ToolId.SPEEDOMETER, R.string.tool_speedometer, R.string.tool_speedometer_blurb, POSITION, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.GNSS, DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.GNSS)),
        ),
        Tool(
            ToolId.ALTITUDE_PRESSURE, R.string.tool_altitude_pressure, R.string.tool_altitude_pressure_blurb,
            POSITION, M,
            sources = listOf(DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.BAROMETER)),
        ),
        Tool(
            ToolId.SUN_MOON, R.string.tool_sun_moon, R.string.tool_sun_moon_blurb, POSITION, M,
            permissions = setOf(LOCATION_APPROXIMATE),
        ),
        gnss(ToolId.TRACK, R.string.tool_track, R.string.tool_track_blurb),

        // ── 无线信号 ──
        Tool(
            ToolId.CELLULAR, R.string.tool_cellular, R.string.tool_cellular_blurb, WIRELESS, M,
            permissions = setOf(LOCATION_PRECISE, PHONE_STATE),
            sources = listOf(DataSourceId.CELLULAR),
            requires = listOf(needs(Hardware.TELEPHONY)),
        ),
        Tool(
            ToolId.WIFI_SIGNAL, R.string.tool_wifi_signal, R.string.tool_wifi_signal_blurb, WIRELESS, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.WIFI),
            requires = listOf(needs(Hardware.WIFI)),
        ),
        Tool(
            ToolId.BLE_SCAN, R.string.tool_ble_scan, R.string.tool_ble_scan_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
        ),
        Tool(
            ToolId.GATT_BROWSER, R.string.tool_gatt_browser, R.string.tool_gatt_browser_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
        ),
        Tool(
            ToolId.NFC, R.string.tool_nfc, R.string.tool_nfc_blurb, WIRELESS, setOf(MEASURE, EMIT),
            requires = listOf(needs(Hardware.NFC)),
        ),
        Tool(
            ToolId.IR_REMOTE, R.string.tool_ir_remote, R.string.tool_ir_remote_blurb, WIRELESS, E,
            requires = listOf(needs(Hardware.CONSUMER_IR)),
        ),

        // ── 设备本体 ──
        Tool(ToolId.BATTERY, R.string.tool_battery, R.string.tool_battery_blurb, DEVICE, M),
        Tool(
            ToolId.USB, R.string.tool_usb, R.string.tool_usb_blurb, DEVICE, M,
            permissions = setOf(USB_DEVICE),
            requires = listOf(needs(Hardware.USB_HOST)),
        ),
        Tool(ToolId.SENSOR_LIST, R.string.tool_sensor_list, R.string.tool_sensor_list_blurb, DEVICE, M),
    )

    private val byId: Map<ToolId, Tool> = all.associateBy { it.id }

    operator fun get(id: ToolId): Tool = byId.getValue(id)

    /** 某个分类的工具，保持目录顺序。 */
    fun inCategory(category: Category): List<Tool> = all.filter { it.category == category }

    /** 分类页的栏：只有一栏的分类返回一个 [Direction.MEASURE] 栏。空栏不返回。 */
    fun columns(category: Category): List<Pair<Direction, List<Tool>>> =
        inCategory(category)
            .groupBy { it.primaryDirection }
            .toSortedMap()
            .map { (direction, tools) -> direction to tools }

    /** 读取某个数据源的工具（数据源页的「用到它的工具」）。 */
    fun usingSource(source: DataSourceId): List<Tool> = all.filter { source in it.sources }

    private fun mic(id: ToolId, name: Int, blurb: Int, implemented: Boolean = false) = Tool(
        id, name, blurb, SOUND, M,
        permissions = setOf(MICROPHONE),
        sources = listOf(DataSourceId.MICROPHONE),
        requires = listOf(needs(Hardware.MICROPHONE)),
        implemented = implemented,
    )

    private fun gnss(id: ToolId, name: Int, blurb: Int, implemented: Boolean = false) = Tool(
        id, name, blurb, POSITION, M,
        permissions = setOf(LOCATION_PRECISE),
        sources = listOf(DataSourceId.GNSS),
        requires = listOf(needs(Hardware.GNSS)),
        implemented = implemented,
    )
}
