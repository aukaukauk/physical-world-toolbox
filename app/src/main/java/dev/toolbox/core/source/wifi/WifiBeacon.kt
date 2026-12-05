package dev.toolbox.core.source.wifi

/*
 * 扫描结果里带的信息元素（路由器在信标 / 探测响应里广播的那些字段）的解析。纯计算，不碰 Android 的类，单元测试覆盖。
 * Android 那一侧（`ScanResult.getInformationElements()`，Android 11 起）在 WifiSource 里把它们拷成 [RawElement]。
 *
 * 每一项都先查长度，不够就当没有；同一种元素只看第一个；任何输入都不抛异常。
 */

/**
 * 一个信息元素。
 *
 * @property id 元素号（0–255）。
 * @property idExt 扩展元素（[id] 为 255）的扩展号；其余元素没有意义。
 * @property body 元素内容，不含元素号和长度；扩展元素也不含扩展号那一个字节（系统就是这样给的）。
 */
class RawElement(val id: Int, val idExt: Int, val body: ByteArray)

/**
 * WPS 信息里路由器自己报的几项（很多路由器不写，或者写的是方案商的默认值）。序列号、UUID 不解析。
 */
data class WpsInfo(
    val manufacturer: String? = null,
    val modelName: String? = null,
    val modelNumber: String? = null,
    val deviceName: String? = null,
)

/**
 * 从信息元素里解析出来的东西。只放解析好的值、不留字节数组，相等判断照常可用（快照没变时界面不重算）。
 *
 * @property countryCode 国家码（两个大写字母）。
 * @property stationCount 已连设备数（BSS Load）。
 * @property channelUtilization 路由器自己报的信道占用率（0–1，BSS Load）。
 * @property streams 支持的最多空间流（HT / VHT / HE 三者取大）。
 * @property vendorOuis 厂商自定义元素里出现过的 OUI（去掉 WPS / Wi-Fi 联盟 / 802.11 自己的），按出现顺序，不重复。
 * @property has11k 802.11k（无线资源测量）。
 * @property has11v 802.11v（BSS 切换管理）。
 * @property has11r 802.11r（快速漫游）。
 * @property he 有 Wi-Fi 6（HE）能力元素。
 * @property eht 有 Wi-Fi 7（EHT）能力元素。
 * @property multiLink 有多链路元素（Wi-Fi 7 的 MLO）。
 */
data class WifiBeacon(
    val countryCode: String? = null,
    val stationCount: Int? = null,
    val channelUtilization: Float? = null,
    val streams: Int? = null,
    val wps: WpsInfo? = null,
    val vendorOuis: List<Int> = emptyList(),
    val has11k: Boolean = false,
    val has11v: Boolean = false,
    val has11r: Boolean = false,
    val he: Boolean = false,
    val eht: Boolean = false,
    val multiLink: Boolean = false,
)

/** 元素号。 */
private const val EID_COUNTRY = 7
private const val EID_BSS_LOAD = 11
private const val EID_HT_CAP = 45
private const val EID_MOBILITY_DOMAIN = 54
private const val EID_RM_ENABLED = 70
private const val EID_EXT_CAP = 127
private const val EID_VHT_CAP = 191
private const val EID_VENDOR = 221
private const val EID_EXTENSION = 255

/** 扩展号。 */
private const val EXT_HE_CAP = 35
private const val EXT_MULTI_LINK = 107
private const val EXT_EHT_CAP = 108

/** 厂商自定义元素里不算「厂商标记」的 OUI：WPS / WMM（微软）、Wi-Fi 联盟、802.11 自己。 */
private const val OUI_MICROSOFT = 0x0050F2
private const val OUI_WFA = 0x506F9A
private const val OUI_IEEE = 0x000FAC

/** 微软 OUI 下的 WPS 类型。 */
private const val WPS_TYPE = 4

/** WPS 属性。 */
private const val WPS_MANUFACTURER = 0x1021
private const val WPS_MODEL_NAME = 0x1023
private const val WPS_MODEL_NUMBER = 0x1024
private const val WPS_DEVICE_NAME = 0x1011

/** WPS 字符串最多留几个字。 */
const val WPS_MAX_CHARS = 64

/** 解析一组信息元素。 */
fun parseBeacon(elements: List<RawElement>): WifiBeacon {
    fun first(id: Int): ByteArray? = elements.firstOrNull { it.id == id }?.body
    fun firstExt(ext: Int): ByteArray? = elements.firstOrNull { it.id == EID_EXTENSION && it.idExt == ext }?.body

    val country = first(EID_COUNTRY)?.let(::countryOf)
    val load = first(EID_BSS_LOAD)?.takeIf { it.size >= 5 }
    val he = firstExt(EXT_HE_CAP)
    val streams = listOfNotNull(
        first(EID_HT_CAP)?.let(::htStreams),
        first(EID_VHT_CAP)?.takeIf { it.size >= 6 }?.let { mcsMapStreams(u16le(it, 4)) },
        he?.takeIf { it.size >= 19 }?.let { mcsMapStreams(u16le(it, 17)) },
    ).maxOrNull()
    val vendors = elements.filter { it.id == EID_VENDOR && it.body.size >= 4 }
    val wps = vendors.firstOrNull { ouiOf(it.body) == OUI_MICROSOFT && u8(it.body, 3) == WPS_TYPE }?.let { parseWps(it.body) }
    val ouis = vendors.map { ouiOf(it.body) }
        .filter { it != OUI_MICROSOFT && it != OUI_WFA && it != OUI_IEEE }
        .distinct()
    val extCap = first(EID_EXT_CAP)
    return WifiBeacon(
        countryCode = country,
        stationCount = load?.let { u16le(it, 0) },
        channelUtilization = load?.let { u8(it, 2) / 255f },
        streams = streams,
        wps = wps,
        vendorOuis = ouis,
        has11k = first(EID_RM_ENABLED) != null,
        has11v = extCap != null && extCap.size >= 3 && (u8(extCap, 2) and 0x08) != 0,
        has11r = first(EID_MOBILITY_DOMAIN) != null,
        he = he != null,
        eht = firstExt(EXT_EHT_CAP) != null,
        multiLink = firstExt(EXT_MULTI_LINK) != null,
    )
}

/** 国家元素的前两个字节是大写字母时是国家码。 */
private fun countryOf(body: ByteArray): String? {
    if (body.size < 2) return null
    val a = u8(body, 0)
    val b = u8(body, 1)
    if (a !in 'A'.code..'Z'.code || b !in 'A'.code..'Z'.code) return null
    return "${a.toChar()}${b.toChar()}"
}

/** HT 能力：支持的 MCS 集合从第 3 字节开始，前 4 个字节各对应一个空间流；最后一个非零的字节是第几个流。 */
private fun htStreams(body: ByteArray): Int? {
    if (body.size < 7) return null
    val last = (3..6).lastOrNull { u8(body, it) != 0 } ?: return null
    return last - 3 + 1
}

/** VHT / HE 的 MCS 表：每两位一个空间流（从第 1 流起），3 表示不支持。返回最高的受支持流号。 */
internal fun mcsMapStreams(map: Int): Int? = (8 downTo 1).firstOrNull { n -> (map shr (2 * (n - 1))) and 0x3 != 0x3 }

/** WPS 元素：从第 4 字节起是「类型 2 字节、长度 2 字节（都是大端）、值」的串。长度超出剩余就停在那里。 */
private fun parseWps(body: ByteArray): WpsInfo? {
    var manufacturer: String? = null
    var modelName: String? = null
    var modelNumber: String? = null
    var deviceName: String? = null
    var i = 4
    while (i + 4 <= body.size) {
        val type = u16be(body, i)
        val len = u16be(body, i + 2)
        val start = i + 4
        if (start + len > body.size) break
        fun text() = wpsText(body, start, len)
        when (type) {
            WPS_MANUFACTURER -> if (manufacturer == null) manufacturer = text()
            WPS_MODEL_NAME -> if (modelName == null) modelName = text()
            WPS_MODEL_NUMBER -> if (modelNumber == null) modelNumber = text()
            WPS_DEVICE_NAME -> if (deviceName == null) deviceName = text()
        }
        i = start + len
    }
    val info = WpsInfo(manufacturer, modelName, modelNumber, deviceName)
    return info.takeIf { it != WpsInfo() }
}

/** WPS 字符串：按 UTF-8 解，去掉控制字符和首尾空白，最多 [WPS_MAX_CHARS] 个字；空的当没有。 */
internal fun wpsText(body: ByteArray, start: Int, len: Int): String? {
    val raw = String(body, start, len, Charsets.UTF_8)
    val clean = raw.filterNot { it.isISOControl() }.trim()
    if (clean.isEmpty()) return null
    if (clean.codePointCount(0, clean.length) <= WPS_MAX_CHARS) return clean
    return clean.substring(0, clean.offsetByCodePoints(0, WPS_MAX_CHARS)).trimEnd()
}

private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

private fun u16le(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)

private fun u16be(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)

private fun ouiOf(b: ByteArray): Int = (u8(b, 0) shl 16) or (u8(b, 1) shl 8) or u8(b, 2)
