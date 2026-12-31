package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.iBeaconOf
import dev.toolbox.core.tr

/*
 * 苹果厂商数据（Continuity）：一串「类型 1 字节、长度 1 字节、内容」的消息。格式是社区逆向出来的，
 * 苹果没有公开；系统更新后可能对不上。
 */

/** 逐段拆开，得到（类型、内容）。某段的长度超出了数据末尾就停在那一段之前，前面拆出来的照样返回。 */
fun continuityMessages(data: BleBytes): List<Pair<Int, BleBytes>> {
    val out = ArrayList<Pair<Int, BleBytes>>()
    var i = 0
    while (i + 2 <= data.size) {
        val type = data[i]
        val length = data[i + 1]
        val end = i + 2 + length
        if (end > data.size) break
        out += type to data.slice(i + 2, end)
        i = end
    }
    return out
}

private const val TYPE_IBEACON = 0x02
private const val TYPE_PROXIMITY_PAIRING = 0x07
private const val IBEACON_LENGTH = 0x15

/** 耳机消息至少要这么长：标志、型号两字节、状态、电量、充电位和盒子电量。 */
private const val PROXIMITY_MIN_LENGTH = 6

/** 状态字节里这一位为 1 时，电量字节的低半字节是左耳。 */
private const val STATUS_LEFT_IN_LOW = 0x20

private const val CHARGING_LEFT = 0x10
private const val CHARGING_RIGHT = 0x20
private const val CHARGING_CASE = 0x40

/** 一条苹果厂商数据里认出的：耳机、iBeacon、其余消息合成的一条「苹果设备」。查找网络那段交给 [trackerOf]。 */
internal fun appleTranslations(data: BleBytes): List<BleTranslation> {
    val messages = continuityMessages(data)
    val out = ArrayList<BleTranslation>()
    val others = ArrayList<Int>()
    for ((type, content) in messages) {
        when (type) {
            TYPE_PROXIMITY_PAIRING -> airPods(content)?.let { out += it }
            TYPE_IBEACON -> if (content.size == IBEACON_LENGTH) iBeacon(content)?.let { out += it }
            CONTINUITY_FIND_MY -> Unit
            else -> others += type
        }
    }
    if (others.isNotEmpty()) {
        // 只写消息类型；Nearby Info 里的锁屏、通话、开车这些状态是别人手机的使用情况，不解、不上屏
        val types = others.distinct().joinToString(" · ") { continuityTypeName(it) }
        out += BleTranslation(BleKind.APPLE_DEVICE, tr("苹果设备", "Apple device"), BleOrigin.APPLE, listOf(BleFact(FactLabel.ADVERT_TYPE, FactValue.Text(types))))
    }
    return out
}

/** Continuity 消息类型的名称；不认识的写编号。 */
internal fun continuityTypeName(type: Int): String = when (type) {
    0x03 -> "AirPrint"
    0x05 -> "AirDrop"
    0x06 -> "HomeKit"
    0x08 -> "Hey Siri"
    0x09 -> "AirPlay"
    0x0A -> "AirPlay"
    0x0B -> "Magic Switch"
    0x0C -> "Handoff"
    0x0D, 0x0E -> "Instant Hotspot"
    0x0F -> "Nearby Action"
    0x10 -> "Nearby Info"
    else -> "0x%02X".format(type)
}

private fun iBeacon(content: BleBytes): BleTranslation? {
    val bytes = ByteArray(content.size + 2)
    bytes[0] = TYPE_IBEACON.toByte()
    bytes[1] = IBEACON_LENGTH.toByte()
    for (k in 0 until content.size) bytes[k + 2] = content[k].toByte()
    val beacon = iBeaconOf(BleManufacturerData(COMPANY_APPLE, BleBytes(bytes))) ?: return null
    return BleTranslation(
        BleKind.IBEACON,
        "iBeacon",
        BleOrigin.APPLE,
        listOf(
            BleFact(FactLabel.UUID, FactValue.Text(beacon.uuid)),
            BleFact(FactLabel.MAJOR, FactValue.Text(beacon.major.toString())),
            BleFact(FactLabel.MINOR, FactValue.Text(beacon.minor.toString())),
            BleFact(FactLabel.MEASURED_POWER, FactValue.Quantity(beacon.measuredPowerDbm.toDouble(), 0, FactUnit.DBM)),
        ),
    )
}

/**
 * 耳机型号（广播里两个字节按先后拼成四位十六进制）→ 名称。只收几处开源解析里都对得上的。
 * 后一个值表示是不是单体的（头戴式、颈挂式），单体的只有一个电量。
 */
private val airPodsModels: Map<String, Pair<String, Boolean>> = mapOf(
    "0220" to ("AirPods" to false),
    "0F20" to ("AirPods 2" to false),
    "1320" to ("AirPods 3" to false),
    "0E20" to ("AirPods Pro" to false),
    "1420" to ("AirPods Pro 2" to false),
    "2420" to ("AirPods Pro 2" to false),
    "2720" to ("AirPods Pro 3" to false),
    "0A20" to ("AirPods Max" to true),
    "0B20" to ("Powerbeats Pro" to false),
    "0320" to ("Powerbeats3" to true),
    "0520" to ("BeatsX" to true),
    "1020" to ("Beats Flex" to true),
    "0620" to ("Beats Solo3" to true),
    "0920" to ("Beats Studio3" to true),
)

/** 电量半字节：0–10 是十分之几，15 是不知道，11–14 没见过也当不知道。 */
internal fun nibbleLevel(nibble: Int): Int? = if (nibble in 0..10) nibble * 10 else null

private fun airPods(c: BleBytes): BleTranslation? {
    if (c.size < PROXIMITY_MIN_LENGTH) return null
    val model = "%02X%02X".format(c[1], c[2])
    val known = airPodsModels[model]
    val title = known?.first ?: tr("苹果 / Beats 耳机（$model）", "Apple / Beats headphones ($model)")
    val status = c[3]
    val battery = c[4]
    val flags = c[5] and 0xF0
    val caseLevel = FactValue.Level(nibbleLevel(c[5] and 0x0F), flags and CHARGING_CASE != 0)
    val facts = if (known?.second == true) {
        // 单体的：只有一个电量，在低半字节；它的充电位没有核对过，不写充电中
        listOf(BleFact(FactLabel.BATTERY, FactValue.Level(nibbleLevel(battery and 0x0F)), inRow = true))
    } else {
        val low = nibbleLevel(battery and 0x0F)
        val high = nibbleLevel(battery shr 4)
        val leftInLow = status and STATUS_LEFT_IN_LOW != 0
        // 那一位为 0 时左右对调，电量和充电位一起对调
        val left = FactValue.Level(if (leftInLow) low else high, flags and (if (leftInLow) CHARGING_LEFT else CHARGING_RIGHT) != 0)
        val right = FactValue.Level(if (leftInLow) high else low, flags and (if (leftInLow) CHARGING_RIGHT else CHARGING_LEFT) != 0)
        listOf(
            BleFact(FactLabel.LEFT, left, inRow = true),
            BleFact(FactLabel.RIGHT, right, inRow = true),
            BleFact(FactLabel.CASE, caseLevel),
        )
    }
    return BleTranslation(BleKind.AIRPODS, title, BleOrigin.APPLE, facts)
}
