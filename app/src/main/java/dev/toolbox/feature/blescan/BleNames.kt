package dev.toolbox.feature.blescan

import dev.toolbox.core.source.bluetooth.bleShortUuid

/*
 * 广播里几种编号对应的名称（Bluetooth Assigned Numbers 里常见的一小部分）：厂商数据的公司编号、
 * 16 位服务 UUID、外观类别。认不出的界面上只写编号。名称是专有名词或标准术语，放在代码里当查表数据。
 */
object BleNames {

    /** 公司编号 → 名称：手机、耳机、手环、常见蓝牙芯片厂。 */
    private val companies: Map<Int, String> = mapOf(
        0x0006 to "Microsoft",
        0x000A to "Qualcomm",
        0x000D to "Texas Instruments",
        0x000F to "Broadcom",
        0x001D to "Qualcomm",
        0x0030 to "STMicroelectronics",
        0x0046 to "MediaTek",
        0x004C to "Apple",
        0x0057 to "Harman",
        0x0059 to "Nordic Semiconductor",
        0x005D to "Realtek",
        0x0065 to "HP",
        0x006B to "Polar",
        0x0075 to "Samsung",
        0x0087 to "Garmin",
        0x009E to "Bose",
        0x00C4 to "LG",
        0x00E0 to "Google",
        0x012D to "Sony",
        0x0131 to "Cypress",
        0x0157 to "华米",
        0x0171 to "Amazon",
        0x01AB to "Meta",
        0x01DA to "Logitech",
        0x027D to "华为",
        0x02E5 to "乐鑫",
        0x038F to "小米",
        0x0499 to "Ruuvi",
        0x05A7 to "Sonos",
        0x072F to "一加",
        0x079A to "OPPO",
    )

    /** 16 位服务 UUID → 名称：标准 GATT 服务和几个厂商注册的服务。 */
    private val services: Map<Int, String> = mapOf(
        0x1800 to "通用访问",
        0x1801 to "通用属性",
        0x1802 to "即时提醒",
        0x1803 to "链路丢失",
        0x1804 to "发射功率",
        0x1805 to "当前时间",
        0x1808 to "血糖",
        0x1809 to "体温计",
        0x180A to "设备信息",
        0x180D to "心率",
        0x180F to "电池",
        0x1810 to "血压",
        0x1812 to "人机输入设备（HID）",
        0x1814 to "跑步速度和步频",
        0x1816 to "骑行速度和踏频",
        0x1818 to "骑行功率",
        0x1819 to "位置和导航",
        0x181A to "环境传感",
        0x181B to "身体成分",
        0x181C to "用户数据",
        0x181D to "体重秤",
        0x1822 to "脉搏血氧",
        0x1826 to "健身器材",
        0x1827 to "Mesh 配网",
        0x1828 to "Mesh 代理",
        0xFD5A to "Samsung",
        0xFD6F to "暴露通知",
        0xFE2C to "Google 快速配对",
        0xFE59 to "Nordic 固件升级",
        0xFE95 to "小米",
        0xFE9A to "Estimote",
        0xFEAA to "Eddystone",
        0xFEED to "Tile",
    )

    /** 外观类别（外观编号的高 10 位）→ 名称。 */
    private val appearances: Map<Int, String> = mapOf(
        0x001 to "手机",
        0x002 to "电脑",
        0x003 to "手表",
        0x004 to "时钟",
        0x005 to "显示器",
        0x006 to "遥控器",
        0x007 to "眼镜",
        0x008 to "标签",
        0x009 to "钥匙扣",
        0x00A to "媒体播放器",
        0x00B to "条码扫描器",
        0x00C to "体温计",
        0x00D to "心率传感器",
        0x00E to "血压计",
        0x00F to "输入设备",
        0x010 to "血糖仪",
        0x011 to "跑步传感器",
        0x012 to "骑行传感器",
        0x021 to "音箱",
        0x025 to "耳机",
        0x031 to "血氧仪",
        0x032 to "体重秤",
        0x051 to "户外运动设备",
    )

    /** 输入设备的子类（外观编号的低 6 位）。 */
    private val hidKinds: Map<Int, String> = mapOf(
        0x01 to "键盘",
        0x02 to "鼠标",
        0x03 to "摇杆",
        0x04 to "游戏手柄",
    )

    fun company(id: Int): String? = companies[id]

    /** 服务名称；不是 16 位短 UUID 或者不认识时为 null。 */
    fun service(uuid: String): String? {
        val short = bleShortUuid(uuid) ?: return null
        if (short > 0xFFFF) return null
        return services[short.toInt()]
    }

    /** 外观名称：输入设备细分到键盘、鼠标等，其余只按类别；不认识时为 null。 */
    fun appearance(value: Int): String? {
        val category = (value shr 6) and 0x3FF
        if (category == 0x00F) hidKinds[value and 0x3F]?.let { return it }
        return appearances[category]
    }
}

/** 公司编号的写法：「0x004C」。 */
fun companyIdText(id: Int): String = "0x%04X".format(id and 0xFFFF)

/** UUID 的写法：基础 UUID 上的短 UUID 写成「0x180F」（32 位的写 8 位），其余写完整的大写形式。 */
fun uuidText(uuid: String): String {
    val short = bleShortUuid(uuid) ?: return uuid.uppercase()
    return if (short <= 0xFFFF) "0x%04X".format(short) else "0x%08X".format(short)
}
