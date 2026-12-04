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
    ToolId.SKY_VIEW to listOf("星空图", "卫星分布", "sky view", "satellite", "GPS", "GNSS"),
    ToolId.SPEEDOMETER to listOf("车速", "时速", "速度计", "speedometer", "GPS"),
    ToolId.ALTITUDE_PRESSURE to listOf("海拔高度", "气压趋势", "高度计", "altitude", "altimeter"),
    ToolId.SUN_MOON to listOf("日出", "日落", "月相", "sunrise", "sunset", "moon"),
    ToolId.TRACK to listOf("行走路线", "里程", "路径", "track", "trajectory", "GPS", "GPX"),
    ToolId.CELLULAR to listOf("手机信号", "移动网络", "基站", "cellular", "LTE", "5G"),
    ToolId.WIFI_SIGNAL to listOf("无线网络", "无线信号", "WiFi", "WLAN", "RSSI"),
    ToolId.BLE_SCAN to listOf("蓝牙设备", "低功耗蓝牙", "BLE scan", "bluetooth scan"),
    ToolId.GATT_BROWSER to listOf("蓝牙服务", "蓝牙特征", "GATT browser", "UUID"),
    ToolId.NFC to listOf("近场通信", "交通卡", "读卡", "NDEF", "NFC"),
    ToolId.IR_REMOTE to listOf("红外线", "遥控器", "infrared", "IR remote"),
    ToolId.BATTERY to listOf("电量", "充电速度", "功率", "charging", "battery monitor"),
    ToolId.USB to listOf("串口", "摄像头", "USB host", "UVC"),
    ToolId.SENSOR_LIST to listOf("传感器清单", "硬件列表", "sensor list", "sensors"),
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
