package dev.toolbox.feature.blescan

import dev.toolbox.core.source.bluetooth.bleShortUuid

/*
 * 广播里几种编号对应的名称（Bluetooth Assigned Numbers 里常见的一小部分）：厂商数据的公司编号、
 * 16 位服务 UUID、外观类别。认不出的界面上只写编号。名称是专有名词或标准术语，放在代码里当查表数据。
 */
object BleNames {

    /** 公司编号 → 名称：手机、耳机、手环、家电、汽车、常见蓝牙芯片厂。 */
    private val companies: Map<Int, String> = mapOf(
        0x0001 to "Nokia",
        0x0002 to "Intel",
        0x0006 to "Microsoft",
        0x0008 to "Motorola",
        0x000A to "Qualcomm",
        0x000D to "Texas Instruments",
        0x000F to "Broadcom",
        0x001D to "Qualcomm",
        0x0030 to "STMicroelectronics",
        0x003A to "Panasonic",
        0x0040 to "Epson",
        0x0046 to "MediaTek",
        0x004C to "Apple",
        0x0055 to "Plantronics",
        0x0057 to "Harman",
        0x0059 to "Nordic Semiconductor",
        0x005D to "Realtek",
        0x0065 to "HP",
        0x0067 to "GN Hearing",
        0x006B to "Polar",
        0x0075 to "Samsung",
        0x0087 to "Garmin",
        0x0089 to "GN Hearing",
        0x0094 to "达发",
        0x009E to "Bose",
        0x009F to "Suunto",
        0x00C4 to "LG",
        0x00CC to "Beats",
        0x00E0 to "Google",
        0x0103 to "Bang & Olufsen",
        0x0111 to "SteelSeries",
        0x011C to "百度",
        0x011F to "Volkswagen",
        0x012D to "Sony",
        0x0131 to "Cypress",
        0x013A to "腾讯",
        0x0157 to "华米",
        0x0164 to "Yeelight",
        0x0171 to "Amazon",
        0x0178 to "Casio",
        0x017C to "Mercedes-Benz",
        0x01A9 to "Canon",
        0x01AB to "Meta",
        0x01DA to "Logitech",
        0x01DD to "Philips",
        0x01FC to "Wahoo",
        0x020E to "Omron",
        0x0211 to "泰凌微",
        0x022B to "Tesla",
        0x027D to "华为",
        0x02B0 to "恒玄",
        0x02B2 to "Oura",
        0x02C5 to "联想",
        0x02D5 to "Omron",
        0x02E5 to "乐鑫",
        0x02F2 to "GoPro",
        0x02FF to "Silicon Labs",
        0x0304 to "Oura",
        0x0381 to "Sharp",
        0x038F to "小米",
        0x0397 to "LEGO",
        0x0399 to "Nikon",
        0x03AB to "魅族",
        0x03E0 to "炬芯",
        0x03FF to "Withings",
        0x041E to "Dell",
        0x0494 to "Sennheiser",
        0x0499 to "Ruuvi",
        0x04AD to "Shure",
        0x04F7 to "汇顶",
        0x0553 to "Nintendo",
        0x055D to "Valve",
        0x05A7 to "Sonos",
        0x05D6 to "杰理",
        0x060F to "Signify",
        0x0618 to "Audio-Technica",
        0x065A to "Marshall",
        0x067C to "Tile",
        0x068E to "Razer",
        0x06A8 to "美的",
        0x072F to "一加",
        0x0755 to "Brother",
        0x0781 to "青萍",
        0x079A to "OPPO",
        0x07A2 to "Roku",
        0x07C9 to "Skullcandy",
        0x07D0 to "涂鸦",
        0x07E0 to "漫步者",
        0x0826 to "Hyundai",
        0x0837 to "vivo",
        0x08A4 to "realme",
        0x08AA to "大疆",
        0x0929 to "海尔",
        0x0958 to "中兴",
        0x0969 to "SwitchBot",
        0x0977 to "Toyota",
        0x09C6 to "荣耀",
        0x0A12 to "Dyson",
        0x0B27 to "绿米",
        0x0B48 to "蔚来",
        0x0BC6 to "TCL",
        0x0C34 to "比亚迪",
        0x0CC2 to "安克",
        0x0CCB to "Nothing",
        0x0D23 to "格力",
        0x0E25 to "海康威视",
        0x0E41 to "ASUS",
        0x0EC5 to "阿里巴巴",
        0x0F1F to "九号",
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
        0x181F to "连续血糖",
        0x1822 to "脉搏血氧",
        0x1826 to "健身器材",
        0x1827 to "Mesh 配网",
        0x1828 to "Mesh 代理",
        0x1844 to "音量控制",
        0x184E to "音频流",
        0x184F to "广播音频扫描",
        0x1850 to "音频能力",
        0x1852 to "广播音频",
        0x1853 to "通用音频",
        0x1854 to "助听器",
        0x1855 to "电话和媒体音频",
        0x1856 to "公开广播",
        0xFD6F to "暴露通知",
        0xFE2C to "Google 快速配对",
        0xFE59 to "Nordic 固件升级",
        0xFEAA to "Eddystone",
        0xFEE7 to "微信",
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
        0x013 to "控制器",
        0x014 to "网络设备",
        0x015 to "传感器",
        0x016 to "灯具",
        0x017 to "风扇",
        0x018 to "暖通设备",
        0x019 to "空调",
        0x01A to "加湿器",
        0x01B to "取暖器",
        0x01C to "门禁",
        0x01D to "电动装置",
        0x01E to "电源",
        0x01F to "光源",
        0x020 to "窗帘",
        0x021 to "音箱",
        0x022 to "麦克风",
        0x023 to "车辆",
        0x024 to "家电",
        0x025 to "耳机",
        0x026 to "飞行器",
        0x027 to "影音设备",
        0x028 to "显示设备",
        0x029 to "助听器",
        0x02A to "游戏设备",
        0x02B to "标牌",
        0x031 to "血氧仪",
        0x032 to "体重秤",
        0x033 to "助行设备",
        0x034 to "连续血糖仪",
        0x035 to "胰岛素泵",
        0x051 to "户外运动设备",
    )

    /** 分给各家公司的 16 位服务 UUID → 公司名。没有厂商数据的设备常常只带一个这样的编号。 */
    private val members: Map<Int, String> = buildMap {
        fun maker(name: String, vararg ids: Int) = ids.forEach { put(it, name) }
        maker("Apple", 0xFC18, 0xFC94, 0xFCA0, 0xFCB2, 0xFD43, 0xFD44, 0xFE13, 0xFE25, 0xFE8A, 0xFE8B)
        maker("Apple", 0xFEC7, 0xFEC8, 0xFEC9, 0xFECA, 0xFECB, 0xFECC, 0xFECD, 0xFECE, 0xFECF, 0xFED0)
        maker("Apple", 0xFED1, 0xFED2, 0xFED3, 0xFED4)
        maker("Google", 0xFC29, 0xFC3E, 0xFC56, 0xFC73, 0xFCB1, 0xFCF1, 0xFD36, 0xFD62, 0xFD63, 0xFD87)
        maker("Google", 0xFD8C, 0xFD96, 0xFDE2, 0xFDF0, 0xFE19, 0xFE26, 0xFE27, 0xFE50, 0xFE55, 0xFE56)
        maker("Google", 0xFE9F, 0xFEA0, 0xFEAF, 0xFEB0, 0xFED8, 0xFEF3, 0xFEF4)
        maker("Microsoft", 0xFE08, 0xFEB2)
        maker("Samsung", 0xFC91, 0xFD1D, 0xFD4B, 0xFD59, 0xFD5A, 0xFD69, 0xFD6C, 0xFD7E, 0xFDDB)
        maker("小米", 0xFC46, 0xFC66, 0xFC75, 0xFCC0, 0xFD2D, 0xFDAA, 0xFDAB, 0xFE95)
        maker("华为", 0xFD21, 0xFD22, 0xFD9A, 0xFD9B, 0xFD9C, 0xFDD0, 0xFDD1, 0xFDEE, 0xFE35, 0xFE36)
        maker("华为", 0xFE86)
        maker("OPPO", 0xFD70)
        maker("荣耀", 0xFCF7, 0xFCF8)
        maker("Amazon", 0xFCDC, 0xFD41, 0xFE00, 0xFE03, 0xFE15)
        maker("Sony", 0xFCE1, 0xFD2A, 0xFD82)
        maker("Bose", 0xFC8F, 0xFDD2, 0xFE21, 0xFEBE)
        maker("Tile", 0xFD84, 0xFEEC, 0xFEED)
        maker("涂鸦", 0xFD50)
        maker("阿里巴巴", 0xFE3C)
        maker("腾讯", 0xFEBA)
        maker("百度", 0xFDC2, 0xFDC3)
        maker("Signify", 0xFD8A, 0xFE0F, 0xFE4B)
        maker("Meta", 0xFD5F, 0xFEB7, 0xFEB8)
        maker("Logitech", 0xFD72, 0xFE61)
        maker("Garmin", 0xFE1F)
        maker("Sonos", 0xFC6A, 0xFC6B, 0xFE07)
        maker("LG", 0xFC52, 0xFC79, 0xFD31, 0xFEB9)
        maker("美的", 0xFD24, 0xFD25)
        maker("海尔", 0xFD54)
        maker("绿米", 0xFCB9)
        maker("SwitchBot", 0xFD3D)
        maker("GoPro", 0xFEA5, 0xFEA6)
        maker("Tesla", 0xFE96, 0xFE97)
        maker("Intel", 0xFC89, 0xFC8A, 0xFE66, 0xFEF0)
        maker("HP", 0xFC4C, 0xFCA4, 0xFCC3, 0xFDB4, 0xFDF7, 0xFE77, 0xFE78)
        maker("联想", 0xFC9D)
        maker("Dell", 0xFC9E)
        maker("Yeelight", 0xFE87)
        maker("Withings", 0xFD77, 0xFD78, 0xFD79, 0xFD7A)
        maker("Oura", 0xFDB0, 0xFDB1)
        maker("华米", 0xFEE0, 0xFEE1)
        maker("Harman", 0xFC39, 0xFC69, 0xFC7E, 0xFDDF)
        maker("Jabra", 0xFEFF)
        maker("GN Hearing", 0xFD20, 0xFD71, 0xFEFE)
        maker("Sennheiser", 0xFDCE)
        maker("Bang & Olufsen", 0xFE46, 0xFE89)
        maker("Motorola", 0xFC7C)
        maker("BMW", 0xFD93)
        maker("LEGO", 0xFC96, 0xFD02)
        maker("Razer", 0xFD65)
        maker("Shure", 0xFD04)
        maker("Marshall", 0xFCCD)
        maker("Estimote", 0xFE9A)
    }

    /** 提供这项服务的一般是什么设备。排在前面的优先：体重秤也会带电池、心率。 */
    private val serviceKinds: List<Pair<Int, String>> = listOf(
        0x1812 to "输入设备",
        0x1854 to "助听器",
        0x184E to "音频设备",
        0x1850 to "音频设备",
        0x1853 to "音频设备",
        0x181D to "体重秤",
        0x181B to "体脂秤",
        0x1810 to "血压计",
        0x1809 to "体温计",
        0x1808 to "血糖仪",
        0x181F to "连续血糖仪",
        0x1822 to "血氧仪",
        0x1826 to "健身器材",
        0x1816 to "骑行传感器",
        0x1818 to "骑行传感器",
        0x1814 to "跑步传感器",
        0x180D to "心率设备",
        0x1827 to "Mesh 设备",
        0x1828 to "Mesh 设备",
        0x181A to "环境传感器",
    )

    /** 输入设备的子类（外观编号的低 6 位）。 */
    private val hidKinds: Map<Int, String> = mapOf(
        0x01 to "键盘",
        0x02 to "鼠标",
        0x03 to "摇杆",
        0x04 to "游戏手柄",
    )

    fun company(id: Int): String? = companies[id]

    /** 服务名称，分给公司的编号写公司名；不是 16 位短 UUID 或者不认识时为 null。 */
    fun service(uuid: String): String? = short16(uuid)?.let { services[it] ?: members[it] }

    /** 这个服务 UUID 分给了哪家公司；不是这一类时为 null。 */
    fun member(uuid: String): String? = short16(uuid)?.let { members[it] }

    /** 按提供的服务猜是什么设备；猜不出为 null。 */
    fun kindOfServices(uuids: List<String>): String? {
        val ids = uuids.mapNotNull(::short16)
        return serviceKinds.firstOrNull { it.first in ids }?.second
    }

    private fun short16(uuid: String): Int? = bleShortUuid(uuid)?.takeIf { it <= 0xFFFF }?.toInt()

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
