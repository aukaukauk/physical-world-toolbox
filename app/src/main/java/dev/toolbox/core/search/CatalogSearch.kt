package dev.toolbox.core.search

import dev.toolbox.core.AppLanguage
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId

/** 每个工具的搜索别名。用穷尽 `when` 让编译器保证新增工具不会漏配别名。 */
private fun toolAliases(id: ToolId): List<String> = when (id) {
    ToolId.LIGHT_METER -> listOf("照度", "亮度", "光照", "lux", "light meter", "EV")
    ToolId.COLOR_PICKER -> listOf("取色", "取色仪", "吸管", "颜色识别", "贴屏取色", "测色", "color picker", "colorimeter", "RGB", "HEX")
    ToolId.COLOR_TEMPERATURE -> listOf("冷暖色", "白平衡", "CCT", "color temperature", "kelvin")
    ToolId.FLASH -> listOf("爆闪", "闪光灯", "求救信号", "转速", "flash", "strobe", "stroboscope", "morse", "SOS")
    ToolId.COLOR_GENERATOR -> listOf("纯色屏", "色卡", "颜色发生器", "color generator")
    ToolId.SOUND_LEVEL -> listOf("分贝", "噪音", "音量", "声压级", "dB", "SPL", "noise", "sound level meter")
    ToolId.PITCH -> listOf("调音器", "音名", "基频", "嗓音", "声线", "说话音高", "音域", "pitch", "tuner", "voice", "F0")
    ToolId.OSCILLOSCOPE -> listOf("音频波形", "声波", "oscilloscope", "waveform")
    ToolId.SPECTRUM -> listOf("频谱", "频率分析", "spectrum", "FFT", "spectrum analyzer")
    ToolId.ACOUSTIC_STOPWATCH -> listOf("声音计时", "拍手计时", "acoustic stopwatch")
    ToolId.SOUND_GENERATOR -> listOf(
        "信号发生器", "纯音", "单音", "正弦波", "扫频", "白噪声", "粉红噪声",
        "tone generator", "sound generator", "sine", "sweep", "white noise", "pink noise",
    )
    ToolId.METRONOME -> listOf("拍子", "节奏", "metronome", "BPM")
    ToolId.G_METER -> listOf("过载", "超重", "加速度表", "g force", "G meter")
    ToolId.ATTITUDE -> listOf("人工地平线", "姿态角", "俯仰", "attitude", "horizon")
    ToolId.VIBRATION_SPECTRUM -> listOf("振动", "震动", "转速表", "vibration", "RPM")
    ToolId.PEDOMETER -> listOf("步数", "计步器", "走路", "pedometer", "steps")
    ToolId.RULER -> listOf("尺子", "长度", "刻度尺", "ruler")
    ToolId.LEVEL -> listOf("倾角仪", "气泡水平仪", "水平尺", "level", "inclinometer")
    ToolId.GYRO_ANGLE -> listOf("量角器", "夹角", "陀螺仪量角", "gyro protractor", "angle")
    ToolId.WIFI_RTT -> listOf("无线测距", "测距", "往返时间", "WiFi RTT", "802.11mc")
    ToolId.COMPASS -> listOf("方向", "罗盘", "北", "compass")
    ToolId.GPS -> listOf("定位", "坐标", "经纬度", "卫星", "GPS", "GNSS", "location")
    ToolId.SKY_VIEW -> listOf("星空图", "卫星分布", "sky view", "satellite", "GPS", "GNSS", "干扰", "欺骗", "jamming", "spoofing")
    ToolId.SPEEDOMETER -> listOf("车速", "时速", "速度计", "speedometer", "GPS")
    ToolId.ALTITUDE_PRESSURE -> listOf("海拔高度", "气压趋势", "高度计", "altitude", "altimeter")
    ToolId.CELLULAR -> listOf("手机信号", "移动网络", "基站", "cellular", "LTE", "5G", "NSA")
    ToolId.WIFI_SIGNAL -> listOf("无线网络", "无线信号", "WiFi", "WLAN", "RSSI", "信道建议", "路由器型号", "OUI")
    ToolId.BLE_SCAN -> listOf(
        "蓝牙设备", "低功耗蓝牙", "BLE scan", "bluetooth scan",
        "经典蓝牙", "蓝牙发现", "已配对设备", "蓝牙配对", "Bluetooth Classic", "BR/EDR", "CoD", "SDP",
        "广播翻译", "耳机电量", "AirPods", "Fast Pair", "Auracast", "LE Audio", "BTHome",
        "跟踪器", "AirTag", "SmartTag", "Find My", "tracker",
        "连接蓝牙设备", "GATT", "模拟蓝牙设备", "BLE peripheral", "nRF Connect",
    )
    ToolId.NFC -> listOf(
        "近场通信", "交通卡", "读卡", "NDEF", "NFC", "芯片体检", "原厂签名",
        // 认得的交通卡。日本的互通卡只列最常用的几个名字；带连字符的另收一个不带的写法，输入时常省掉连字符
        "交通联合", "互联互通", "城市一卡通", "一卡通", "公交卡", "地铁卡",
        "深圳通", "武汉通", "岭南通", "羊城通", "八达通", "西瓜卡",
        "Suica", "PASMO", "ICOCA", "Octopus", "T-money", "tmoney", "Cashbee", "EZ-Link", "ezlink", "NETS FlashPay", "Opal",
        "标签模拟", "卡模拟", "手机当标签", "碰一碰", "HCE", "card emulation",
        "银行卡", "信用卡", "借记卡", "银联", "闪付", "bank card", "EMV", "Visa",
    )
    ToolId.IR_REMOTE -> listOf(
        "红外线", "遥控器", "码库", "遥控器文件", "导入遥控器", "自定义码", "红外码",
        "infrared", "IR remote", "Flipper", "Pronto", "ir file", "IRDB",
    )
    ToolId.BATTERY -> listOf("电量", "充电速度", "功率", "charging", "battery monitor")
    ToolId.USB -> listOf("串口", "摄像头", "USB host", "UVC")
    ToolId.BARCODE -> listOf("二维码", "条形码", "一维码", "WiFi 二维码", "barcode", "QR code", "EAN", "Code128")
    ToolId.LIGHT_CODE -> listOf("传文件", "彩点码", "面对面传", "离线传输", "喷泉码", "light code", "fountain code")
    ToolId.LASER_DISTANCE -> listOf("测距仪", "红外测距", "飞行时间", "TOF", "ToF sensor", "laser distance", "rangefinder")
    ToolId.TEXT_BOARD -> listOf("打字", "说话", "聋哑", "大字", "text board", "big text")
    ToolId.HEARING_TEST -> listOf("听力测试", "高频听力", "蚊子音", "耳朵", "hearing test", "mosquito tone")
    ToolId.RADIO_CLOCK -> listOf(
        "电波表", "授时", "对表", "校时", "BPC", "JJY", "WWVB", "DCF77", "MSF", "radio clock", "time signal",
    )
    ToolId.DICE -> listOf("色子", "掷骰子", "随机数", "摇一摇", "dice", "random", "D20")
    ToolId.SEXTANT -> listOf("六分仪", "纬度", "北极星", "天文导航", "sextant", "latitude", "Polaris")
    ToolId.GNSS_TIME -> listOf("对时", "校时", "标准时间", "闰秒", "UTC", "atomic clock", "time sync")
    ToolId.DUAL_FREQ -> listOf("双频", "载波相位", "电离层", "TEC", "L5", "carrier phase", "dual frequency")
    ToolId.BLE_FINDER -> listOf("找耳机", "找手环", "冷热寻物", "防丢器", "BLE finder", "bluetooth finder", "hot cold")
    ToolId.BLUETOOTH_HID -> listOf("蓝牙键盘", "蓝牙鼠标", "翻页笔", "遥控快门", "演示", "HID", "keyboard", "mouse", "presenter", "bluetooth remote")
    ToolId.READER_PROBE -> listOf("观察模式", "轮询", "刷卡机", "observe mode", "POS")
    ToolId.IR_SHUTTER -> listOf("相机遥控", "快门线", "延时摄影", "intervalometer", "camera shutter", "timelapse")
    ToolId.INPUT_TEST -> listOf("手柄测试", "键盘测试", "游戏手柄", "摇杆", "按键冲突", "gamepad", "controller", "joystick", "keyboard")
    ToolId.NOISE_RNG -> listOf("真随机数", "随机数发生器", "熵源", "密码", "密钥", "抛硬币", "TRNG", "password", "entropy", "random number", "random generator")
    ToolId.HARDWARE_CHECK -> listOf(
        "体检", "硬件检测", "自检", "本机不支持", "隐藏的工具", "hardware check", "self test", "compatibility",
        "声学", "扬声器频响", "麦克风信息", "近超声", "audio check", "frequency response", "ultrasound",
    )
}

/** 英文界面另加的别名：上面那张表里只有中文说法的，补上英文的。中文界面不用，免得改变中文搜索的结果。 */
private fun englishToolAliases(id: ToolId): List<String> = when (id) {
    ToolId.LIGHT_METER -> listOf("illuminance", "brightness", "exposure")
    ToolId.COLOR_PICKER -> listOf("eyedropper", "colour picker", "color identifier")
    ToolId.COLOR_TEMPERATURE -> listOf("white balance", "warm", "cool", "colour temperature")
    ToolId.FLASH -> listOf("flashlight", "torch", "blink", "tachometer")
    ToolId.COLOR_GENERATOR -> listOf("solid color", "swatch", "colour generator", "screen test")
    ToolId.SOUND_LEVEL -> listOf("decibel", "loudness", "volume", "noise meter")
    ToolId.PITCH -> listOf("musical note", "singing", "vocal range")
    ToolId.OSCILLOSCOPE -> listOf("sound wave")
    ToolId.SPECTRUM -> listOf("frequency analyzer")
    ToolId.ACOUSTIC_STOPWATCH -> listOf("clap", "timer")
    ToolId.SOUND_GENERATOR -> listOf("signal generator", "frequency generator")
    ToolId.METRONOME -> listOf("tempo", "beat", "rhythm")
    ToolId.G_METER -> listOf("acceleration", "overload")
    ToolId.ATTITUDE -> listOf("artificial horizon", "pitch and roll")
    ToolId.VIBRATION_SPECTRUM -> listOf("tachometer", "seismometer")
    ToolId.PEDOMETER -> listOf("walking", "step counter")
    ToolId.RULER -> listOf("tape measure", "centimeter", "inch")
    ToolId.LEVEL -> listOf("spirit level", "bubble level", "clinometer", "tilt", "slope")
    ToolId.GYRO_ANGLE -> listOf("protractor", "degrees", "gyroscope")
    ToolId.WIFI_RTT -> listOf("round-trip time", "distance")
    ToolId.COMPASS -> listOf("direction", "north", "heading", "azimuth")
    ToolId.GPS -> listOf("coordinates", "longitude", "position", "satellites")
    ToolId.SKY_VIEW -> listOf("satellites", "constellation")
    ToolId.SPEEDOMETER -> listOf("velocity", "km/h", "mph")
    ToolId.ALTITUDE_PRESSURE -> listOf("barometer", "elevation", "height", "weather")
    ToolId.CELLULAR -> listOf("phone signal", "mobile network", "base station", "cell tower")
    ToolId.WIFI_SIGNAL -> listOf("wireless network", "router", "channel")
    ToolId.BLE_SCAN -> listOf("paired devices", "headphone battery", "earbuds", "advertising")
    ToolId.NFC -> listOf("contactless", "transit card", "credit card", "tag emulation", "card reader")
    ToolId.IR_REMOTE -> listOf("remote control", "TV remote", "IR blaster")
    ToolId.BATTERY -> listOf("charge", "watt", "wattage", "voltage", "current")
    ToolId.USB -> listOf("webcam", "serial port", "OTG")
    ToolId.BARCODE -> listOf("QR generator")
    ToolId.LIGHT_CODE -> listOf("file transfer", "send file", "offline transfer")
    ToolId.LASER_DISTANCE -> listOf("tape measure", "time of flight")
    ToolId.TEXT_BOARD -> listOf("speech", "deaf", "large text", "sign")
    ToolId.HEARING_TEST -> listOf("ears", "high frequency")
    ToolId.RADIO_CLOCK -> listOf("atomic watch", "radio-controlled watch")
    ToolId.DICE -> listOf("roll", "shake")
    ToolId.SEXTANT -> listOf("star", "celestial navigation")
    ToolId.GNSS_TIME -> listOf("standard time", "leap second")
    ToolId.DUAL_FREQ -> listOf("ionosphere")
    ToolId.BLE_FINDER -> listOf("lost earbuds", "find headphones", "tracker")
    ToolId.BLUETOOTH_HID -> listOf("touchpad", "slides", "clicker")
    ToolId.READER_PROBE -> listOf("polling", "payment terminal")
    ToolId.IR_SHUTTER -> listOf("camera remote", "time-lapse")
    ToolId.INPUT_TEST -> listOf("ghosting", "key test")
    ToolId.NOISE_RNG -> listOf("coin flip", "key", "noise")
    ToolId.HARDWARE_CHECK -> listOf("self-test", "diagnostics", "hidden tools", "speaker", "microphone", "near-ultrasound")
}

/** 整个分类的别名，加在这一类每个工具的别名后面：搜「杂项」「其他」能把「综合」这一类都找出来。 */
private val categoryAliases = mapOf(
    Category.OTHER to listOf("杂项", "其他"),
)

/** 每个内置数据源的搜索别名。用穷尽 `when` 让编译器保证新增数据源不会漏配别名。 */
private fun sourceAliases(id: DataSourceId): List<String> = when (id) {
    DataSourceId.ACCELEROMETER -> listOf("accelerometer")
    DataSourceId.LINEAR_ACCELERATION -> listOf("linear acceleration")
    DataSourceId.GRAVITY -> listOf("gravity")
    DataSourceId.GYROSCOPE -> listOf("gyroscope", "gyro")
    DataSourceId.ROTATION_VECTOR -> listOf("rotation vector")
    DataSourceId.MAGNETIC_FIELD -> listOf("magnetometer", "magnetic field")
    DataSourceId.LIGHT -> listOf("光线传感器", "lux", "ambient light", "light sensor")
    DataSourceId.PRESSURE -> listOf("barometer", "pressure")
    DataSourceId.PROXIMITY -> listOf("proximity")
    DataSourceId.MICROPHONE -> listOf("microphone", "mic")
    DataSourceId.GNSS -> emptyList()
    DataSourceId.STEP_COUNTER -> listOf("step counter")
    DataSourceId.GNSS_MEASUREMENTS -> listOf("伪距", "GNSS measurements", "raw GNSS", "GPS", "RINEX")
    DataSourceId.CELLULAR -> listOf("cellular", "cell info")
    DataSourceId.WIFI -> listOf("WiFi", "WLAN")
    DataSourceId.BLUETOOTH -> listOf("bluetooth", "BLE")
    DataSourceId.BATTERY -> listOf("battery")
    DataSourceId.VENDOR_SENSORS -> listOf("vendor sensors")
}

/** 按目录顺序构建所有工具与数据源条目，文字由调用方按当前语言提供。 */
fun catalogSearchEntries(strings: (Int) -> String): List<SearchEntry> = buildList {
    for (tool in ToolCatalog.all) {
        val subtitle = listOf(strings(tool.blurb), strings(tool.category.title)).filter(String::isNotBlank)
        val keywords = toolAliases(tool.id) + categoryAliases[tool.category].orEmpty() +
            if (AppLanguage.english) englishToolAliases(tool.id) else emptyList()
        add(SearchEntry("tool:${tool.id.name}", strings(tool.name), subtitle.joinToString(" · "), keywords))
    }
    // 卫星定位没有自己的数据源页，搜「定位」「GPS」去工具
    for (source in DataSourceId.entries - DataSourceId.GNSS) {
        add(SearchEntry("source:${source.name}", strings(source.title), strings(source.category.title), sourceAliases(source)))
    }
}

/** dB 是声级计的常用单位；明确输入该单位时，在「速度表」等首字母偶然包含 db 的结果之前显示。 */
internal fun SearchEntry.matchesSoundLevelUnit(query: String): Boolean =
    query == "db" && id == "tool:${ToolId.SOUND_LEVEL.name}" && keywords.any { it.equals("dB", ignoreCase = true) }
