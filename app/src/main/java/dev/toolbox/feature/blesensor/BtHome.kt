package dev.toolbox.feature.blesensor

import kotlin.math.roundToLong

/*
 * BTHome v2 的编码和解码（服务数据 UUID 0xFCD2，未加密）。纯 Kotlin，单元测试覆盖。
 *
 * 格式：第一个字节是设备信息（0x40 = 未加密、定时更新、版本 2），后面是一串「对象编号 1 字节 + 值」，
 * 对象编号从小到大排。多字节的值一律小端。这里只用四种对象：包序号、电量、气压、照度。
 */

/** BTHome 的服务 UUID（16 位）。 */
const val BTHOME_SERVICE_UUID16 = 0xFCD2

/** 设备信息字节：未加密（第 0 位 0）、定时更新（第 2 位 0）、版本 2（第 5–7 位）。 */
const val BTHOME_DEVICE_INFO = 0x40

/** 对象编号（BTHome v2 规范的对象表）。 */
private object BtHomeObject {
    const val PACKET_ID = 0x00
    const val BATTERY = 0x01
    const val PRESSURE = 0x04
    const val ILLUMINANCE = 0x05
}

/** 三字节无符号数的上限。 */
private const val UINT24_MAX = 0xFF_FFFFL

/**
 * 一包里的读数，没有的项为 null，编码时整项不写。
 *
 * @property packetId 包序号 0–255。
 * @property batteryPercent 电量（%）。
 * @property pressureHpa 气压（hPa），编码精度 0.01 hPa。
 * @property lux 照度（lx），编码精度 0.01 lx。
 */
data class BtHomeReadings(
    val packetId: Int? = null,
    val batteryPercent: Int? = null,
    val pressureHpa: Double? = null,
    val lux: Double? = null,
)

/** 编码成服务数据（不含 UUID）。NaN、无穷大当作没有；数值夹在各自的范围里。最长 13 字节。 */
fun encodeBtHome(readings: BtHomeReadings): ByteArray {
    val out = ArrayList<Byte>(13)
    out += BTHOME_DEVICE_INFO.toByte()
    readings.packetId?.let {
        out += BtHomeObject.PACKET_ID.toByte()
        out += (it and 0xFF).toByte()
    }
    readings.batteryPercent?.let {
        out += BtHomeObject.BATTERY.toByte()
        out += it.coerceIn(0, 100).toByte()
    }
    hundredths(readings.pressureHpa)?.let {
        out += BtHomeObject.PRESSURE.toByte()
        out += uint24(it)
    }
    hundredths(readings.lux)?.let {
        out += BtHomeObject.ILLUMINANCE.toByte()
        out += uint24(it)
    }
    return out.toByteArray()
}

/**
 * 解码服务数据。首字节不是 [BTHOME_DEVICE_INFO]（加密的、别的版本）返回 null；
 * 遇到不认识的对象编号或数据截断就停在那里，前面认出来的照样返回。
 */
fun decodeBtHome(bytes: ByteArray): BtHomeReadings? {
    if (bytes.isEmpty() || (bytes[0].toInt() and 0xFF) != BTHOME_DEVICE_INFO) return null
    var result = BtHomeReadings()
    var i = 1
    fun u8(at: Int): Int = bytes[at].toInt() and 0xFF
    while (i < bytes.size) {
        val id = u8(i)
        val width = when (id) {
            BtHomeObject.PACKET_ID, BtHomeObject.BATTERY -> 1
            BtHomeObject.PRESSURE, BtHomeObject.ILLUMINANCE -> 3
            else -> return result
        }
        if (i + width >= bytes.size) return result
        val start = i + 1
        result = when (id) {
            BtHomeObject.PACKET_ID -> result.copy(packetId = u8(start))
            BtHomeObject.BATTERY -> result.copy(batteryPercent = u8(start))
            else -> {
                val raw = u8(start).toLong() or (u8(start + 1).toLong() shl 8) or (u8(start + 2).toLong() shl 16)
                if (id == BtHomeObject.PRESSURE) result.copy(pressureHpa = raw / 100.0) else result.copy(lux = raw / 100.0)
            }
        }
        i = start + width
    }
    return result
}

/** 乘 100 取整并夹在三字节无符号数的范围里；没有值、NaN、无穷大为 null。 */
private fun hundredths(value: Double?): Long? {
    if (value == null || value.isNaN() || value.isInfinite()) return null
    return (value * 100).roundToLong().coerceIn(0, UINT24_MAX)
}

private fun uint24(value: Long): List<Byte> = List(3) { ((value shr (8 * it)) and 0xFF).toByte() }

/**
 * 决定什么时候换广播内容、包序号怎么走。每秒交给它一次当前读数（不含包序号）：
 * 和上次发的一样就什么也不做；不一样才把包序号加 1（255 之后回 0）并给出新的服务数据。
 * 接收端靠包序号认「这是新的一包」，读数没变时不换包序号，免得它们当成新事件。
 */
class BtHomePublisher {
    private var last: BtHomeReadings? = null

    /** 当前包序号；还没发过为 null。 */
    var packetId: Int? = null
        private set

    /** 上一次给出的服务数据；还没发过为 null。 */
    var lastPayload: ByteArray? = null
        private set

    /** 重新开始：下一次 [offer] 一定给出内容，包序号从 0 开始。 */
    fun reset() {
        last = null
        packetId = null
        lastPayload = null
    }

    /** 交一次读数（[readings] 的包序号不看）。内容要换时返回新的服务数据，不用换时返回 null。 */
    fun offer(readings: BtHomeReadings): ByteArray? {
        val values = readings.copy(packetId = null)
        if (values == last) return null
        last = values
        val id = packetId?.let { (it + 1) and 0xFF } ?: 0
        packetId = id
        return encodeBtHome(values.copy(packetId = id)).also { lastPayload = it }
    }
}

/**
 * 一秒内的平均值。[add] 收样本，[take] 取出这一秒的平均并清零；这一秒没有样本时沿用上一次取出的值，
 * 从没有过样本时为 null。气压计 15 次每秒，取平均能压掉末位的跳动。
 */
class IntervalMean {
    private var sum = 0.0
    private var count = 0
    private var previous: Double? = null

    fun add(value: Double) {
        if (value.isNaN() || value.isInfinite()) return
        sum += value
        count++
    }

    fun take(): Double? {
        if (count > 0) {
            previous = sum / count
            sum = 0.0
            count = 0
        }
        return previous
    }

    /** 忘掉一切，包括上一次的值。 */
    fun clear() {
        sum = 0.0
        count = 0
        previous = null
    }
}
