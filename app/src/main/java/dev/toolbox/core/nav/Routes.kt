package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId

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

    // v0.0.1 的五个工具
    const val LIGHT_METER = "tool/light_meter"
    const val LEVEL = "tool/level"
    const val COMPASS = "tool/compass"
    const val SOUND_LEVEL = "tool/sound_level"
    const val SKY_VIEW = "tool/sky_view"

    // v0.0.2 光与色的七个工具
    const val COLOR_PICK = "tool/color_pick"
    const val COLOR_TEMP = "tool/color_temp"
    const val EXPOSURE = "tool/exposure"
    const val FLICKER = "tool/flicker"
    const val TORCH = "tool/torch"
    const val COLOR_GEN = "tool/color_gen"
    const val STROBE = "tool/strobe"
    const val BARCODE = "tool/barcode"
    const val QR_TRANSFER = "tool/qr_transfer"

    // 声音
    const val PITCH = "tool/pitch"
    const val SCOPE = "tool/scope"
    const val SPECTRUM = "tool/spectrum"
    const val ACOUSTIC_TIMER = "tool/acoustic_timer"
    const val REVERB = "tool/reverb"
    const val TIMEGRAPHER = "tool/timegrapher"
    const val TONE_GEN = "tool/tone_gen"
    const val NOISE_GEN = "tool/noise_gen"
    const val METRONOME = "tool/metronome"
    const val BOUNCING_BALL = "tool/bouncing_ball"
    const val TAP_TEST = "tool/tap_test"
    const val ACOUSTIC_TACHOMETER = "tool/acoustic_tachometer"
    const val MAINS_FREQUENCY = "tool/mains_frequency"
    const val DOPPLER = "tool/doppler"
    const val DTMF = "tool/dtmf"
    const val HEARING_TEST = "tool/hearing_test"
    const val RADIO_CLOCK = "tool/radio_clock"

    // 运动与振动
    const val G_METER = "tool/g_meter"
    const val ATTITUDE = "tool/attitude"
    const val VIBRATION = "tool/vibration"
    const val PEDOMETER = "tool/pedometer"
    const val FREE_FALL = "tool/free_fall"
    const val FRICTION = "tool/friction"
    const val ELEVATOR = "tool/elevator"
    const val JUMP_ROPE = "tool/jump_rope"
    const val INDOOR_TRACK = "tool/indoor_track"
    const val DICE = "tool/dice"

    // 尺寸与角度
    const val RULER = "tool/ruler"
    const val PROTRACTOR = "tool/protractor"
    const val HEIGHT = "tool/height"
    const val AR_MEASURE = "tool/ar_measure"
    const val SONAR = "tool/sonar"
    const val WIFI_RTT = "tool/wifi_rtt"
    const val UWB = "tool/uwb"
    const val PAIR_RANGING = "tool/pair_ranging"
    const val BLE_CS_RANGING = "tool/ble_cs_ranging"

    // 位置与导航
    const val ALTITUDE = "tool/altitude"
    const val GPS = "tool/gps"
    const val SPEEDOMETER = "tool/speedometer"
    const val TRACK = "tool/track"
    const val SUN_MOON = "tool/sun_moon"
    const val SEXTANT = "tool/sextant"
    const val SAT_PASS = "tool/sat_pass"
    const val VEHICLE_PERFORMANCE = "tool/vehicle_performance"
    const val GNSS_TIME = "tool/gnss_time"
    const val NAV_MESSAGE = "tool/nav_message"
    const val DUAL_FREQ = "tool/dual_freq"

    // 无线信号
    const val CELL_SIGNAL = "tool/cell_signal"
    const val WIFI_SIGNAL = "tool/wifi_signal"
    const val BLE_SCAN = "tool/ble_scan"
    const val GATT = "tool/gatt"

    /** 已经选好外设的 GATT 浏览器（从蓝牙扫描页点进来）。参数是去掉冒号的 MAC 地址，见 [gattDevice]。 */
    const val ARG_ADDRESS = "address"
    const val GATT_DEVICE = "tool/gatt/{$ARG_ADDRESS}"
    const val NFC = "tool/nfc"
    const val IR_REMOTE = "tool/ir_remote"
    const val CELL_LOG = "tool/cell_log"
    const val SIGNAL_MAP = "tool/signal_map"
    const val BLE_FINDER = "tool/ble_finder"

    /** 已经选好目标的蓝牙寻物（从蓝牙扫描详情、跟踪器雷达点进来）。参数同 [GATT_DEVICE]：去掉冒号的 MAC 地址，见 [bleFinderDevice]。 */
    const val BLE_FINDER_DEVICE = "tool/ble_finder/{$ARG_ADDRESS}"
    const val TRACKER_RADAR = "tool/tracker_radar"
    const val BT_CLASSIC = "tool/bt_classic"
    const val DRONE_ID = "tool/drone_id"
    const val BLE_BEACON = "tool/ble_beacon"
    const val BLE_SENSOR = "tool/ble_sensor"
    const val BLUETOOTH_HID = "tool/bluetooth_hid"
    const val TAG_EMULATOR = "tool/tag_emulator"
    const val READER_PROBE = "tool/reader_probe"
    const val BANK_CARD = "tool/bank_card"
    const val PASSPORT = "tool/passport"
    const val IR_LIBRARY = "tool/ir_library"
    const val IR_SHUTTER = "tool/ir_shutter"

    // 设备本体
    const val BATTERY = "tool/battery"
    const val USB = "tool/usb"
    const val SENSOR_LIST = "tool/sensor_list"
    const val AUDIO_CHECK = "tool/audio_check"
    const val INPUT_TEST = "tool/input_test"
    const val NOISE_RNG = "tool/noise_rng"

    fun category(category: Category) = "category/${category.name}"

    fun dataSource(id: DataSourceId) = dataSource(SourceKey.Builtin(id))

    fun dataSource(key: SourceKey) = "source/${key.encode()}"

    /** 记录详情页的路由；id 不是 `RecordStore` 给出的那种形式时返回 null。 */
    fun record(id: String): String? = id.takeIf(RECORD_ID::matches)?.let { "record/$it" }

    /**
     * 直接连某个 BLE 外设的 GATT 浏览器路由。[address] 是 `AA:BB:CC:DD:EE:FF` 形式的 MAC 地址，不合法时返回 null；
     * GATT 浏览器还没实现时也返回 null（和 [tool] 一样）。
     */
    fun gattDevice(address: String): String? {
        if (!ToolCatalog[ToolId.GATT_BROWSER].implemented || !MAC_ADDRESS.matches(address)) return null
        return "tool/gatt/${address.replace(":", "").uppercase()}"
    }

    /** 直接找某台设备的蓝牙寻物路由。[address] 是 `AA:BB:CC:DD:EE:FF` 形式；不合法或蓝牙寻物还没实现时返回 null。 */
    fun bleFinderDevice(address: String): String? {
        if (!ToolCatalog[ToolId.BLE_FINDER].implemented || !MAC_ADDRESS.matches(address)) return null
        return "tool/ble_finder/${address.replace(":", "").uppercase()}"
    }

    /** [gattDevice] 的反向：路由参数还原成带冒号的 MAC 地址。 */
    fun parseGattAddress(arg: String?): String? =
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
        ToolId.EXPOSURE -> EXPOSURE
        ToolId.FLICKER_DETECTOR -> FLICKER
        ToolId.FLASHLIGHT -> TORCH
        ToolId.COLOR_GENERATOR -> COLOR_GEN
        ToolId.STROBE -> STROBE
        ToolId.PITCH -> PITCH
        ToolId.OSCILLOSCOPE -> SCOPE
        ToolId.SPECTRUM -> SPECTRUM
        ToolId.ACOUSTIC_STOPWATCH -> ACOUSTIC_TIMER
        ToolId.REVERB_RT60 -> REVERB
        ToolId.TIMEGRAPHER -> TIMEGRAPHER
        ToolId.TONE_GENERATOR -> TONE_GEN
        ToolId.NOISE_GENERATOR -> NOISE_GEN
        ToolId.METRONOME -> METRONOME
        ToolId.G_METER -> G_METER
        ToolId.ATTITUDE -> ATTITUDE
        ToolId.VIBRATION_SPECTRUM -> VIBRATION
        ToolId.PEDOMETER -> PEDOMETER
        ToolId.RULER -> RULER
        ToolId.PROTRACTOR -> PROTRACTOR
        ToolId.HEIGHT_METER -> HEIGHT
        ToolId.AR_MEASURE -> AR_MEASURE
        ToolId.SONAR -> SONAR
        ToolId.WIFI_RTT -> WIFI_RTT
        ToolId.UWB_RANGING -> UWB
        ToolId.ALTITUDE_PRESSURE -> ALTITUDE
        ToolId.GPS -> GPS
        ToolId.SPEEDOMETER -> SPEEDOMETER
        ToolId.TRACK -> TRACK
        ToolId.SUN_MOON -> SUN_MOON
        ToolId.CELLULAR -> CELL_SIGNAL
        ToolId.WIFI_SIGNAL -> WIFI_SIGNAL
        ToolId.BLE_SCAN -> BLE_SCAN
        ToolId.GATT_BROWSER -> GATT
        ToolId.NFC -> NFC
        ToolId.IR_REMOTE -> IR_REMOTE
        ToolId.BATTERY -> BATTERY
        ToolId.USB -> USB
        ToolId.SENSOR_LIST -> SENSOR_LIST
        ToolId.BARCODE -> BARCODE
        ToolId.QR_TRANSFER -> QR_TRANSFER
        ToolId.BOUNCING_BALL -> BOUNCING_BALL
        ToolId.TAP_TEST -> TAP_TEST
        ToolId.ACOUSTIC_TACHOMETER -> ACOUSTIC_TACHOMETER
        ToolId.MAINS_FREQUENCY -> MAINS_FREQUENCY
        ToolId.DOPPLER -> DOPPLER
        ToolId.DTMF -> DTMF
        ToolId.HEARING_TEST -> HEARING_TEST
        ToolId.RADIO_CLOCK -> RADIO_CLOCK
        ToolId.FREE_FALL -> FREE_FALL
        ToolId.FRICTION -> FRICTION
        ToolId.ELEVATOR -> ELEVATOR
        ToolId.JUMP_ROPE -> JUMP_ROPE
        ToolId.INDOOR_TRACK -> INDOOR_TRACK
        ToolId.DICE -> DICE
        ToolId.PAIR_RANGING -> PAIR_RANGING
        ToolId.BLE_CS_RANGING -> BLE_CS_RANGING
        ToolId.SEXTANT -> SEXTANT
        ToolId.SAT_PASS -> SAT_PASS
        ToolId.VEHICLE_PERFORMANCE -> VEHICLE_PERFORMANCE
        ToolId.GNSS_TIME -> GNSS_TIME
        ToolId.NAV_MESSAGE -> NAV_MESSAGE
        ToolId.DUAL_FREQ -> DUAL_FREQ
        ToolId.CELL_LOG -> CELL_LOG
        ToolId.SIGNAL_MAP -> SIGNAL_MAP
        ToolId.BLE_FINDER -> BLE_FINDER
        ToolId.TRACKER_RADAR -> TRACKER_RADAR
        ToolId.BT_CLASSIC -> BT_CLASSIC
        ToolId.DRONE_ID -> DRONE_ID
        ToolId.BLE_BEACON -> BLE_BEACON
        ToolId.BLE_SENSOR -> BLE_SENSOR
        ToolId.BLUETOOTH_HID -> BLUETOOTH_HID
        ToolId.TAG_EMULATOR -> TAG_EMULATOR
        ToolId.READER_PROBE -> READER_PROBE
        ToolId.BANK_CARD -> BANK_CARD
        ToolId.PASSPORT -> PASSPORT
        ToolId.IR_LIBRARY -> IR_LIBRARY
        ToolId.IR_SHUTTER -> IR_SHUTTER
        ToolId.AUDIO_CHECK -> AUDIO_CHECK
        ToolId.INPUT_TEST -> INPUT_TEST
        ToolId.NOISE_RNG -> NOISE_RNG
    }

    fun parseCategory(arg: String?): Category? = Category.entries.firstOrNull { it.name == arg }

    /** 只认枚举里的数据源（v0.0.1 的写法）；任意传感器用 [parseSourceKey]。 */
    fun parseDataSource(arg: String?): DataSourceId? = parseSourceKey(arg)?.builtinId

    fun parseSourceKey(arg: String?): SourceKey? = SourceKey.decode(arg)
}
