package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.bleUuid16

/*
 * 广播音频（Auracast，LE Audio 的广播）：从广播里认出一路正在播的广播，读出公告里写明的几项。
 * 只发现、不收听：收听要先同步周期广播再接音频流，这两步系统都不开放给普通应用。
 *
 * 服务 UUID 和 AD 类型号来自蓝牙 Assigned Numbers；公开广播公告（0x1856）的位定义来自 Public Broadcast Profile 1.0。
 */

/** 广播音频公告（Broadcast Audio Announcement）：服务数据开头 3 字节是广播编号。 */
const val BROADCAST_AUDIO_ANNOUNCEMENT = 0x1852

/** 公开广播公告（Public Broadcast Announcement）：加密、音质配置和节目信息。 */
const val PUBLIC_BROADCAST_ANNOUNCEMENT = 0x1856

private val BROADCAST_AUDIO_UUID = bleUuid16(BROADCAST_AUDIO_ANNOUNCEMENT.toLong())
private val PUBLIC_BROADCAST_UUID = bleUuid16(PUBLIC_BROADCAST_ANNOUNCEMENT.toLong())

/** 卡片上的名称；列表行里用短的那个。 */
internal const val AURACAST_TITLE = "广播音频（Auracast）"
internal const val AURACAST_SHORT_TITLE = "广播音频"

/**
 * 一路广播音频。读不出的项为 null（页面写「不知道」）。
 *
 * @property name 广播名（AD 类型 0x30），没有时退到设备名。
 * @property broadcastId 广播编号（24 位）。
 * @property encrypted 要密码才能听；没有公开广播公告时不知道。
 * @property standardQuality 公告里有标准音质（16 / 24 kHz）的配置。
 * @property highQuality 公告里有高音质（48 kHz）的配置。
 * @property programInfo 节目信息（元数据类型 0x03）。
 * @property language 语言（元数据类型 0x04，ISO 639-3 的三个字母）。
 * @property periodicIntervalMillis 周期广播间隔。
 */
data class Auracast(
    val name: String? = null,
    val broadcastId: Int? = null,
    val encrypted: Boolean? = null,
    val standardQuality: Boolean? = null,
    val highQuality: Boolean? = null,
    val programInfo: String? = null,
    val language: String? = null,
    val periodicIntervalMillis: Int? = null,
)

/** 一台设备是不是在播广播音频；不是为 null。 */
fun auracastOf(device: BleDevice): Auracast? {
    val ad = device.advertising ?: return null
    return auracastOf(ad, device.periodicIntervalMillis, device.name)
}

/**
 * 认出广播音频：服务数据里有 0x1852 或 0x1856，或者广播里带了广播名（0x30，只有广播音频用它）。
 *
 * @param deviceName 广播里既没有广播名也没有设备名时用它。
 */
fun auracastOf(ad: BleAdData, periodicIntervalMillis: Int? = null, deviceName: String? = null): Auracast? {
    val announcement = ad.serviceData.firstOrNull { it.uuid == BROADCAST_AUDIO_UUID }?.data
    val public = ad.serviceData.firstOrNull { it.uuid == PUBLIC_BROADCAST_UUID }?.data
    if (announcement == null && public == null && ad.broadcastName == null) return null
    val features = public?.let(::publicFeatures)
    val metadata = public?.let(::publicMetadata)
    return Auracast(
        name = ad.broadcastName ?: ad.localName ?: deviceName?.trim()?.takeIf { it.isNotEmpty() },
        broadcastId = announcement?.let(::broadcastIdOf),
        encrypted = features?.let { it and 0x01 != 0 },
        standardQuality = features?.let { it and 0x02 != 0 },
        highQuality = features?.let { it and 0x04 != 0 },
        programInfo = metadata?.program,
        language = metadata?.language,
        periodicIntervalMillis = periodicIntervalMillis,
    )
}

/** 0x1852 的服务数据：前 3 字节小端是广播编号；不够 3 字节为 null。 */
internal fun broadcastIdOf(data: BleBytes): Int? = if (data.size < 3) null else data.uLe(0, 3).toInt()

/** 0x1856 的特性字节；一个字节也没有为 null。 */
private fun publicFeatures(data: BleBytes): Int? = if (data.isEmpty()) null else data[0]

internal data class PublicMetadata(val program: String?, val language: String?)

/**
 * 0x1856 的元数据：`[1]` 是长度 N，`[2 until 2+N]` 是一串「长度 1 字节（含类型）、类型 1 字节、值」。
 * 长度写得比实际数据长时只看到数据末尾；某一项越界就停，前面读出来的保留。
 */
internal fun publicMetadata(data: BleBytes): PublicMetadata {
    if (data.size < 2) return PublicMetadata(null, null)
    val end = minOf(2 + data[1], data.size)
    var program: String? = null
    var language: String? = null
    var i = 2
    while (i < end) {
        val length = data[i]
        if (length == 0 || i + 1 + length > end) break
        val type = data[i + 1]
        val value = data.slice(i + 2, i + 1 + length)
        when (type) {
            METADATA_PROGRAM_INFO -> program = utf8(value).takeIf { it.isNotEmpty() } ?: program
            METADATA_LANGUAGE -> language = languageOf(value) ?: language
        }
        i += 1 + length
    }
    return PublicMetadata(program, language)
}

private const val METADATA_PROGRAM_INFO = 0x03
private const val METADATA_LANGUAGE = 0x04

/** 语言代码：正好三个 ASCII 字母，否则不认。 */
private fun languageOf(value: BleBytes): String? {
    if (value.size != 3) return null
    val chars = (0 until 3).map { value[it].toChar() }
    if (!chars.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
    return chars.joinToString("")
}

private fun utf8(value: BleBytes): String =
    String(ByteArray(value.size) { value[it].toByte() }, Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }

/** 音质那一行：没有公开广播公告时不知道，否则按两个位写标准、高、两种都有或没写。 */
internal fun qualityCode(a: Auracast): ValueCode {
    val standard = a.standardQuality
    val high = a.highQuality
    return when {
        standard == null || high == null -> ValueCode.UNKNOWN
        standard && high -> ValueCode.QUALITY_BOTH
        standard -> ValueCode.QUALITY_STANDARD
        high -> ValueCode.QUALITY_HIGH
        else -> ValueCode.QUALITY_NONE
    }
}

/**
 * 卡片上的一块。名称、加密、音质、广播编号总是列出（读不出写「不知道」）；节目、语言、周期间隔有才写。
 * 广播名也进列表行。
 */
internal fun auracastTranslation(a: Auracast): BleTranslation {
    val unknown = FactValue.Code(ValueCode.UNKNOWN)
    val facts = buildList {
        add(BleFact(FactLabel.BROADCAST_NAME, a.name?.let { FactValue.Text(it) } ?: unknown, inRow = a.name != null))
        val encrypted = a.encrypted
        add(BleFact(FactLabel.ENCRYPTED, if (encrypted == null) unknown else FactValue.Code(if (encrypted) ValueCode.YES else ValueCode.NO)))
        add(BleFact(FactLabel.QUALITY, FactValue.Code(qualityCode(a))))
        add(BleFact(FactLabel.BROADCAST_ID, a.broadcastId?.let { FactValue.Text("0x%06X".format(it)) } ?: unknown))
        a.programInfo?.let { add(BleFact(FactLabel.PROGRAM, FactValue.Text(it))) }
        a.language?.let { add(BleFact(FactLabel.LANGUAGE, FactValue.Text(it))) }
        a.periodicIntervalMillis?.let {
            add(BleFact(FactLabel.PERIODIC_INTERVAL, FactValue.Quantity(it.toDouble(), 0, FactUnit.MILLISECOND_APPROX)))
        }
    }
    return BleTranslation(BleKind.AURACAST, AURACAST_TITLE, BleOrigin.BLUETOOTH_SIG, facts, shortTitle = AURACAST_SHORT_TITLE)
}
