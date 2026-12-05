package dev.toolbox.feature.droneid

import dev.toolbox.core.source.bluetooth.BleBytes

/*
 * 无人机 Remote ID（ASTM F3411 / Open Drone ID）广播的解码。纯函数，不碰 Android 的类，单元测试覆盖。
 *
 * 蓝牙上它是服务数据 UUID 0xFFFA 下的内容：[0] 应用码 0x0D，[1] 消息计数，后面是一条 25 字节的消息（蓝牙 4 旧式广播），
 * 或一个消息包（蓝牙 5 扩展广播，一次带几条）。每条消息 25 字节，[0] 高 4 位是类型、低 4 位是协议版本；
 * 多字节字段一律小端。字段布局照开源参考实现 opendroneid-core-c 的 `opendroneid.h`。
 *
 * 输入是别人广播的任意字节：每处先查长度，不合法的整帧不要，不会把别的格式错解成一架无人机。
 */

/** Remote ID 的服务数据 UUID（16 位）。 */
const val DRONE_ID_SERVICE_UUID16 = 0xFFFA

/** 服务数据的第一个字节：Open Drone ID 的应用码。 */
const val DRONE_ID_APP_CODE = 0x0D

/** 一条消息的长度。 */
const val DRONE_MESSAGE_SIZE = 25

/** 消息包最多带几条。 */
const val DRONE_PACK_MAX = 9

private const val TYPE_BASIC_ID = 0
private const val TYPE_LOCATION = 1
private const val TYPE_SELF_ID = 3
private const val TYPE_SYSTEM = 4
private const val TYPE_OPERATOR_ID = 5
private const val TYPE_PACK = 0xF

/** 一条解出来的消息。无效、没报的字段为 null。 */
sealed interface DroneMessage {
    /**
     * 基本身份。
     *
     * @property idType 编号类型：0 没有、1 序列号、2 民航登记号、3 UTM 编号、4 会话编号。
     * @property uaType 机型：0 未报、1 固定翼、2 直升机或多旋翼……15 其他（见 `droneid_ua_types`）。
     * @property id 编号（ASCII，去掉结尾的 0）；空为 null。
     */
    data class BasicId(val idType: Int, val uaType: Int, val id: String?) : DroneMessage

    /**
     * 位置和速度。
     *
     * @property status 0 未报、1 在地面、2 飞行中、3 紧急、4 识别系统故障。
     * @property heightAboveGround 离地高度 [height] 是相对地面（true）还是相对起飞点（false）。
     * @property directionDeg 航向（度，0–360，正北为 0 顺时针）。
     * @property speedHorizontal 水平速度（m/s）。
     * @property speedVertical 升降速度（m/s，向上为正）。
     * @property altitudeBaro 气压高度（m）。
     * @property altitudeGeo 大地高（WGS84 椭球面以上，m）。
     * @property height 离地高度（m），基准见 [heightAboveGround]。
     * @property timestampSeconds 整点以来的秒数（0.1 秒分辨率）。
     */
    data class Location(
        val status: Int,
        val heightAboveGround: Boolean,
        val directionDeg: Double?,
        val speedHorizontal: Double?,
        val speedVertical: Double?,
        val latitude: Double?,
        val longitude: Double?,
        val altitudeBaro: Double?,
        val altitudeGeo: Double?,
        val height: Double?,
        val timestampSeconds: Double?,
    ) : DroneMessage

    /** 自述说明：[descriptionType] 0 是普通文字；[text] 为 null 是空。 */
    data class SelfId(val descriptionType: Int, val text: String?) : DroneMessage

    /**
     * 系统信息：操作者位置等。
     *
     * @property operatorLocationType 操作者位置的来历：0 起飞点、1 实时、2 固定。
     * @property operatorAltitudeGeo 操作者大地高（m）。
     * @property timestampSeconds 自 2019-01-01 00:00:00 UTC 起的秒数；0 为 null。
     */
    data class System(
        val operatorLocationType: Int,
        val operatorLatitude: Double?,
        val operatorLongitude: Double?,
        val operatorAltitudeGeo: Double?,
        val timestampSeconds: Long?,
    ) : DroneMessage

    /** 操作者编号（ASCII，去掉结尾的 0）。 */
    data class OperatorId(val idType: Int, val id: String?) : DroneMessage

    /** 认证消息、更新的协议里的新类型、包里套的包：只记收到过，不解。 */
    data class Other(val type: Int) : DroneMessage
}

/**
 * 拆一段 UUID 0xFFFA 下的服务数据：认应用码 0x0D，拆出单条消息或消息包里的各条。
 * 不合法（应用码不对、太短、包头不对）返回空表；包里声明的条数比实际字节多时只解够长度的那几条。
 */
fun parseDroneFrame(serviceData: BleBytes): List<DroneMessage> = runCatching {
    // 应用码 + 计数 + 至少一条消息
    if (serviceData.size < 2 + DRONE_MESSAGE_SIZE || serviceData[0] != DRONE_ID_APP_CODE) return@runCatching emptyList()
    parseDroneMessages(serviceData.slice(2))
}.getOrDefault(emptyList())

/**
 * 拆一段从消息开始的字节：一条消息，或一个消息包（类型 0xF：[1] 单条长度必须是 25，[2] 条数 1–9，后面每 25 字节一条）。
 * Wi-Fi Beacon 里的 Remote ID 跳过它自己的头以后也是这个形状。
 */
fun parseDroneMessages(bytes: BleBytes): List<DroneMessage> = runCatching {
    if (bytes.size < DRONE_MESSAGE_SIZE) return@runCatching emptyList()
    if (bytes[0] shr 4 != TYPE_PACK) return@runCatching listOfNotNull(parseDroneMessage(bytes.slice(0, DRONE_MESSAGE_SIZE)))
    if (bytes.size < 3 || bytes[1] != DRONE_MESSAGE_SIZE) return@runCatching emptyList()
    val declared = bytes[2]
    if (declared !in 1..DRONE_PACK_MAX) return@runCatching emptyList()
    val available = (bytes.size - 3) / DRONE_MESSAGE_SIZE
    (0 until minOf(declared, available)).mapNotNull { i ->
        val from = 3 + i * DRONE_MESSAGE_SIZE
        parseDroneMessage(bytes.slice(from, from + DRONE_MESSAGE_SIZE))
    }
}.getOrDefault(emptyList())

/** 解一条 25 字节的消息；长度不对为 null。包里套的包当成 [DroneMessage.Other]。 */
fun parseDroneMessage(m: BleBytes): DroneMessage? {
    if (m.size != DRONE_MESSAGE_SIZE) return null
    return when (val type = m[0] shr 4) {
        TYPE_BASIC_ID -> DroneMessage.BasicId(idType = m[1] shr 4, uaType = m[1] and 0x0F, id = ascii(m, 2, 22))
        TYPE_LOCATION -> location(m)
        TYPE_SELF_ID -> DroneMessage.SelfId(descriptionType = m[1], text = ascii(m, 2, 25))
        TYPE_SYSTEM -> DroneMessage.System(
            operatorLocationType = m[1] and 0x03,
            operatorLatitude = coordinate(m, 2, 6)?.first,
            operatorLongitude = coordinate(m, 2, 6)?.second,
            operatorAltitudeGeo = altitude(u16(m, 18)),
            timestampSeconds = u32(m, 20).takeIf { it != 0L },
        )
        TYPE_OPERATOR_ID -> DroneMessage.OperatorId(idType = m[1], id = ascii(m, 2, 22))
        else -> DroneMessage.Other(type)
    }
}

private fun location(m: BleBytes): DroneMessage.Location {
    val flags = m[1]
    val speedMultiplier = flags and 0x01
    val direction = m[2] + if (flags and 0x02 != 0) 180 else 0
    val rawSpeed = m[3]
    val speed = if (speedMultiplier == 0) rawSpeed * 0.25 else rawSpeed * 0.75 + 255 * 0.25
    val vertical = signed8(m[4]) * 0.5
    val position = coordinate(m, 5, 9)
    val timestamp = u16(m, 21)
    return DroneMessage.Location(
        status = flags shr 4,
        heightAboveGround = flags and 0x04 != 0,
        directionDeg = direction.toDouble().takeIf { direction <= 360 },
        // 倍率 1、原始值 255 解出来正好 255 m/s，规范里是「无效」
        speedHorizontal = speed.takeIf { !(speedMultiplier == 1 && rawSpeed == 255) },
        speedVertical = vertical.takeIf { it != INVALID_VERTICAL_SPEED },
        latitude = position?.first,
        longitude = position?.second,
        altitudeBaro = altitude(u16(m, 13)),
        altitudeGeo = altitude(u16(m, 15)),
        height = altitude(u16(m, 17)),
        timestampSeconds = if (timestamp == 0xFFFF) null else timestamp / 10.0,
    )
}

/** 升降速度的「无效」：63 m/s。 */
private const val INVALID_VERTICAL_SPEED = 63.0

/** 纬度在 [latAt]、经度在 [lonAt]，都是 s32 ×1e-7 度；两者都是 0 当没报，超出范围也不要。 */
private fun coordinate(m: BleBytes, latAt: Int, lonAt: Int): Pair<Double, Double>? {
    val lat = s32(m, latAt)
    val lon = s32(m, lonAt)
    if (lat == 0 && lon == 0) return null
    val latitude = lat * 1e-7
    val longitude = lon * 1e-7
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
    return latitude to longitude
}

/** u16 ×0.5 − 1000（m）；结果 −1000（原始值 0）是「无效」。 */
private fun altitude(raw: Int): Double? = if (raw == 0) null else raw * 0.5 - 1000

private fun u16(m: BleBytes, at: Int): Int = m[at] or (m[at + 1] shl 8)

private fun u32(m: BleBytes, at: Int): Long = u16(m, at).toLong() or (u16(m, at + 2).toLong() shl 16)

private fun s32(m: BleBytes, at: Int): Int = u32(m, at).toInt()

private fun signed8(raw: Int): Int = if (raw >= 0x80) raw - 0x100 else raw

/** [from] 到 [to]（不含）的 ASCII 文字：截到第一个 0，不可打印的字符换成「?」，首尾空白去掉；空为 null。 */
private fun ascii(m: BleBytes, from: Int, to: Int): String? {
    val text = buildString {
        for (i in from until to) {
            val c = m[i]
            if (c == 0) break
            append(if (c in 0x20..0x7E) c.toChar() else '?')
        }
    }.trim()
    return text.ifEmpty { null }
}
