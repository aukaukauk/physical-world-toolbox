package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.core.permission.AppPermission

/**
 * 83 个工具的标识。前 44 个的顺序即 PRD「功能清单」表格里的顺序；后 39 个按分类追加在各自那一段的末尾。
 * 分段沿用 PRD 当时的分类，后来分类重排过（尺寸与角度拆到了别的分类）：工具属于哪个分类、显示顺序都看 [ToolCatalog.all]。
 */
enum class ToolId {
    // 光与色
    LIGHT_METER, COLOR_PICKER, COLOR_TEMPERATURE, EXPOSURE, FLICKER_DETECTOR,
    FLASHLIGHT, COLOR_GENERATOR, STROBE,
    BARCODE, QR_TRANSFER,

    // 声音
    SOUND_LEVEL, PITCH, OSCILLOSCOPE, SPECTRUM, ACOUSTIC_STOPWATCH,
    TONE_GENERATOR, NOISE_GENERATOR, METRONOME,
    BOUNCING_BALL, TAP_TEST, ACOUSTIC_TACHOMETER, DOPPLER, DTMF, HEARING_TEST, RADIO_CLOCK,

    // 运动与振动（PRD 的分段）
    G_METER, ATTITUDE, VIBRATION_SPECTRUM, PEDOMETER,
    FREE_FALL, ELEVATOR, INDOOR_TRACK, DICE,

    // 尺寸与角度（PRD 的分段，这个分类已经拆掉）
    RULER, PROTRACTOR, LEVEL, AR_MEASURE, HEIGHT_METER, SONAR, WIFI_RTT, UWB_RANGING,
    PAIR_RANGING, BLE_CS_RANGING,

    // 位置与导航
    COMPASS, GPS, SKY_VIEW, SPEEDOMETER, ALTITUDE_PRESSURE, SUN_MOON, TRACK,
    SEXTANT, SAT_PASS, VEHICLE_PERFORMANCE, GNSS_TIME, NAV_MESSAGE, DUAL_FREQ,

    // 无线信号
    CELLULAR, WIFI_SIGNAL, BLE_SCAN, GATT_BROWSER, NFC, IR_REMOTE,
    CELL_LOG, SIGNAL_MAP, BLE_FINDER, TRACKER_RADAR, BT_CLASSIC, DRONE_ID, BLE_BEACON, BLE_SENSOR,
    BLUETOOTH_HID, TAG_EMULATOR, READER_PROBE, BANK_CARD, PASSPORT, IR_LIBRARY, IR_SHUTTER,

    // 设备本体
    BATTERY, USB, SENSOR_LIST,
    AUDIO_CHECK, INPUT_TEST, NOISE_RNG,
}

/**
 * 工具目录里的一条。只有数据，不含任何界面类型。
 *
 * @property name 工具名（工具页标题）。
 * @property blurb 分类页卡片上的一行说明。可能是空字符串：新稿里有的卡片只有 [tag]（Wi-Fi RTT 测距）。
 * @property directions 测量 / 输出；NFC 两者都有。分类页的分栏不看它，见 [ToolSection]。
 * @property permissions 进入工具就需要的权限。
 * @property optionalPermissions 只有用到某个功能时才需要的权限（例如指南针的真北需要大致位置、曝光计算用相机时）。
 * @property sources 工具实际读取的数据源，工具页的「原始数据」入口用它。
 *   数据源页的「用到它的工具」按新稿单独列，见 [ToolCatalog.usingSource]。
 * @property requires 硬件要求，全部满足才算本机支持；见 [HardwareRequirement]。
 * @property implemented 是否已实现（有页面、可点进去）。没实现的在分类页标「待做」，不可点。
 * @property tag 卡片上说明文字前的小标签（「需气压计」「需 ARCore」）；没有为 null。
 * @property cardName 卡片上和工具页标题不一样时的名称（水平仪的卡片写「水平仪 / 倾角仪」）；一样时为 null。
 */
data class Tool(
    val id: ToolId,
    @StringRes val name: Int,
    @StringRes val blurb: Int,
    val category: Category,
    val directions: Set<Direction>,
    val permissions: Set<AppPermission> = emptySet(),
    val optionalPermissions: Set<AppPermission> = emptySet(),
    val sources: List<DataSourceId> = emptyList(),
    val requires: List<HardwareRequirement> = emptyList(),
    val implemented: Boolean = false,
    @StringRes val tag: Int? = null,
    @StringRes val cardName: Int? = null,
) {
    /** 卡片上显示的名称。 */
    @get:StringRes
    val cardTitle: Int get() = cardName ?: name

    /** 在给定的硬件集合上是否可用。 */
    fun isSupportedOn(present: Set<Hardware>): Boolean = requires.all { it.isMetBy(present) }
}
