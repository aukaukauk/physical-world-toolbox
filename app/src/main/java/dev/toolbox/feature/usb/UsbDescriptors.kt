package dev.toolbox.feature.usb

import java.util.Locale

/*
 * USB 描述符的解析：`UsbDeviceConnection.getRawDescriptors()` 给的字节（设备描述符 + 当前配置的全部描述符，首尾相接）
 * → 数据类。纯函数，不碰 Android 对象，单元测试用手写的字节覆盖。
 *
 * 每个描述符的头两个字节是长度和类型。长度不合理（小于 2、超出剩下的字节）时停止解析并标记截断；
 * 认识的类型长度不够时跳过这一个、计入「没认出的」；不认识的类型（HID、超高速端点伴随、类专用端点……）只计数。
 */

/** 描述符类型（`bDescriptorType`）。 */
object UsbDescriptorType {
    const val DEVICE = 0x01
    const val CONFIGURATION = 0x02
    const val INTERFACE = 0x04
    const val ENDPOINT = 0x05
    const val INTERFACE_ASSOCIATION = 0x0B
    const val CS_INTERFACE = 0x24
}

/** 设备描述符里系统没给的几项（类代码、VID、PID、名称系统都给了）。版本号都是 BCD（0x0200 = 2.00）。 */
data class DeviceDescriptor(val usbVersion: Int, val maxPacketSize0: Int, val deviceVersion: Int)

enum class EndpointType { CONTROL, ISOCHRONOUS, BULK, INTERRUPT }

/**
 * 端点描述符。Android 的 `UsbEndpoint` 也转成它，两处来源用同一个类型。
 *
 * @property address 端点地址：低 4 位是端点号，最高位 1 是 IN（设备 → 手机）。
 * @property maxPacketSize 原始的 `wMaxPacketSize`：低 11 位是包长，第 11–12 位是高速同步 / 中断端点每微帧多出的事务数。
 * @property interval 轮询间隔（`bInterval`），单位随速度和类型而不同，原样显示。
 */
data class EndpointDescriptor(
    val address: Int,
    val attributes: Int,
    val maxPacketSize: Int,
    val interval: Int,
) {
    val isIn: Boolean get() = address and 0x80 != 0
    val type: EndpointType get() = EndpointType.entries[attributes and 0x03]
    val packetSize: Int get() = maxPacketSize and 0x7FF
    val extraTransactions: Int get() = (maxPacketSize shr 11) and 0x03
}

/**
 * 配置描述符和它后面所有接口的端点。
 *
 * @property maxPowerRaw `bMaxPower` 原值：USB 2 及以下 2 mA 一档，超高速 8 mA 一档（[maxPowerMilliAmps]）。
 */
data class ConfigurationDescriptor(val maxPowerRaw: Int, val endpoints: List<EndpointDescriptor> = emptyList()) {
    fun maxPowerMilliAmps(superSpeed: Boolean): Int = maxPowerRaw * if (superSpeed) 8 else 2
}

/**
 * 解析结果。
 *
 * @property skipped 跳过的描述符个数（不认识的类型，或认识但长度不够的）。
 * @property truncated 中途遇到不合理的长度，后面的没有解析。
 */
data class ParsedDescriptors(
    val device: DeviceDescriptor?,
    val configurations: List<ConfigurationDescriptor>,
    val skipped: Int,
    val truncated: Boolean,
    val byteCount: Int,
) {
    /** 第一个配置里所有接口的所有端点。 */
    val endpoints: List<EndpointDescriptor> get() = configurations.firstOrNull()?.endpoints.orEmpty()
}

object UsbDescriptorParser {

    fun parse(bytes: ByteArray): ParsedDescriptors {
        var device: DeviceDescriptor? = null
        val configs = mutableListOf<ConfigurationDescriptor>()
        // 当前配置里已经有过接口：端点和类专用描述符跟在接口后面，之前的没有归属
        var inInterface = false
        var skipped = 0
        var truncated = false
        var pos = 0
        while (pos < bytes.size) {
            if (pos + 2 > bytes.size) {
                truncated = true
                break
            }
            val length = u8(bytes, pos)
            val type = u8(bytes, pos + 1)
            if (length < 2 || pos + length > bytes.size) {
                truncated = true
                break
            }
            when {
                type == UsbDescriptorType.DEVICE && length >= 18 -> device = DeviceDescriptor(
                    usbVersion = u16(bytes, pos + 2),
                    maxPacketSize0 = u8(bytes, pos + 7),
                    deviceVersion = u16(bytes, pos + 12),
                )
                type == UsbDescriptorType.CONFIGURATION && length >= 9 -> {
                    configs += ConfigurationDescriptor(maxPowerRaw = u8(bytes, pos + 8))
                    inInterface = false
                }
                type == UsbDescriptorType.INTERFACE && length >= 9 && configs.isNotEmpty() -> inInterface = true
                type == UsbDescriptorType.ENDPOINT && length >= 7 && inInterface -> {
                    val ep = EndpointDescriptor(
                        address = u8(bytes, pos + 2),
                        attributes = u8(bytes, pos + 3),
                        maxPacketSize = u16(bytes, pos + 4),
                        interval = u8(bytes, pos + 6),
                    )
                    val config = configs.removeAt(configs.lastIndex)
                    configs += config.copy(endpoints = config.endpoints + ep)
                }
                // 接口关联、类专用接口描述符认得但用不到，不算跳过
                type == UsbDescriptorType.INTERFACE_ASSOCIATION && length >= 8 && configs.isNotEmpty() -> Unit
                type == UsbDescriptorType.CS_INTERFACE && length >= 3 && inInterface -> Unit
                else -> skipped++
            }
            pos += length
        }
        return ParsedDescriptors(device, configs, skipped, truncated, bytes.size)
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    private fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
}

// ── 版本号、速度 ──

object UsbVersions {
    /** bcdUSB → 「2.0」「1.1」「3.2」：主版本、次版本，第三位不为 0 时也带上（0x0201 → 「2.0.1」）。 */
    fun usb(bcd: Int): String {
        val major = (bcd shr 8) and 0xFF
        val minor = (bcd shr 4) and 0x0F
        val sub = bcd and 0x0F
        val head = "${bcdByte(major)}.$minor"
        return if (sub != 0) "$head.$sub" else head
    }

    /** bcdDevice → 「2.64」「1.00」。 */
    fun device(bcd: Int): String = String.format(Locale.ROOT, "%x.%02x", (bcd shr 8) and 0xFF, bcd and 0xFF)

    /** 四位十六进制大写（VID、PID）。 */
    fun hex4(value: Int): String = String.format(Locale.ROOT, "%04X", value and 0xFFFF)

    /** 两位十六进制大写，带 0x（类代码、端点地址）。 */
    fun hex2(value: Int): String = String.format(Locale.ROOT, "0x%02X", value and 0xFF)

    private fun bcdByte(b: Int): String = Integer.toHexString(b).trimStart('0').ifEmpty { "0" }
}

/** 按描述符推测的速度。Android 不提供设备的实际速度，只能从端点包长倒推。 */
enum class UsbSpeedGuess {
    LOW_OR_FULL, FULL, HIGH, SUPER, UNKNOWN;

    /** 这一档的速率，[gigabit] 时单位是 Gbps，否则是 Mbps。说不准的写上限、下限；推不出为 null。 */
    val rate: String?
        get() = when (this) {
            LOW_OR_FULL -> "≤12"
            FULL -> "12"
            HIGH -> "480"
            SUPER -> "≥5"
            UNKNOWN -> null
        }

    val gigabit: Boolean get() = this == SUPER
}

object UsbSpeed {
    /**
     * - 超高速：设备描述符是 USB 3 并且端点 0 的包长写成 9（2⁹ = 512），或者有 1024 字节的批量端点。
     * - 高速：有 512 字节的批量端点（高速批量端点只能是 512），或者中断端点超过 64 字节、同步端点每微帧多事务。
     * - 全速：有批量端点，最大 64 字节（全速批量端点最多 64）。
     * - 只有中断端点、最多 8 字节、端点 0 也是 8 字节：低速或全速（键盘、鼠标常见），说不准。
     * - 别的情况不猜。
     */
    fun guess(device: DeviceDescriptor?, endpoints: List<EndpointDescriptor>): UsbSpeedGuess {
        val bulk = endpoints.filter { it.type == EndpointType.BULK }
        if (device != null && device.usbVersion >= 0x0300 && device.maxPacketSize0 == 9) return UsbSpeedGuess.SUPER
        if (bulk.any { it.packetSize >= 1024 }) return UsbSpeedGuess.SUPER
        if (bulk.any { it.packetSize == 512 }) return UsbSpeedGuess.HIGH
        if (endpoints.any { it.type == EndpointType.INTERRUPT && it.packetSize > 64 }) return UsbSpeedGuess.HIGH
        if (endpoints.any { it.type == EndpointType.ISOCHRONOUS && it.extraTransactions > 0 }) return UsbSpeedGuess.HIGH
        if (bulk.isNotEmpty() && bulk.all { it.packetSize <= 64 }) return UsbSpeedGuess.FULL
        val interrupt = endpoints.filter { it.type == EndpointType.INTERRUPT }
        if (bulk.isEmpty() && interrupt.isNotEmpty() && interrupt.all { it.packetSize <= 8 } && (device?.maxPacketSize0 ?: 8) == 8) {
            return UsbSpeedGuess.LOW_OR_FULL
        }
        return UsbSpeedGuess.UNKNOWN
    }
}
