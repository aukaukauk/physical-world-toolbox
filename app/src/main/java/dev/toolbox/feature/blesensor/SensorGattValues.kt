package dev.toolbox.feature.blesensor

import kotlin.math.roundToLong

/*
 * GATT 服务端这一侧的纯计算：特征值怎么编码、各种请求怎么回、该给谁发通知。不碰 Android 的类，单元测试覆盖；
 * SensorGattServer 只把系统回调转进来、把这里给的答复交回系统。
 */

/** 16 位 UUID（蓝牙组织分配号）。 */
object SensorGattIds {
    /** 环境传感服务。 */
    const val ENVIRONMENTAL_SENSING = 0x181A

    /** 气压特征，uint32，单位 0.1 Pa。 */
    const val PRESSURE = 0x2A6D

    /** 照度特征，uint24，单位 0.01 lx。 */
    const val ILLUMINANCE = 0x2AFB

    /** 客户端特征配置描述符（订阅开关）。 */
    const val CCCD = 0x2902

    /** 特征显示格式描述符。 */
    const val PRESENTATION_FORMAT = 0x2904
}

/** ATT 回应的状态码，数值同 `BluetoothGatt.GATT_*`。 */
object GattStatus {
    const val SUCCESS = 0
    const val READ_NOT_PERMITTED = 2
    const val WRITE_NOT_PERMITTED = 3
    const val REQUEST_NOT_SUPPORTED = 6
    const val INVALID_OFFSET = 7
}

/**
 * 照度特征的显示格式描述符，固定 7 字节：格式 uint24（0x07）、指数 −2、单位 lux（0x2731，小端）、
 * 命名空间蓝牙组织（0x01）、描述 0。GATT 浏览器据此把值显示成 lx。
 */
val LUX_PRESENTATION_FORMAT: ByteArray
    get() = byteArrayOf(0x07, 0xFE.toByte(), 0x31, 0x27, 0x01, 0x00, 0x00)

/** CCCD 的两个值：通知打开 / 关闭（小端两字节）。 */
private val CCCD_NOTIFY = byteArrayOf(0x01, 0x00)
private val CCCD_OFF = byteArrayOf(0x00, 0x00)

/** 气压特征值：round(hPa × 1000)（单位 0.1 Pa），uint32 小端。NaN、无穷大为 null。 */
fun pressureCharacteristic(hpa: Double): ByteArray? {
    if (hpa.isNaN() || hpa.isInfinite()) return null
    val raw = (hpa * 1000).roundToLong().coerceIn(0, 0xFFFF_FFFFL)
    return ByteArray(4) { ((raw shr (8 * it)) and 0xFF).toByte() }
}

/** 照度特征值：round(lx × 100)（单位 0.01 lx），uint24 小端。NaN、无穷大为 null。 */
fun illuminanceCharacteristic(lux: Double): ByteArray? {
    if (lux.isNaN() || lux.isInfinite()) return null
    val raw = (lux * 100).roundToLong().coerceIn(0, 0xFF_FFFFL)
    return ByteArray(3) { ((raw shr (8 * it)) and 0xFF).toByte() }
}

/** 对 CCCD 写了什么。 */
enum class CccdRequest { SUBSCRIBE, UNSUBSCRIBE, UNSUPPORTED }

/** 认 CCCD 的写入：`01 00` 打开通知，`00 00` 关闭；指示（`02 00`）和长度不对的都不支持。 */
fun cccdRequest(bytes: ByteArray?): CccdRequest = when {
    bytes == null || bytes.size != 2 -> CccdRequest.UNSUPPORTED
    bytes.contentEquals(CCCD_NOTIFY) -> CccdRequest.SUBSCRIBE
    bytes.contentEquals(CCCD_OFF) -> CccdRequest.UNSUBSCRIBE
    else -> CccdRequest.UNSUPPORTED
}

/** 长读从 [offset] 起的那一段：等于长度时为空，超过长度或为负时为 null（回「偏移无效」）。 */
fun readSlice(value: ByteArray, offset: Int): ByteArray? =
    if (offset < 0 || offset > value.size) null else value.copyOfRange(offset, value.size)

/** 对一条请求的答复：状态码和要带回的值（失败时为 null）。 */
class GattReply(val status: Int, val value: ByteArray?) {
    override fun equals(other: Any?): Boolean =
        other is GattReply && other.status == status && (other.value?.contentEquals(value) ?: (value == null))

    override fun hashCode(): Int = 31 * status + (value?.contentHashCode() ?: 0)

    override fun toString(): String = "GattReply($status, ${value?.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }})"

    companion object {
        fun ok(value: ByteArray?) = GattReply(GattStatus.SUCCESS, value)
        fun error(status: Int) = GattReply(status, null)
    }
}

/** 一条要发的通知：给 [address] 这台设备，[characteristic] 的新值。 */
class GattNotification(val address: String, val characteristic: Int, val value: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is GattNotification && other.address == address && other.characteristic == characteristic &&
            other.value.contentEquals(value)

    override fun hashCode(): Int = (address.hashCode() * 31 + characteristic) * 31 + value.contentHashCode()

    override fun toString(): String = "GattNotification($address, 0x%04X)".format(characteristic)
}

/**
 * 服务端的全部状态：两个特征的当前值、谁订阅了什么、哪些设备算「在读数」。
 * 只在一个线程上用（服务端把系统回调都转到主线程再交进来）。
 *
 * 「在读数」的设备只算读过特征或写过 CCCD 的：系统对本机所有 BLE 连接（手表、耳机）都会报连接状态，
 * 按连接数会虚高。
 *
 * @param hasPressure 本机有气压计，服务里有气压特征。
 * @param hasLight 本机有光线传感器，服务里有照度特征。
 */
class SensorGattTable(val hasPressure: Boolean, val hasLight: Boolean) {
    private var pressure: ByteArray? = null
    private var illuminance: ByteArray? = null
    private val subscriptions = LinkedHashMap<String, MutableSet<Int>>()
    private val readerSet = LinkedHashSet<String>()

    /** 读过或订阅过的设备地址，按先后。 */
    val readers: List<String> get() = readerSet.toList()

    /** 服务里有这个特征。 */
    fun has(characteristic: Int): Boolean = when (characteristic) {
        SensorGattIds.PRESSURE -> hasPressure
        SensorGattIds.ILLUMINANCE -> hasLight
        else -> false
    }

    /** 换上最新的读数；没有的项保持上一次的值。 */
    fun setReadings(pressureHpa: Double?, lux: Double?) {
        if (hasPressure) pressureHpa?.let(::pressureCharacteristic)?.let { pressure = it }
        if (hasLight) lux?.let(::illuminanceCharacteristic)?.let { illuminance = it }
    }

    /** 特征的当前值；还没有读数时是空的。 */
    fun value(characteristic: Int): ByteArray? = when (characteristic) {
        SensorGattIds.PRESSURE -> if (hasPressure) pressure ?: ByteArray(0) else null
        SensorGattIds.ILLUMINANCE -> if (hasLight) illuminance ?: ByteArray(0) else null
        else -> null
    }

    /** 读特征。 */
    fun read(address: String, characteristic: Int, offset: Int): GattReply {
        val value = value(characteristic) ?: return GattReply.error(GattStatus.READ_NOT_PERMITTED)
        val slice = readSlice(value, offset) ?: return GattReply.error(GattStatus.INVALID_OFFSET)
        readerSet += address
        return GattReply.ok(slice)
    }

    /** 写特征：两个特征都只读。 */
    fun writeCharacteristic(): GattReply = GattReply.error(GattStatus.WRITE_NOT_PERMITTED)

    /** 写描述符：只有 CCCD 能写，而且只认「打开 / 关闭通知」；长写（分段写）不支持。 */
    fun writeDescriptor(address: String, characteristic: Int, descriptor: Int, value: ByteArray?, prepared: Boolean): GattReply {
        if (!has(characteristic)) return GattReply.error(GattStatus.WRITE_NOT_PERMITTED)
        if (descriptor != SensorGattIds.CCCD) return GattReply.error(GattStatus.WRITE_NOT_PERMITTED)
        if (prepared) return GattReply.error(GattStatus.REQUEST_NOT_SUPPORTED)
        when (cccdRequest(value)) {
            CccdRequest.SUBSCRIBE -> subscriptions.getOrPut(address) { LinkedHashSet() } += characteristic
            CccdRequest.UNSUBSCRIBE -> subscriptions[address]?.remove(characteristic)
            CccdRequest.UNSUPPORTED -> return GattReply.error(GattStatus.REQUEST_NOT_SUPPORTED)
        }
        readerSet += address
        return GattReply.ok(value)
    }

    /** 读描述符：CCCD 回这台设备当前的订阅，照度的显示格式回固定值。 */
    fun readDescriptor(address: String, characteristic: Int, descriptor: Int, offset: Int): GattReply {
        if (!has(characteristic)) return GattReply.error(GattStatus.READ_NOT_PERMITTED)
        val value = when (descriptor) {
            SensorGattIds.CCCD -> if (isSubscribed(address, characteristic)) CCCD_NOTIFY.copyOf() else CCCD_OFF.copyOf()
            SensorGattIds.PRESENTATION_FORMAT ->
                if (characteristic == SensorGattIds.ILLUMINANCE) LUX_PRESENTATION_FORMAT else return GattReply.error(GattStatus.READ_NOT_PERMITTED)
            else -> return GattReply.error(GattStatus.READ_NOT_PERMITTED)
        }
        val slice = readSlice(value, offset) ?: return GattReply.error(GattStatus.INVALID_OFFSET)
        return GattReply.ok(slice)
    }

    fun isSubscribed(address: String, characteristic: Int): Boolean = subscriptions[address]?.contains(characteristic) == true

    /** 设备断开：清掉它的订阅，不再算它在读数。 */
    fun disconnected(address: String) {
        subscriptions.remove(address)
        readerSet.remove(address)
    }

    /**
     * 第 [tick] 秒要发的通知。同一台设备一次只能有一条通知在途，不排队：偶数秒发气压、奇数秒发照度，
     * 每台设备每秒最多一条。还没有读数的特征不发。
     */
    fun notifications(tick: Long): List<GattNotification> {
        val characteristic = if (tick % 2 == 0L) SensorGattIds.PRESSURE else SensorGattIds.ILLUMINANCE
        val value = when (characteristic) {
            SensorGattIds.PRESSURE -> pressure
            else -> illuminance
        } ?: return emptyList()
        if (!has(characteristic)) return emptyList()
        return subscriptions.filterValues { characteristic in it }.keys.map { GattNotification(it, characteristic, value.copyOf()) }
    }
}
