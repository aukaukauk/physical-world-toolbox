package dev.toolbox.core.catalog

import androidx.annotation.StringRes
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
import dev.toolbox.core.permission.AppPermission.BLE_CS_RANGING
import dev.toolbox.core.permission.AppPermission.BLUETOOTH_ADVERTISE
import dev.toolbox.core.permission.AppPermission.BLUETOOTH_CONNECT
import dev.toolbox.core.permission.AppPermission.BLUETOOTH_PERIPHERAL
import dev.toolbox.core.permission.AppPermission.CAMERA
import dev.toolbox.core.permission.AppPermission.LOCATION_APPROXIMATE
import dev.toolbox.core.permission.AppPermission.LOCATION_PRECISE
import dev.toolbox.core.permission.AppPermission.MICROPHONE
import dev.toolbox.core.permission.AppPermission.NEARBY_DEVICES
import dev.toolbox.core.permission.AppPermission.NEARBY_DEVICES_CONNECT
import dev.toolbox.core.permission.AppPermission.USB_DEVICE
import dev.toolbox.core.permission.AppPermission.UWB_RANGING
import dev.toolbox.core.permission.AppPermission.WIFI_RANGING

/**
 * 分类页上的一栏（新稿）。
 *
 * @property title 栏标题：测量、实验、发出、随手量、测距、工具，无线信号按技术分栏
 *   （蜂窝与 Wi-Fi、蓝牙 · 周围设备、蓝牙 · 手机当外设、NFC、红外）；
 *   位置与导航的前两栏直接用「不需要权限」「需要定位权限」做标题，第三栏是「卫星信号」。
 * @property note 栏标题旁的灰色标签（「用摄像头的需要相机权限」「不需要权限」）；没有为 null。
 * @property countLabel 头部统计里这一栏叫什么（「5 个测量，3 个发出」里的「测量」「发出」）；为 null 的分类头部只写总数。
 * @property tools 按显示顺序。
 */
data class ToolSection(
    @StringRes val title: Int,
    @StringRes val note: Int?,
    @StringRes val countLabel: Int?,
    val tools: List<ToolId>,
)

/**
 * 分类页头部的统计：「8 个工具 · 5 个测量，3 个发出」，或只有「4 个工具」（[parts] 为空）。
 * 纯数据；拼成文字用 [format]，传入取字符串的函数，例如
 * `header.format { id, args -> context.getString(id, *args) }`。
 */
data class CategoryHeader(val total: Int, val parts: List<Part>) {
    data class Part(@StringRes val label: Int, val count: Int)

    fun format(string: (id: Int, args: Array<Any>) -> String): String {
        val head = string(R.string.catalog_tool_count, arrayOf(total))
        if (parts.isEmpty()) return head
        val tail = parts.joinToString(string(R.string.catalog_section_separator, emptyArray())) {
            string(R.string.catalog_section_count, arrayOf(it.count, string(it.label, emptyArray())))
        }
        return head + string(R.string.catalog_count_separator, emptyArray()) + tail
    }
}

/**
 * 工具目录：全部 88 个工具。首页的工具数、分类页的卡片都从这里生成，页面里不写死。
 *
 * 加一个工具：在 [ToolId] 加标识，在下面的列表加一条，在 [sections] 里放进某一栏，
 * 在 `strings_catalog.xml` 加名称和说明。每类的数量由单元测试 `ToolCatalogTest` 锁定，改数量要同时改测试。
 */
object ToolCatalog {

    private val M = setOf(MEASURE)
    private val E = setOf(EMIT)

    /** 相机类工具：进入就要相机权限，要后置摄像头。 */
    private fun camera(id: ToolId, name: Int, blurb: Int) = Tool(
        id, name, blurb, LIGHT_COLOR, M,
        permissions = setOf(CAMERA),
        requires = listOf(needs(Hardware.BACK_CAMERA)),
        implemented = true,
    )

    // 顺序即分类页的顺序（新稿）
    val all: List<Tool> = listOf(
        // ── 光与色 ──
        Tool(
            ToolId.LIGHT_METER, R.string.tool_light_meter, R.string.tool_light_meter_blurb, LIGHT_COLOR, M,
            sources = listOf(DataSourceId.LIGHT),
            requires = listOf(needs(Hardware.LIGHT)),
            implemented = true,
        ),
        camera(ToolId.COLOR_PICKER, R.string.tool_color_picker, R.string.tool_color_picker_blurb),
        camera(ToolId.COLOR_TEMPERATURE, R.string.tool_color_temperature, R.string.tool_color_temperature_blurb),
        Tool(
            ToolId.EXPOSURE, R.string.tool_exposure, R.string.tool_exposure_blurb, LIGHT_COLOR, M,
            // 默认用光线传感器的照度换算；用相机测光时才要相机权限
            optionalPermissions = setOf(CAMERA),
            sources = listOf(DataSourceId.LIGHT),
            requires = listOf(anyOf(Hardware.LIGHT, Hardware.BACK_CAMERA)),
            implemented = true,
        ),
        camera(ToolId.FLICKER_DETECTOR, R.string.tool_flicker_detector, R.string.tool_flicker_detector_blurb),
        // 手电筒模式（CameraManager.setTorchMode）不需要相机权限
        Tool(
            ToolId.FLASHLIGHT, R.string.tool_flashlight, R.string.tool_flashlight_blurb, LIGHT_COLOR, E,
            requires = listOf(needs(Hardware.FLASH)),
            implemented = true,
        ),
        Tool(
            ToolId.COLOR_GENERATOR, R.string.tool_color_generator, R.string.tool_color_generator_blurb, LIGHT_COLOR, E,
            implemented = true,
        ),
        // 闪光灯或屏幕，屏幕总是有，所以不设硬件要求；用闪光灯也不需要相机权限
        Tool(
            ToolId.STROBE, R.string.tool_strobe, R.string.tool_strobe_blurb, LIGHT_COLOR, E,
            implemented = true,
        ),
        Tool(ToolId.BARCODE, R.string.tool_barcode, R.string.tool_barcode_blurb, LIGHT_COLOR, E, implemented = true),
        Tool(
            ToolId.QR_TRANSFER, R.string.tool_qr_transfer, R.string.tool_qr_transfer_blurb, LIGHT_COLOR, E,
            optionalPermissions = setOf(CAMERA),
        ),

        // ── 声音 ──
        mic(ToolId.SOUND_LEVEL, R.string.tool_sound_level, R.string.tool_sound_level_blurb, implemented = true),
        mic(ToolId.PITCH, R.string.tool_pitch, R.string.tool_pitch_blurb, implemented = true),
        mic(ToolId.OSCILLOSCOPE, R.string.tool_oscilloscope, R.string.tool_oscilloscope_blurb, implemented = true),
        mic(ToolId.SPECTRUM, R.string.tool_spectrum, R.string.tool_spectrum_blurb, implemented = true),
        mic(ToolId.ACOUSTIC_STOPWATCH, R.string.tool_acoustic_stopwatch, R.string.tool_acoustic_stopwatch_blurb, implemented = true),
        mic(ToolId.REVERB_RT60, R.string.tool_reverb_rt60, R.string.tool_reverb_rt60_blurb, implemented = true),
        mic(ToolId.TIMEGRAPHER, R.string.tool_timegrapher, R.string.tool_timegrapher_blurb, implemented = true),
        mic(ToolId.BOUNCING_BALL, R.string.tool_bouncing_ball, R.string.tool_bouncing_ball_blurb, implemented = true),
        mic(ToolId.TAP_TEST, R.string.tool_tap_test, R.string.tool_tap_test_blurb, implemented = true),
        mic(ToolId.ACOUSTIC_TACHOMETER, R.string.tool_acoustic_tachometer, R.string.tool_acoustic_tachometer_blurb, implemented = true),
        mic(ToolId.MAINS_FREQUENCY, R.string.tool_mains_frequency, R.string.tool_mains_frequency_blurb, implemented = true),
        mic(ToolId.DOPPLER, R.string.tool_doppler, R.string.tool_doppler_blurb, implemented = true),
        Tool(
            ToolId.TONE_GENERATOR, R.string.tool_tone_generator, R.string.tool_tone_generator_blurb, SOUND, E,
            requires = listOf(needs(Hardware.SPEAKER)),
            implemented = true,
        ),
        Tool(
            ToolId.NOISE_GENERATOR, R.string.tool_noise_generator, R.string.tool_noise_generator_blurb, SOUND, E,
            requires = listOf(needs(Hardware.SPEAKER)),
            implemented = true,
        ),
        Tool(
            ToolId.METRONOME, R.string.tool_metronome, R.string.tool_metronome_blurb, SOUND, E,
            requires = listOf(anyOf(Hardware.SPEAKER, Hardware.VIBRATOR)),
            implemented = true,
        ),
        Tool(
            ToolId.DTMF, R.string.tool_dtmf, R.string.tool_dtmf_blurb, SOUND, E,
            optionalPermissions = setOf(MICROPHONE),
            sources = listOf(DataSourceId.MICROPHONE),
            requires = listOf(needs(Hardware.SPEAKER)),
        ),
        Tool(
            ToolId.HEARING_TEST, R.string.tool_hearing_test, R.string.tool_hearing_test_blurb, SOUND, E,
            requires = listOf(needs(Hardware.SPEAKER)),
            implemented = true,
        ),
        Tool(
            ToolId.RADIO_CLOCK, R.string.tool_radio_clock, R.string.tool_radio_clock_blurb, SOUND, E,
            optionalPermissions = setOf(LOCATION_PRECISE),
            requires = listOf(needs(Hardware.SPEAKER)),
        ),

        // ── 运动与振动 ──
        Tool(
            ToolId.G_METER, R.string.tool_g_meter, R.string.tool_g_meter_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.ATTITUDE, R.string.tool_attitude, R.string.tool_attitude_blurb, MOTION, M,
            sources = listOf(DataSourceId.ROTATION_VECTOR),
            requires = listOf(needs(Hardware.ROTATION_VECTOR)),
            implemented = true,
        ),
        Tool(
            ToolId.VIBRATION_SPECTRUM, R.string.tool_vibration_spectrum, R.string.tool_vibration_spectrum_blurb,
            MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.PEDOMETER, R.string.tool_pedometer, R.string.tool_pedometer_blurb, MOTION, M,
            permissions = setOf(ACTIVITY_RECOGNITION),
            sources = listOf(DataSourceId.STEP_COUNTER),
            requires = listOf(needs(Hardware.STEP_COUNTER)),
            implemented = true,
        ),
        Tool(
            ToolId.FREE_FALL, R.string.tool_free_fall, R.string.tool_free_fall_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.FRICTION, R.string.tool_friction, R.string.tool_friction_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.ELEVATOR, R.string.tool_elevator, R.string.tool_elevator_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER, DataSourceId.GRAVITY, DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.JUMP_ROPE, R.string.tool_jump_rope, R.string.tool_jump_rope_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
        ),
        Tool(
            ToolId.INDOOR_TRACK, R.string.tool_indoor_track, R.string.tool_indoor_track_blurb, MOTION, M,
            permissions = setOf(ACTIVITY_RECOGNITION),
            sources = listOf(DataSourceId.ROTATION_VECTOR, DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.STEP_COUNTER), needs(Hardware.ROTATION_VECTOR)),
            implemented = true,
        ),
        Tool(
            ToolId.DICE, R.string.tool_dice, R.string.tool_dice_blurb, MOTION, M,
            sources = listOf(DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.ACCELEROMETER)),
            implemented = true,
        ),

        // ── 尺寸与角度 ──
        Tool(
            ToolId.LEVEL, R.string.tool_level, R.string.tool_level_blurb, SIZE_ANGLE, M,
            sources = listOf(DataSourceId.GRAVITY, DataSourceId.ACCELEROMETER),
            requires = listOf(anyOf(Hardware.GRAVITY, Hardware.ACCELEROMETER)),
            implemented = true,
            cardName = R.string.tool_level_card,
        ),
        Tool(ToolId.RULER, R.string.tool_ruler, R.string.tool_ruler_blurb, SIZE_ANGLE, M, implemented = true),
        // 默认在屏幕上量；「相机量角」时才要相机权限
        Tool(
            ToolId.PROTRACTOR, R.string.tool_protractor, R.string.tool_protractor_blurb, SIZE_ANGLE, M,
            optionalPermissions = setOf(CAMERA),
            implemented = true,
        ),
        // 默认沿手机顶边瞄准；「用相机瞄准」时才要相机权限
        Tool(
            ToolId.HEIGHT_METER, R.string.tool_height_meter, R.string.tool_height_meter_blurb, SIZE_ANGLE, M,
            optionalPermissions = setOf(CAMERA),
            sources = listOf(DataSourceId.GRAVITY, DataSourceId.ACCELEROMETER),
            requires = listOf(anyOf(Hardware.GRAVITY, Hardware.ACCELEROMETER)),
            implemented = true,
        ),
        Tool(
            ToolId.AR_MEASURE, R.string.tool_ar_measure, R.string.tool_ar_measure_blurb, SIZE_ANGLE, M,
            permissions = setOf(CAMERA),
            requires = listOf(needs(Hardware.BACK_CAMERA), needs(Hardware.ARCORE)),
            tag = R.string.tool_ar_measure_tag,
            implemented = true,
        ),
        Tool(
            ToolId.SONAR, R.string.tool_sonar, R.string.tool_sonar_blurb, SIZE_ANGLE, M,
            permissions = setOf(MICROPHONE),
            sources = listOf(DataSourceId.MICROPHONE),
            requires = listOf(needs(Hardware.SPEAKER), needs(Hardware.MICROPHONE)),
            implemented = true,
        ),
        Tool(
            ToolId.WIFI_RTT, R.string.tool_wifi_rtt, R.string.tool_wifi_rtt_blurb, SIZE_ANGLE, M,
            permissions = setOf(WIFI_RANGING),
            sources = listOf(DataSourceId.WIFI),
            requires = listOf(needs(Hardware.WIFI_RTT)),
            tag = R.string.tool_wifi_rtt_tag,
            implemented = true,
        ),
        Tool(
            ToolId.UWB_RANGING, R.string.tool_uwb_ranging, R.string.tool_uwb_ranging_blurb, SIZE_ANGLE, M,
            permissions = setOf(UWB_RANGING),
            requires = listOf(needs(Hardware.UWB)),
            tag = R.string.tool_uwb_ranging_tag,
            implemented = true,
        ),
        Tool(
            ToolId.PAIR_RANGING, R.string.tool_pair_ranging, R.string.tool_pair_ranging_blurb, SIZE_ANGLE, M,
            permissions = setOf(MICROPHONE),
            sources = listOf(DataSourceId.MICROPHONE),
            requires = listOf(needs(Hardware.SPEAKER), needs(Hardware.MICROPHONE)),
            implemented = true,
        ),
        Tool(
            ToolId.BLE_CS_RANGING, R.string.tool_ble_cs_ranging, R.string.tool_ble_cs_ranging_blurb, SIZE_ANGLE, M,
            permissions = setOf(BLE_CS_RANGING),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_CS)),
            tag = R.string.tool_ble_cs_ranging_tag,
            implemented = true,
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
        Tool(
            ToolId.ALTITUDE_PRESSURE, R.string.tool_altitude_pressure, R.string.tool_altitude_pressure_blurb,
            POSITION, M,
            // 用卫星海拔校准参考气压时才要精确位置
            optionalPermissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.BAROMETER)),
            implemented = true,
            tag = R.string.tool_altitude_pressure_tag,
        ),
        Tool(
            ToolId.SEXTANT, R.string.tool_sextant, R.string.tool_sextant_blurb, POSITION, M,
            optionalPermissions = setOf(CAMERA, LOCATION_APPROXIMATE),
            sources = listOf(DataSourceId.GRAVITY, DataSourceId.ACCELEROMETER),
            requires = listOf(anyOf(Hardware.GRAVITY, Hardware.ACCELEROMETER)),
        ),
        gnss(ToolId.GPS, R.string.tool_gps, R.string.tool_gps_blurb, implemented = true),
        // 「原始观测量」按钮通往 GNSS 原始观测量数据源页
        gnss(
            ToolId.SKY_VIEW, R.string.tool_sky_view, R.string.tool_sky_view_blurb, implemented = true,
            extraSources = listOf(DataSourceId.GNSS_MEASUREMENTS),
        ),
        Tool(
            ToolId.SPEEDOMETER, R.string.tool_speedometer, R.string.tool_speedometer_blurb, POSITION, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.GNSS, DataSourceId.PRESSURE),
            requires = listOf(needs(Hardware.GNSS)),
            implemented = true,
        ),
        gnss(ToolId.TRACK, R.string.tool_track, R.string.tool_track_blurb, implemented = true),
        Tool(
            ToolId.SUN_MOON, R.string.tool_sun_moon, R.string.tool_sun_moon_blurb, POSITION, M,
            permissions = setOf(LOCATION_APPROXIMATE),
            implemented = true,
        ),
        Tool(
            ToolId.SAT_PASS, R.string.tool_sat_pass, R.string.tool_sat_pass_blurb, POSITION, M,
            permissions = setOf(LOCATION_APPROXIMATE),
            implemented = true,
        ),
        Tool(
            ToolId.VEHICLE_PERFORMANCE, R.string.tool_vehicle_performance, R.string.tool_vehicle_performance_blurb,
            POSITION, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.GNSS, DataSourceId.ACCELEROMETER),
            requires = listOf(needs(Hardware.GNSS), needs(Hardware.ACCELEROMETER)),
        ),
        Tool(
            ToolId.GNSS_TIME, R.string.tool_gnss_time, R.string.tool_gnss_time_blurb, POSITION, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.GNSS_MEASUREMENTS),
            requires = listOf(needs(Hardware.GNSS)),
            implemented = true,
        ),
        Tool(
            ToolId.NAV_MESSAGE, R.string.tool_nav_message, R.string.tool_nav_message_blurb, POSITION, M,
            permissions = setOf(LOCATION_PRECISE),
            requires = listOf(needs(Hardware.GNSS)),
            tag = R.string.tool_nav_message_tag,
            implemented = true,
        ),
        gnss(
            ToolId.DUAL_FREQ, R.string.tool_dual_freq, R.string.tool_dual_freq_blurb,
            extraSources = listOf(DataSourceId.GNSS_MEASUREMENTS),
        ).copy(tag = R.string.tool_dual_freq_tag),

        // ── 无线信号 ──
        // 蜂窝：小区信息只要精确位置；数卡槽、运营商名称、信号强度用的都是不要权限的方法，不需要电话状态权限
        Tool(
            ToolId.CELLULAR, R.string.tool_cellular, R.string.tool_cellular_blurb, WIRELESS, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.CELLULAR),
            requires = listOf(needs(Hardware.TELEPHONY)),
            implemented = true,
        ),
        Tool(
            ToolId.WIFI_SIGNAL, R.string.tool_wifi_signal, R.string.tool_wifi_signal_blurb, WIRELESS, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.WIFI),
            requires = listOf(needs(Hardware.WIFI)),
            implemented = true,
        ),
        Tool(
            ToolId.CELL_LOG, R.string.tool_cell_log, R.string.tool_cell_log_blurb, WIRELESS, M,
            permissions = setOf(LOCATION_PRECISE),
            sources = listOf(DataSourceId.CELLULAR, DataSourceId.GNSS),
            requires = listOf(needs(Hardware.TELEPHONY)),
            implemented = true,
        ),
        Tool(
            ToolId.SIGNAL_MAP, R.string.tool_signal_map, R.string.tool_signal_map_blurb, WIRELESS, M,
            sources = listOf(DataSourceId.WIFI, DataSourceId.CELLULAR),
            requires = listOf(anyOf(Hardware.WIFI, Hardware.TELEPHONY)),
        ),
        Tool(
            ToolId.BLE_SCAN, R.string.tool_ble_scan, R.string.tool_ble_scan_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
            implemented = true,
        ),
        Tool(
            ToolId.GATT_BROWSER, R.string.tool_gatt_browser, R.string.tool_gatt_browser_blurb, WIRELESS, M,
            // 选设备时扫描 + 连接；带地址进来只要连接，页面里另用 BLUETOOTH_CONNECT
            permissions = setOf(NEARBY_DEVICES_CONNECT),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
            implemented = true,
        ),
        Tool(
            ToolId.BLE_FINDER, R.string.tool_ble_finder, R.string.tool_ble_finder_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
            implemented = true,
        ),
        Tool(
            ToolId.TRACKER_RADAR, R.string.tool_tracker_radar, R.string.tool_tracker_radar_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
            implemented = true,
        ),
        Tool(
            ToolId.BT_CLASSIC, R.string.tool_bt_classic, R.string.tool_bt_classic_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            optionalPermissions = setOf(BLUETOOTH_CONNECT),
            requires = listOf(needs(Hardware.BLUETOOTH_CLASSIC)),
        ),
        Tool(
            ToolId.DRONE_ID, R.string.tool_drone_id, R.string.tool_drone_id_blurb, WIRELESS, M,
            permissions = setOf(NEARBY_DEVICES),
            sources = listOf(DataSourceId.BLUETOOTH),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
        ),
        Tool(
            ToolId.BLE_BEACON, R.string.tool_ble_beacon, R.string.tool_ble_beacon_blurb, WIRELESS, E,
            permissions = setOf(BLUETOOTH_ADVERTISE),
            requires = listOf(needs(Hardware.BLUETOOTH_LE)),
            implemented = true,
        ),
        Tool(
            ToolId.BLE_SENSOR, R.string.tool_ble_sensor, R.string.tool_ble_sensor_blurb, WIRELESS, E,
            permissions = setOf(BLUETOOTH_PERIPHERAL),
            sources = listOf(DataSourceId.PRESSURE, DataSourceId.LIGHT, DataSourceId.BATTERY),
            requires = listOf(needs(Hardware.BLUETOOTH_LE), anyOf(Hardware.BAROMETER, Hardware.LIGHT)),
            implemented = true,
        ),
        Tool(
            ToolId.BLUETOOTH_HID, R.string.tool_bluetooth_hid, R.string.tool_bluetooth_hid_blurb, WIRELESS, E,
            permissions = setOf(BLUETOOTH_PERIPHERAL),
            sources = listOf(DataSourceId.GYROSCOPE, DataSourceId.GRAVITY),
            requires = listOf(needs(Hardware.BLUETOOTH_CLASSIC)),
            implemented = true,
        ),
        Tool(
            ToolId.NFC, R.string.tool_nfc, R.string.tool_nfc_blurb, WIRELESS, setOf(MEASURE, EMIT),
            requires = listOf(needs(Hardware.NFC)),
            implemented = true,
        ),
        Tool(
            ToolId.TAG_EMULATOR, R.string.tool_tag_emulator, R.string.tool_tag_emulator_blurb, WIRELESS, E,
            requires = listOf(needs(Hardware.NFC), needs(Hardware.NFC_HCE)),
            implemented = true,
        ),
        Tool(
            ToolId.READER_PROBE, R.string.tool_reader_probe, R.string.tool_reader_probe_blurb, WIRELESS, M,
            requires = listOf(needs(Hardware.NFC), needs(Hardware.NFC_HCE)),
            tag = R.string.tool_reader_probe_tag,
            implemented = true,
        ),
        Tool(
            ToolId.BANK_CARD, R.string.tool_bank_card, R.string.tool_bank_card_blurb, WIRELESS, M,
            requires = listOf(needs(Hardware.NFC)),
            implemented = true,
        ),
        Tool(
            ToolId.PASSPORT, R.string.tool_passport, R.string.tool_passport_blurb, WIRELESS, M,
            requires = listOf(needs(Hardware.NFC)),
            implemented = true,
        ),
        Tool(
            ToolId.IR_REMOTE, R.string.tool_ir_remote, R.string.tool_ir_remote_blurb, WIRELESS, E,
            requires = listOf(needs(Hardware.CONSUMER_IR)),
            tag = R.string.tool_ir_remote_tag,
            implemented = true,
        ),
        Tool(
            ToolId.IR_LIBRARY, R.string.tool_ir_library, R.string.tool_ir_library_blurb, WIRELESS, E,
            requires = listOf(needs(Hardware.CONSUMER_IR)),
            tag = R.string.tool_ir_library_tag,
            implemented = true,
        ),
        Tool(
            ToolId.IR_SHUTTER, R.string.tool_ir_shutter, R.string.tool_ir_shutter_blurb, WIRELESS, E,
            requires = listOf(needs(Hardware.CONSUMER_IR)),
            tag = R.string.tool_ir_shutter_tag,
            implemented = true,
        ),

        // ── 设备本体 ──
        Tool(
            ToolId.BATTERY, R.string.tool_battery, R.string.tool_battery_blurb, DEVICE, M,
            sources = listOf(DataSourceId.BATTERY),
            requires = listOf(needs(Hardware.BATTERY)),
            implemented = true,
        ),
        Tool(
            ToolId.USB, R.string.tool_usb, R.string.tool_usb_blurb, DEVICE, M,
            permissions = setOf(USB_DEVICE),
            // UVC 摄像头的预览要相机权限，只在点「打开预览」时申请
            optionalPermissions = setOf(CAMERA),
            requires = listOf(needs(Hardware.USB_HOST)),
            implemented = true,
        ),
        Tool(ToolId.SENSOR_LIST, R.string.tool_sensor_list, R.string.tool_sensor_list_blurb, DEVICE, M, implemented = true),
        Tool(
            ToolId.AUDIO_CHECK, R.string.tool_audio_check, R.string.tool_audio_check_blurb, DEVICE, M,
            optionalPermissions = setOf(MICROPHONE),
            sources = listOf(DataSourceId.MICROPHONE),
            requires = listOf(needs(Hardware.SPEAKER), needs(Hardware.MICROPHONE)),
            implemented = true,
        ),
        Tool(ToolId.INPUT_TEST, R.string.tool_input_test, R.string.tool_input_test_blurb, DEVICE, M, implemented = true),
        // 麦克风（可选）和运动传感器噪声的最低位 → 健康检测、熵估计 → SHA-256 → 随机数。
        // 四样里有一样就能用；气压计只观察、不计入
        Tool(
            ToolId.NOISE_RNG, R.string.tool_noise_rng, R.string.tool_noise_rng_blurb, DEVICE, M,
            optionalPermissions = setOf(MICROPHONE),
            sources = listOf(
                DataSourceId.MICROPHONE, DataSourceId.ACCELEROMETER, DataSourceId.GYROSCOPE,
                DataSourceId.MAGNETIC_FIELD, DataSourceId.PRESSURE,
            ),
            requires = listOf(anyOf(Hardware.MICROPHONE, Hardware.ACCELEROMETER, Hardware.GYROSCOPE, Hardware.MAGNETOMETER)),
            implemented = true,
        ),
    )

    private val byId: Map<ToolId, Tool> = all.associateBy { it.id }

    operator fun get(id: ToolId): Tool = byId.getValue(id)

    /** 某个分类的工具，保持目录顺序。 */
    fun inCategory(category: Category): List<Tool> = all.filter { it.category == category }

    private val sectionTable: Map<Category, List<ToolSection>> = mapOf(
        LIGHT_COLOR to listOf(
            ToolSection(
                R.string.section_measure, R.string.section_note_light_measure, R.string.section_measure,
                listOf(
                    ToolId.LIGHT_METER, ToolId.COLOR_PICKER, ToolId.COLOR_TEMPERATURE, ToolId.EXPOSURE,
                    ToolId.FLICKER_DETECTOR,
                ),
            ),
            ToolSection(
                R.string.section_emit, R.string.section_note_no_permission, R.string.section_emit,
                listOf(
                    ToolId.FLASHLIGHT, ToolId.COLOR_GENERATOR, ToolId.STROBE, ToolId.BARCODE,
                    ToolId.QR_TRANSFER,
                ),
            ),
        ),
        SOUND to listOf(
            ToolSection(
                R.string.section_measure, R.string.section_note_sound_measure, R.string.section_measure,
                listOf(
                    ToolId.SOUND_LEVEL, ToolId.PITCH, ToolId.OSCILLOSCOPE, ToolId.SPECTRUM,
                    ToolId.ACOUSTIC_STOPWATCH, ToolId.REVERB_RT60, ToolId.TIMEGRAPHER,
                ),
            ),
            ToolSection(
                R.string.section_lab, R.string.section_note_sound_measure, R.string.section_lab,
                listOf(
                    ToolId.BOUNCING_BALL, ToolId.TAP_TEST, ToolId.ACOUSTIC_TACHOMETER, ToolId.MAINS_FREQUENCY,
                    ToolId.DOPPLER,
                ),
            ),
            ToolSection(
                R.string.section_emit, R.string.section_note_no_permission, R.string.section_emit,
                listOf(
                    ToolId.TONE_GENERATOR, ToolId.NOISE_GENERATOR, ToolId.METRONOME, ToolId.DTMF,
                    ToolId.HEARING_TEST, ToolId.RADIO_CLOCK,
                ),
            ),
        ),
        MOTION to listOf(
            ToolSection(
                R.string.section_measure, R.string.section_note_motion_measure, null,
                listOf(
                    ToolId.G_METER, ToolId.ATTITUDE, ToolId.VIBRATION_SPECTRUM, ToolId.PEDOMETER,
                ),
            ),
            ToolSection(
                R.string.section_lab, R.string.section_note_motion_lab, null,
                listOf(
                    ToolId.FREE_FALL, ToolId.FRICTION, ToolId.ELEVATOR, ToolId.JUMP_ROPE, ToolId.INDOOR_TRACK,
                    ToolId.DICE,
                ),
            ),
        ),
        SIZE_ANGLE to listOf(
            ToolSection(
                R.string.section_handy, R.string.section_note_no_permission, R.string.section_handy,
                listOf(
                    ToolId.LEVEL, ToolId.RULER, ToolId.PROTRACTOR, ToolId.HEIGHT_METER,
                ),
            ),
            ToolSection(
                R.string.section_ranging, R.string.section_note_ranging, R.string.section_ranging,
                listOf(
                    ToolId.AR_MEASURE, ToolId.SONAR, ToolId.WIFI_RTT, ToolId.UWB_RANGING, ToolId.PAIR_RANGING,
                    ToolId.BLE_CS_RANGING,
                ),
            ),
        ),
        POSITION to listOf(
            ToolSection(
                R.string.section_note_no_permission, null, null,
                listOf(
                    ToolId.COMPASS, ToolId.ALTITUDE_PRESSURE, ToolId.SEXTANT,
                ),
            ),
            ToolSection(
                R.string.section_note_location, null, null,
                listOf(
                    ToolId.GPS, ToolId.SKY_VIEW, ToolId.SPEEDOMETER, ToolId.TRACK, ToolId.SUN_MOON,
                    ToolId.SAT_PASS, ToolId.VEHICLE_PERFORMANCE,
                ),
            ),
            ToolSection(
                R.string.section_gnss_signal, R.string.section_note_location, null,
                listOf(
                    ToolId.GNSS_TIME, ToolId.NAV_MESSAGE, ToolId.DUAL_FREQ,
                ),
            ),
        ),
        WIRELESS to listOf(
            ToolSection(
                R.string.section_cell_wifi, R.string.section_note_cell_wifi, null,
                listOf(
                    ToolId.CELLULAR, ToolId.WIFI_SIGNAL, ToolId.CELL_LOG, ToolId.SIGNAL_MAP,
                ),
            ),
            ToolSection(
                R.string.section_bt_nearby, R.string.section_note_bt_nearby, null,
                listOf(
                    ToolId.BLE_SCAN, ToolId.GATT_BROWSER, ToolId.BLE_FINDER, ToolId.TRACKER_RADAR,
                    ToolId.BT_CLASSIC, ToolId.DRONE_ID,
                ),
            ),
            ToolSection(
                R.string.section_bt_peripheral, R.string.section_note_bt_peripheral, null,
                listOf(
                    ToolId.BLE_BEACON, ToolId.BLE_SENSOR, ToolId.BLUETOOTH_HID,
                ),
            ),
            ToolSection(
                R.string.section_nfc, R.string.section_note_no_permission, null,
                listOf(
                    ToolId.NFC, ToolId.TAG_EMULATOR, ToolId.READER_PROBE, ToolId.BANK_CARD, ToolId.PASSPORT,
                ),
            ),
            ToolSection(
                R.string.section_ir, R.string.section_note_no_permission, null,
                listOf(
                    ToolId.IR_REMOTE, ToolId.IR_LIBRARY, ToolId.IR_SHUTTER,
                ),
            ),
        ),
        DEVICE to listOf(
            ToolSection(
                R.string.section_tools, R.string.section_note_no_permission, null,
                listOf(
                    ToolId.BATTERY, ToolId.USB, ToolId.SENSOR_LIST, ToolId.AUDIO_CHECK, ToolId.INPUT_TEST,
                    ToolId.NOISE_RNG,
                ),
            ),
        ),
    )

    /**
     * 新稿分类页的栏，每个工具恰好出现一次。头部统计：全部栏都有 [ToolSection.countLabel] 时写
     * 「N 个工具 · a 个X，b 个Y」，否则只写「N 个工具」（文案见 `catalog_tool_count`、`catalog_section_count`）。
     */
    fun sections(category: Category): List<ToolSection> = sectionTable.getValue(category)

    /** 分类页头部要不要分栏统计。 */
    fun showsSectionCounts(category: Category): Boolean = sections(category).all { it.countLabel != null }

    /** 分类页头部的统计数据。 */
    fun header(category: Category): CategoryHeader = CategoryHeader(
        total = inCategory(category).size,
        parts = if (showsSectionCounts(category)) {
            sections(category).map { CategoryHeader.Part(it.countLabel!!, it.tools.size) }
        } else {
            emptyList()
        },
    )

    /** 每个分类页底部「背后的数据源」，按新稿顺序。是否出现还要看本机硬件。 */
    fun sourcesBehind(category: Category): List<DataSourceId> = when (category) {
        LIGHT_COLOR -> listOf(DataSourceId.LIGHT)
        SOUND -> listOf(DataSourceId.MICROPHONE)
        MOTION -> listOf(
            DataSourceId.ACCELEROMETER, DataSourceId.LINEAR_ACCELERATION,
            DataSourceId.GYROSCOPE, DataSourceId.ROTATION_VECTOR,
        )
        SIZE_ANGLE -> listOf(DataSourceId.ACCELEROMETER, DataSourceId.GRAVITY)
        POSITION -> listOf(DataSourceId.MAGNETIC_FIELD, DataSourceId.PRESSURE, DataSourceId.GNSS_MEASUREMENTS)
        WIRELESS -> listOf(DataSourceId.CELLULAR, DataSourceId.WIFI, DataSourceId.BLUETOOTH)
        DEVICE -> listOf(DataSourceId.BATTERY, DataSourceId.VENDOR_SENSORS)
    }

    /**
     * 数据源页「用到它的工具」，按新稿列出（新稿只列主要的几个，不是全部读它的工具；
     * 例如麦克风页只列声级计、频谱分析仪、示波器）。新稿没画的数据源按 [Tool.sources] 推出来。
     */
    private val usedBy: Map<DataSourceId, List<ToolId>> = mapOf(
        DataSourceId.ACCELEROMETER to listOf(ToolId.G_METER, ToolId.LEVEL, ToolId.VIBRATION_SPECTRUM),
        DataSourceId.LINEAR_ACCELERATION to emptyList(),
        DataSourceId.GRAVITY to listOf(ToolId.LEVEL),
        DataSourceId.GYROSCOPE to emptyList(),
        DataSourceId.ROTATION_VECTOR to listOf(ToolId.ATTITUDE, ToolId.COMPASS),
        DataSourceId.MAGNETIC_FIELD to listOf(ToolId.COMPASS),
        DataSourceId.LIGHT to listOf(ToolId.LIGHT_METER, ToolId.EXPOSURE),
        DataSourceId.PRESSURE to listOf(ToolId.ALTITUDE_PRESSURE, ToolId.SPEEDOMETER),
        DataSourceId.PROXIMITY to emptyList(),
        DataSourceId.MICROPHONE to listOf(ToolId.SOUND_LEVEL, ToolId.SPECTRUM, ToolId.OSCILLOSCOPE),
        DataSourceId.GNSS_MEASUREMENTS to listOf(ToolId.SKY_VIEW),
        DataSourceId.CELLULAR to listOf(ToolId.CELLULAR),
        DataSourceId.WIFI to listOf(ToolId.WIFI_SIGNAL, ToolId.WIFI_RTT),
        DataSourceId.BLUETOOTH to listOf(ToolId.BLE_SCAN),
        DataSourceId.BATTERY to listOf(ToolId.BATTERY),
        DataSourceId.VENDOR_SENSORS to emptyList(),
    )

    /** 数据源页的「用到它的工具」。 */
    fun usingSource(source: DataSourceId): List<Tool> =
        usedBy[source]?.map { get(it) } ?: all.filter { source in it.sources }

    private fun mic(id: ToolId, name: Int, blurb: Int, implemented: Boolean = false) = Tool(
        id, name, blurb, SOUND, M,
        permissions = setOf(MICROPHONE),
        sources = listOf(DataSourceId.MICROPHONE),
        requires = listOf(needs(Hardware.MICROPHONE)),
        implemented = implemented,
    )

    private fun gnss(
        id: ToolId,
        name: Int,
        blurb: Int,
        implemented: Boolean = false,
        extraSources: List<DataSourceId> = emptyList(),
    ) = Tool(
        id, name, blurb, POSITION, M,
        permissions = setOf(LOCATION_PRECISE),
        sources = listOf(DataSourceId.GNSS) + extraSources,
        requires = listOf(needs(Hardware.GNSS)),
        implemented = implemented,
    )
}
