package dev.toolbox.feature.blescan

import dev.toolbox.core.signed
import dev.toolbox.core.source.bluetooth.BLE_AD_BROKEN
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleAdSegment
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import dev.toolbox.core.tr
import dev.toolbox.feature.blescan.translate.formatDecimal

/*
 * 广播内容逐段列出来：每一段是什么、写了什么、原始字节。纯计算，单元测试覆盖。
 * 类型编号见 Bluetooth Assigned Numbers 的「Common Data Types」。
 */

/** 一段是什么；名称在资源里。 */
enum class SegmentKind(vararg val types: Int) {
    FLAGS(0x01),
    SERVICES(0x02, 0x03, 0x04, 0x05, 0x06, 0x07),
    NAME(0x08, 0x09),
    TX_POWER(0x0A),
    DEVICE_CLASS(0x0D),
    DEVICE_ID(0x10),
    CONNECTION_INTERVAL(0x12),
    WANTED_SERVICES(0x14, 0x15, 0x1F),
    SERVICE_DATA(0x16, 0x20, 0x21),
    TARGET_ADDRESS(0x17, 0x18),
    APPEARANCE(0x19),
    ADVERTISING_INTERVAL(0x1A, 0x2F),
    DEVICE_ADDRESS(0x1B),
    ROLE(0x1C),
    URI(0x24),
    FEATURES(0x27),
    MESH(0x29, 0x2A, 0x2B),
    BROADCAST_INFO(0x2C),
    SET_ID(0x2E),
    BROADCAST_NAME(0x30),
    ENCRYPTED(0x31),
    MANUFACTURER(0xFF),
    BROKEN(BLE_AD_BROKEN),
    UNKNOWN,
}

private val kindByType: Map<Int, SegmentKind> = SegmentKind.entries.flatMap { k -> k.types.map { it to k } }.toMap()

/**
 * 广播里的一段。
 *
 * @property type 类型编号的写法「0x16」；拆不开的那段没有。
 * @property note 能直接读出来的内容（厂商、服务、名称、功率）；读不出为 null。
 * @property hex 数据的十六进制，全部；没有数据为 null。
 * @property packet 完整的一段，带长度和类型，复制时用。
 */
data class SegmentItem(val kind: SegmentKind, val type: String?, val note: String?, val hex: String?, val packet: String)

fun segmentItems(ad: BleAdData?): List<SegmentItem> = ad?.segments.orEmpty().map { s ->
    SegmentItem(
        kind = kindByType[s.type] ?: SegmentKind.UNKNOWN,
        type = if (s.type == BLE_AD_BROKEN) null else "0x%02X".format(s.type),
        note = segmentNote(s),
        hex = s.data.hex().ifEmpty { null },
        packet = s.packetHex(),
    )
}

/** 复制出去的内容：一段一行，连起来就是收到的广播。 */
fun segmentsText(items: List<SegmentItem>): String = items.joinToString("\n") { it.packet }

/** 这一段单独拆开后能直接读出来的内容。 */
private fun segmentNote(s: BleAdSegment): String? {
    val d = s.data
    return when (kindByType[s.type]) {
        SegmentKind.SERVICES, SegmentKind.SERVICE_DATA, SegmentKind.NAME, SegmentKind.TX_POWER,
        SegmentKind.APPEARANCE, SegmentKind.BROADCAST_NAME, SegmentKind.MANUFACTURER,
        -> decoded(s)
        SegmentKind.WANTED_SERVICES -> if (s.type == 0x14 && d.size >= 2) {
            (0 until d.size / 2).joinToString(tr("、", ", ")) { serviceText(bleUuid16(u16(d, 2 * it).toLong())) }
        } else {
            null
        }
        // 单位 1.25 ms；0xFFFF 是没有要求
        SegmentKind.CONNECTION_INTERVAL -> if (d.size == 4 && u16(d, 0) != 0xFFFF && u16(d, 2) != 0xFFFF) {
            "${trimmed(u16(d, 0) * 1.25)}–${trimmed(u16(d, 2) * 1.25)}\u00A0ms"
        } else {
            null
        }
        // 单位 0.625 ms
        SegmentKind.ADVERTISING_INTERVAL -> if (d.size >= 2) "${trimmed((0 until d.size).sumOf { d[it].toLong() shl (8 * it) } * 0.625)}\u00A0ms" else null
        else -> null
    }
}

/** 拆广播时已经会读的几种：把这一段单独拆一遍。 */
private fun decoded(s: BleAdSegment): String? {
    val ad = parseBleAdvertising(ByteArray(s.data.size + 2) { i -> if (i == 0) (s.data.size + 1).toByte() else if (i == 1) s.type.toByte() else s.data[i - 2].toByte() })
        ?: return null
    ad.manufacturerData.firstOrNull()?.let { return named(BleNames.company(it.companyId), companyIdText(it.companyId)) }
    ad.serviceData.firstOrNull()?.let { return serviceText(it.uuid) }
    if (ad.serviceUuids.isNotEmpty()) return ad.serviceUuids.joinToString(tr("、", ", "), transform = ::serviceText)
    ad.txPowerDbm?.let { return "${signed(it)}\u00A0dBm" }
    ad.appearance?.let { return BleNames.appearance(it) }
    return ad.localName ?: ad.broadcastName
}

private fun serviceText(uuid: String): String = named(BleNames.service(uuid), uuidText(uuid))

private fun named(name: String?, id: String): String = if (name == null) id else "$name\u00A0· $id"

private fun u16(d: BleBytes, at: Int): Int = d[at] or (d[at + 1] shl 8)

/** 最多两位小数，去掉末尾的 0。 */
private fun trimmed(value: Double): String = formatDecimal(value, 2).trimEnd('0').trimEnd('.')
