package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import java.util.Base64

/** 全部路由。路由字符串只在这里拼，页面里不要手写。 */
object Routes {
    const val HOME = "home"

    const val ARG_CATEGORY = "category"
    const val CATEGORY = "category/{$ARG_CATEGORY}"

    /** 数据源页的参数是 [SourceKey.encode] 的结果：枚举里的数据源就是枚举名，其余传感器见 [SourceKey]。 */
    const val ARG_SOURCE = "source"
    const val DATA_SOURCE = "source/{$ARG_SOURCE}"

    const val SEARCH = "search"

    /** 一条记录的详情页，参数是 `RecordMeta.id`（只含数字、小写字母和连字符）。 */
    const val ARG_RECORD = "record"
    const val RECORD = "record/{$ARG_RECORD}"

    // 设置和它的子页
    const val SETTINGS = "settings"
    const val SETTINGS_TOOLS = "settings/tools"
    const val SETTINGS_LICENSES = "settings/licenses"

    /** 换首页三格读数，参数是进去时选中第几格（0 起）。 */
    const val ARG_SLOT = "slot"
    const val SETTINGS_HOME_TILES = "settings/home_tiles/{$ARG_SLOT}"

    /** 一份许可的全文，参数是 `LicenseText` 的枚举名。 */
    const val ARG_LICENSE = "license"
    const val SETTINGS_LICENSE = "settings/license/{$ARG_LICENSE}"

    // v0.0.1 的五个工具
    const val LIGHT_METER = "tool/light_meter"
    const val LEVEL = "tool/level"
    const val COMPASS = "tool/compass"
    const val SOUND_LEVEL = "tool/sound_level"
    const val SKY_VIEW = "tool/sky_view"

    // 光学
    const val COLOR_PICK = "tool/color_pick"
    const val COLOR_TEMP = "tool/color_temp"
    const val LASER_DISTANCE = "tool/laser_distance"
    const val FLASH = "tool/flash"
    const val COLOR_GEN = "tool/color_gen"
    const val BARCODE = "tool/barcode"
    const val LIGHT_CODE = "tool/light_code"
    const val TEXT_BOARD = "tool/text_board"

    // 声学
    const val PITCH = "tool/pitch"
    const val VOICE_PITCH = "tool/voice_pitch"
    const val SCOPE = "tool/scope"
    const val SPECTRUM = "tool/spectrum"
    const val ACOUSTIC_TIMER = "tool/acoustic_timer"
    const val TONE_GEN = "tool/tone_gen"
    const val NOISE_GEN = "tool/noise_gen"
    const val METRONOME = "tool/metronome"
    const val DTMF = "tool/dtmf"
    const val HEARING_TEST = "tool/hearing_test"
    const val RADIO_CLOCK = "tool/radio_clock"

    // 惯性
    const val G_METER = "tool/g_meter"
    const val ATTITUDE = "tool/attitude"
    const val VIBRATION = "tool/vibration"
    const val PEDOMETER = "tool/pedometer"
    const val GYRO_ANGLE = "tool/gyro_angle"
    const val SEXTANT = "tool/sextant"

    // 定位
    const val ALTITUDE = "tool/altitude"
    const val GPS = "tool/gps"
    const val SPEEDOMETER = "tool/speedometer"
    const val GNSS_TIME = "tool/gnss_time"
    const val DUAL_FREQ = "tool/dual_freq"

    // 射频
    const val CELL_SIGNAL = "tool/cell_signal"
    const val WIFI_SIGNAL = "tool/wifi_signal"
    const val BLE_SCAN = "tool/ble_scan"
    const val NFC = "tool/nfc"
    const val IR_REMOTE = "tool/ir_remote"
    const val BLE_FINDER = "tool/ble_finder"

    /** 已经选好目标的蓝牙寻物（从蓝牙扫描详情、跟踪器雷达点进来）。参数是去掉冒号的 MAC 地址，见 [bleFinderDevice]。 */
    const val ARG_ADDRESS = "address"
    const val BLE_FINDER_DEVICE = "tool/ble_finder/{$ARG_ADDRESS}"

    /** 连着一台蓝牙设备（从蓝牙扫描详情点「连接」进来）。参数是去掉冒号的 MAC 地址和编码过的名称，见 [bleLinkDevice]。 */
    const val ARG_NAME = "name"
    const val BLE_LINK_DEVICE = "tool/ble_scan/link/{$ARG_ADDRESS}/{$ARG_NAME}"
    const val TRACKER_RADAR = "tool/tracker_radar"
    const val BLUETOOTH_HID = "tool/bluetooth_hid"
    const val READER_PROBE = "tool/reader_probe"
    const val IR_SHUTTER = "tool/ir_shutter"
    const val WIFI_RTT = "tool/wifi_rtt"

    // 综合
    const val RULER = "tool/ruler"
    const val PROTRACTOR = "tool/protractor"
    const val AR_MEASURE = "tool/ar_measure"
    const val DICE = "tool/dice"
    const val NOISE_RNG = "tool/noise_rng"

    // 设备本体
    const val BATTERY = "tool/battery"
    const val USB = "tool/usb"
    const val SENSOR_LIST = "tool/sensor_list"
    const val AUDIO_CHECK = "tool/audio_check"
    const val INPUT_TEST = "tool/input_test"
    const val HARDWARE_CHECK = "tool/hardware_check"

    fun category(category: Category) = "category/${category.name}"

    fun dataSource(id: DataSourceId) = dataSource(SourceKey.Builtin(id))

    fun dataSource(key: SourceKey) = "source/${key.encode()}"

    fun homeTiles(slot: Int) = "settings/home_tiles/$slot"

    fun license(name: String) = "settings/license/$name"

    /** 记录详情页的路由；id 不是 `RecordStore` 给出的那种形式时返回 null。 */
    fun record(id: String): String? = id.takeIf(RECORD_ID::matches)?.let { "record/$it" }

    /** 直接找某台设备的蓝牙寻物路由。[address] 是 `AA:BB:CC:DD:EE:FF` 形式；不合法或蓝牙寻物还没实现时返回 null。 */
    fun bleFinderDevice(address: String): String? {
        if (!ToolCatalog[ToolId.BLE_FINDER].implemented || !MAC_ADDRESS.matches(address)) return null
        return "tool/ble_finder/${address.replace(":", "").uppercase()}"
    }

    /** 连接某台设备的路由。[name] 是广播里的名称，没有为 null；地址不合法时返回 null。 */
    fun bleLinkDevice(address: String, name: String?): String? {
        if (!MAC_ADDRESS.matches(address)) return null
        // 名称里什么字符都可能有，编成 URL 里安全的字符；没有名称写一个「-」（不是合法的编码，不会和名称混）
        val encoded = name?.takeIf { it.isNotEmpty() }?.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8)) } ?: NO_NAME
        return "tool/ble_scan/link/${address.replace(":", "").uppercase()}/$encoded"
    }

    /** [bleLinkDevice] 里名称的反向；没有名称或者解不开时为 null。 */
    fun parseName(arg: String?): String? {
        if (arg == null || arg == NO_NAME) return null
        return try {
            String(Base64.getUrlDecoder().decode(arg), Charsets.UTF_8).takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private const val NO_NAME = "-"

    /** [bleFinderDevice] 的反向：路由参数还原成带冒号的 MAC 地址。 */
    fun parseAddress(arg: String?): String? =
        arg?.takeIf(MAC_HEX::matches)?.uppercase()?.chunked(2)?.joinToString(":")

    private val RECORD_ID = Regex("[0-9A-Za-z_-]{1,128}")
    private val MAC_ADDRESS = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
    private val MAC_HEX = Regex("[0-9A-Fa-f]{12}")

    /**
     * 工具页的路由；还没实现的工具（目录里 `implemented = false`）返回 null，[AppNavigator.openTool] 因此什么也不做。
     * 导航图里每个工具都已经接好（见 [toolRoute]），做完一个工具只要在目录里把 `implemented` 改成 true。
     */
    fun tool(id: ToolId): String? = toolRoute(id).takeIf { ToolCatalog[id].implemented }

    /** 每个工具的路由，不管做没做完。导航图用它注册目的地。 */
    fun toolRoute(id: ToolId): String = when (id) {
        ToolId.LIGHT_METER -> LIGHT_METER
        ToolId.LEVEL -> LEVEL
        ToolId.COMPASS -> COMPASS
        ToolId.SOUND_LEVEL -> SOUND_LEVEL
        ToolId.SKY_VIEW -> SKY_VIEW
        ToolId.COLOR_PICKER -> COLOR_PICK
        ToolId.COLOR_TEMPERATURE -> COLOR_TEMP
        ToolId.FLASH -> FLASH
        ToolId.COLOR_GENERATOR -> COLOR_GEN
        ToolId.PITCH -> PITCH
        ToolId.VOICE_PITCH -> VOICE_PITCH
        ToolId.OSCILLOSCOPE -> SCOPE
        ToolId.SPECTRUM -> SPECTRUM
        ToolId.ACOUSTIC_STOPWATCH -> ACOUSTIC_TIMER
        ToolId.TONE_GENERATOR -> TONE_GEN
        ToolId.NOISE_GENERATOR -> NOISE_GEN
        ToolId.METRONOME -> METRONOME
        ToolId.G_METER -> G_METER
        ToolId.ATTITUDE -> ATTITUDE
        ToolId.VIBRATION_SPECTRUM -> VIBRATION
        ToolId.PEDOMETER -> PEDOMETER
        ToolId.RULER -> RULER
        ToolId.PROTRACTOR -> PROTRACTOR
        ToolId.GYRO_ANGLE -> GYRO_ANGLE
        ToolId.AR_MEASURE -> AR_MEASURE
        ToolId.WIFI_RTT -> WIFI_RTT
        ToolId.ALTITUDE_PRESSURE -> ALTITUDE
        ToolId.GPS -> GPS
        ToolId.SPEEDOMETER -> SPEEDOMETER
        ToolId.CELLULAR -> CELL_SIGNAL
        ToolId.WIFI_SIGNAL -> WIFI_SIGNAL
        ToolId.BLE_SCAN -> BLE_SCAN
        ToolId.NFC -> NFC
        ToolId.IR_REMOTE -> IR_REMOTE
        ToolId.BATTERY -> BATTERY
        ToolId.USB -> USB
        ToolId.SENSOR_LIST -> SENSOR_LIST
        ToolId.BARCODE -> BARCODE
        ToolId.LIGHT_CODE -> LIGHT_CODE
        ToolId.TEXT_BOARD -> TEXT_BOARD
        ToolId.LASER_DISTANCE -> LASER_DISTANCE
        ToolId.DTMF -> DTMF
        ToolId.HEARING_TEST -> HEARING_TEST
        ToolId.RADIO_CLOCK -> RADIO_CLOCK
        ToolId.DICE -> DICE
        ToolId.SEXTANT -> SEXTANT
        ToolId.GNSS_TIME -> GNSS_TIME
        ToolId.DUAL_FREQ -> DUAL_FREQ
        ToolId.BLE_FINDER -> BLE_FINDER
        ToolId.TRACKER_RADAR -> TRACKER_RADAR
        ToolId.BLUETOOTH_HID -> BLUETOOTH_HID
        ToolId.READER_PROBE -> READER_PROBE
        ToolId.IR_SHUTTER -> IR_SHUTTER
        ToolId.AUDIO_CHECK -> AUDIO_CHECK
        ToolId.INPUT_TEST -> INPUT_TEST
        ToolId.NOISE_RNG -> NOISE_RNG
        ToolId.HARDWARE_CHECK -> HARDWARE_CHECK
    }

    /**
     * 认不出的返回 null（导航图里这一页就不画）。拆掉的尺寸与角度可能还留在进程重建前保存的返回栈里，
     * 落到接手它的颜色和直尺、量角器、AR 测量的综合。
     */
    fun parseCategory(arg: String?): Category? =
        if (arg == REMOVED_SIZE_ANGLE) Category.OTHER else Category.entries.firstOrNull { it.name == arg }

    private const val REMOVED_SIZE_ANGLE = "SIZE_ANGLE"

    /** 只认枚举里的数据源（v0.0.1 的写法）；任意传感器用 [parseSourceKey]。 */
    fun parseDataSource(arg: String?): DataSourceId? = parseSourceKey(arg)?.builtinId

    fun parseSourceKey(arg: String?): SourceKey? = SourceKey.decode(arg)
}
