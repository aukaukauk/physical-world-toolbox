package dev.toolbox.core.search

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId

private val toolAliases = mapOf(
    ToolId.LIGHT_METER to listOf("照度", "亮度", "光照", "lux", "light meter"),
    ToolId.COLOR_PICKER to listOf("取色", "吸管", "颜色识别", "color picker", "RGB", "HEX"),
    ToolId.COLOR_TEMPERATURE to listOf("冷暖色", "白平衡", "色温计", "color temperature", "kelvin"),
    ToolId.EXPOSURE to listOf("光圈", "快门", "感光度", "exposure", "ISO", "EV"),
    ToolId.FLICKER_DETECTOR to listOf("灯光闪烁", "屏闪", "频闪测试", "flicker", "PWM"),
    ToolId.FLASHLIGHT to listOf("手电筒", "照明", "求救信号", "flashlight", "torch", "SOS"),
    ToolId.COLOR_GENERATOR to listOf("纯色屏", "色卡", "颜色发生器", "color generator"),
    ToolId.STROBE to listOf("频闪灯", "闪光灯", "strobe", "stroboscope"),
    ToolId.SOUND_LEVEL to listOf("分贝", "噪音", "音量", "声压级", "dB", "SPL", "noise"),
    ToolId.PITCH to listOf("音高", "调音器", "基频", "pitch", "tuner"),
    ToolId.OSCILLOSCOPE to listOf("音频波形", "声波", "oscilloscope", "waveform"),
    ToolId.SPECTRUM to listOf("频谱", "频率分析", "spectrum", "FFT"),
    ToolId.ACOUSTIC_STOPWATCH to listOf("声音计时", "拍手计时", "acoustic stopwatch"),
    ToolId.REVERB_RT60 to listOf("回响", "混响", "reverberation", "RT60"),
    ToolId.TIMEGRAPHER to listOf("机械表", "走时误差", "timegrapher", "watch timing"),
    ToolId.TONE_GENERATOR to listOf("信号发生器", "纯音", "正弦波", "tone generator", "sine"),
    ToolId.NOISE_GENERATOR to listOf("白噪声", "粉红噪声", "扫频", "white noise", "pink noise", "sweep"),
    ToolId.METRONOME to listOf("拍子", "节奏", "metronome", "BPM"),
    ToolId.G_METER to listOf("过载", "超重", "加速度表", "g force", "G meter"),
    ToolId.ATTITUDE to listOf("人工地平线", "姿态角", "俯仰", "attitude", "horizon"),
    ToolId.VIBRATION_SPECTRUM to listOf("振动", "震动", "转速表", "vibration", "RPM"),
    ToolId.PEDOMETER to listOf("步数", "计步器", "走路", "pedometer", "steps"),
    ToolId.RULER to listOf("尺子", "长度", "刻度尺", "ruler"),
    ToolId.PROTRACTOR to listOf("角度尺", "角尺", "protractor"),
    ToolId.LEVEL to listOf("倾角仪", "气泡水平仪", "水平尺", "level", "inclinometer"),
    ToolId.AR_MEASURE to listOf("实景测量", "面积", "AR ruler", "ARCore"),
    ToolId.HEIGHT_METER to listOf("高度", "测树高", "height meter", "hypsometer"),
    ToolId.SONAR to listOf("声纳", "回声测距", "sonar", "echo ranging"),
    ToolId.WIFI_RTT to listOf("无线测距", "往返时间", "WiFi RTT", "802.11mc"),
    ToolId.UWB_RANGING to listOf("超宽带", "近距离测距", "UWB ranging"),
    ToolId.COMPASS to listOf("方向", "罗盘", "北", "compass"),
    ToolId.GPS to listOf("定位", "坐标", "经纬度", "卫星", "GPS", "GNSS", "location"),
    ToolId.SKY_VIEW to listOf("星空图", "卫星分布", "sky view", "satellite", "GPS", "GNSS", "干扰", "欺骗", "jamming", "spoofing"),
    ToolId.SPEEDOMETER to listOf("车速", "时速", "速度计", "speedometer", "GPS"),
    ToolId.ALTITUDE_PRESSURE to listOf("海拔高度", "气压趋势", "高度计", "altitude", "altimeter"),
    ToolId.SUN_MOON to listOf("日出", "日落", "月相", "sunrise", "sunset", "moon"),
    ToolId.TRACK to listOf("行走路线", "里程", "路径", "track", "trajectory", "GPS", "GPX"),
    ToolId.CELLULAR to listOf("手机信号", "移动网络", "基站", "cellular", "LTE", "5G", "5G 图标", "NSA", "时间提前量", "timing advance"),
    ToolId.WIFI_SIGNAL to listOf("无线网络", "无线信号", "WiFi", "WLAN", "RSSI", "信道建议", "路由器型号", "OUI"),
    ToolId.BLE_SCAN to listOf(
        "蓝牙设备", "低功耗蓝牙", "BLE scan", "bluetooth scan",
        "广播翻译", "耳机电量", "AirPods", "Fast Pair", "Auracast", "LE Audio", "BTHome",
    ),
    ToolId.GATT_BROWSER to listOf("蓝牙服务", "蓝牙特征", "GATT browser", "UUID"),
    ToolId.NFC to listOf(
        "近场通信", "交通卡", "读卡", "NDEF", "NFC", "芯片体检", "原厂签名",
        // 交通卡页签认得的卡种。日本的互通卡只列最常用的几个名字；带连字符的另收一个不带的写法，输入时常省掉连字符
        "交通联合", "互联互通", "城市一卡通", "一卡通", "公交卡", "地铁卡",
        "深圳通", "武汉通", "岭南通", "羊城通", "八达通", "西瓜卡",
        "Suica", "PASMO", "ICOCA", "Octopus", "T-money", "tmoney", "Cashbee", "EZ-Link", "ezlink", "NETS FlashPay", "Opal",
    ),
    ToolId.IR_REMOTE to listOf("红外线", "遥控器", "infrared", "IR remote"),
    ToolId.BATTERY to listOf("电量", "充电速度", "功率", "charging", "battery monitor"),
    ToolId.USB to listOf("串口", "摄像头", "USB host", "UVC"),
    ToolId.SENSOR_LIST to listOf("传感器清单", "硬件列表", "sensor list", "sensors"),
    ToolId.BARCODE to listOf("二维码", "条形码", "一维码", "WiFi 二维码", "barcode", "QR code", "EAN", "Code128"),
    ToolId.QR_TRANSFER to listOf("传文件", "动态二维码", "面对面传", "离线传输", "QR transfer", "fountain code"),
    ToolId.BOUNCING_BALL to listOf("恢复系数", "反弹", "弹性", "bounce", "restitution", "COR"),
    ToolId.TAP_TEST to listOf("空鼓", "固有频率", "共振", "敲西瓜", "tap test", "knock"),
    ToolId.ACOUSTIC_TACHOMETER to listOf("风扇转速", "叶片", "转速计", "tachometer", "RPM"),
    ToolId.MAINS_FREQUENCY to listOf("市电", "工频", "交流电", "mains", "grid frequency", "ENF", "50Hz"),
    ToolId.DOPPLER to listOf("径向速度", "超声手势", "手势", "近超声", "Doppler", "ultrasound", "gesture"),
    ToolId.DTMF to listOf("拨号音", "双音多频", "电话按键", "DTMF", "dial tone", "keypad"),
    ToolId.HEARING_TEST to listOf("听力测试", "高频听力", "蚊子音", "耳朵", "hearing test", "mosquito tone"),
    ToolId.RADIO_CLOCK to listOf(
        "电波表", "授时", "对表", "校时", "BPC", "JJY", "WWVB", "DCF77", "MSF", "radio clock", "time signal",
    ),
    ToolId.FREE_FALL to listOf("失重", "落差", "掉落高度", "下落时间", "free fall", "drop height"),
    ToolId.FRICTION to listOf("静摩擦", "动摩擦", "斜面", "防滑", "friction", "incline"),
    ToolId.ELEVATOR to listOf("电梯", "升降机", "竖直速度", "elevator", "lift"),
    ToolId.JUMP_ROPE to listOf("跳绳", "连跳", "计数器", "jump rope", "skipping", "rope counter"),
    ToolId.INDOOR_TRACK to listOf("航位推算", "室内定位", "地下车库", "步行路线", "PDR", "dead reckoning", "indoor"),
    ToolId.DICE to listOf("色子", "掷骰子", "抛硬币", "随机数", "摇一摇", "dice", "coin flip", "random", "D20"),
    ToolId.PAIR_RANGING to listOf("两台手机", "声学测距", "相距多远", "BeepBeep", "acoustic ranging", "two phones"),
    ToolId.BLE_CS_RANGING to listOf("信道探测", "Channel Sounding", "CS ranging", "Bluetooth 6"),
    ToolId.SEXTANT to listOf("六分仪", "纬度", "北极星", "天文导航", "sextant", "latitude", "Polaris"),
    ToolId.SAT_PASS to listOf("国际空间站", "天宫", "卫星过境", "轨道根数", "ISS", "TLE", "satellite pass"),
    ToolId.VEHICLE_PERFORMANCE to listOf("零百加速", "百公里加速", "刹车距离", "横向加速度", "0-100", "braking distance", "lateral g"),
    ToolId.GNSS_TIME to listOf("对时", "校时", "标准时间", "闰秒", "UTC", "atomic clock", "time sync"),
    ToolId.NAV_MESSAGE to listOf("星历", "历书", "子帧", "navigation message", "ephemeris", "almanac"),
    ToolId.DUAL_FREQ to listOf("双频", "载波相位", "电离层", "TEC", "L5", "carrier phase", "dual frequency"),
    ToolId.CELL_LOG to listOf("小区收集", "基站足迹", "小区记录", "cell log", "cell tower", "eNB"),
    ToolId.SIGNAL_MAP to listOf("热力图", "户型图", "信号死角", "heatmap", "site survey", "WiFi heatmap"),
    ToolId.BLE_FINDER to listOf("找耳机", "找手环", "冷热寻物", "防丢器", "BLE finder", "hot cold"),
    ToolId.TRACKER_RADAR to listOf("防跟踪", "追踪器", "定位器", "AirTag", "SmartTag", "Find My", "tracker"),
    ToolId.BT_CLASSIC to listOf("设备类别", "蓝牙发现", "已配对设备", "Bluetooth Classic", "BR/EDR", "CoD", "SDP"),
    ToolId.DRONE_ID to listOf("运行识别", "遥控识别", "Remote ID", "RID", "Open Drone ID", "drone", "UAV"),
    ToolId.BLE_BEACON to listOf("蓝牙信标", "广播", "iBeacon", "Eddystone", "beacon", "BLE advertise"),
    ToolId.BLE_SENSOR to listOf("手机当传感器", "气压广播", "环境传感", "BTHome", "Home Assistant", "GATT server", "ESP32"),
    ToolId.BLUETOOTH_HID to listOf("蓝牙键盘", "蓝牙鼠标", "翻页笔", "遥控快门", "演示", "HID", "keyboard", "mouse", "presenter"),
    ToolId.TAG_EMULATOR to listOf("卡模拟", "手机当标签", "碰一碰", "HCE", "card emulation"),
    ToolId.READER_PROBE to listOf("观察模式", "轮询", "刷卡机", "observe mode", "POS"),
    ToolId.BANK_CARD to listOf("信用卡", "借记卡", "银联", "闪付", "bank card", "EMV", "Visa"),
    ToolId.PASSPORT to listOf("证件", "机读码", "passport", "MRZ", "ICAO"),
    ToolId.IR_LIBRARY to listOf("遥控器文件", "导入遥控器", "宏", "定时发送", "Flipper", "ir file", "macro"),
    ToolId.IR_SHUTTER to listOf("相机遥控", "快门线", "延时摄影", "intervalometer", "camera shutter", "timelapse"),
    ToolId.AUDIO_CHECK to listOf("扬声器频响", "麦克风信息", "近超声", "audio check", "frequency response", "ultrasound"),
    ToolId.INPUT_TEST to listOf("手柄测试", "键盘测试", "游戏手柄", "摇杆", "按键冲突", "gamepad", "controller", "joystick", "keyboard"),
    ToolId.NOISE_RNG to listOf("真随机数", "随机数发生器", "熵源", "抽签", "抓阄", "点名", "TRNG", "entropy", "random number", "random generator"),
)

private val sourceAliases = mapOf(
    DataSourceId.ACCELEROMETER to listOf("accelerometer"),
    DataSourceId.LINEAR_ACCELERATION to listOf("linear acceleration"),
    DataSourceId.GRAVITY to listOf("gravity"),
    DataSourceId.GYROSCOPE to listOf("gyroscope", "gyro"),
    DataSourceId.ROTATION_VECTOR to listOf("rotation vector"),
    DataSourceId.MAGNETIC_FIELD to listOf("magnetometer", "magnetic field"),
    DataSourceId.LIGHT to listOf("照度", "lux", "ambient light", "light sensor"),
    DataSourceId.PRESSURE to listOf("barometer", "pressure"),
    DataSourceId.PROXIMITY to listOf("proximity"),
    DataSourceId.MICROPHONE to listOf("microphone", "mic"),
    DataSourceId.GNSS to listOf("GNSS", "GPS", "satellite positioning"),
    DataSourceId.STEP_COUNTER to listOf("step counter"),
    DataSourceId.GNSS_MEASUREMENTS to listOf("伪距", "GNSS measurements", "raw GNSS", "GPS", "RINEX"),
    DataSourceId.CELLULAR to listOf("cellular", "cell info"),
    DataSourceId.WIFI to listOf("WiFi", "WLAN"),
    DataSourceId.BLUETOOTH to listOf("bluetooth", "BLE"),
    DataSourceId.BATTERY to listOf("battery"),
    DataSourceId.VENDOR_SENSORS to listOf("vendor sensors"),
)

/** 按目录顺序构建所有工具与数据源条目，文字由调用方按当前语言提供。 */
fun catalogSearchEntries(strings: (Int) -> String): List<SearchEntry> = buildList {
    for (tool in ToolCatalog.all) {
        val subtitle = listOf(strings(tool.blurb), strings(tool.category.title)).filter(String::isNotBlank)
        add(SearchEntry("tool:${tool.id.name}", strings(tool.name), subtitle.joinToString(" · "), toolAliases.getValue(tool.id)))
    }
    for (source in DataSourceId.entries) {
        add(SearchEntry("source:${source.name}", strings(source.title), strings(source.category.title), sourceAliases.getValue(source)))
    }
}

/** dB 是声级计的常用单位；明确输入该单位时，在「速度表」等首字母偶然包含 db 的结果之前显示。 */
internal fun SearchEntry.matchesSoundLevelUnit(query: String): Boolean =
    query == "db" && id == "tool:${ToolId.SOUND_LEVEL.name}" && keywords.any { it.equals("dB", ignoreCase = true) }
