package dev.toolbox.core.bleperipheral

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.bleShortUuid
import kotlinx.coroutines.flow.StateFlow

/*
 * 手机当 BLE 外设发广播：要发什么、发到哪一步、字节怎么排。纯 Kotlin，不碰 Android 的类，单元测试覆盖。
 * 系统那一侧的封装见 BleAdvertiser。
 *
 * 只发传统广播（legacy advertising）：所有手机都收得到，内容上限 31 字节。
 */

/** 传统广播一包的内容上限（字节）。 */
const val LEGACY_ADVERTISING_MAX_BYTES = 31

/**
 * 广播间隔档位。[units] 是系统接口用的单位（0.625 ms），数值同 `AdvertisingSetParameters.INTERVAL_HIGH / MEDIUM / LOW`。
 */
enum class AdvertiseInterval(val units: Int) {
    SLOW(1600),
    NORMAL(400),
    FAST(160),
    ;

    /** 换算成毫秒。 */
    val millis: Int get() = units * 5 / 8
}

/** 发射功率档位。[dbm] 同 `AdvertisingSetParameters.TX_POWER_ULTRA_LOW / LOW / MEDIUM / HIGH`，芯片实际取的值可能不同。 */
enum class AdvertiseTxPower(val dbm: Int) {
    ULTRA_LOW(-21),
    LOW(-15),
    MEDIUM(-7),
    HIGH(1),
}

/**
 * 一组广播的全部设置。
 *
 * @property data 广播内容，只用其中的服务 UUID、服务数据、厂商数据三项；不带发射功率。
 * @property connectable 可连接时系统另加 3 字节的 Flags。
 * @property response 扫描响应：第一包放不下的内容，对方主动来问时才发。
 * @property includeName 扫描响应里带上手机的蓝牙名称。名称里常有人名，默认不带。
 */
data class AdvertiseSpec(
    val data: BleAdData,
    val connectable: Boolean,
    val interval: AdvertiseInterval = AdvertiseInterval.NORMAL,
    val txPower: AdvertiseTxPower = AdvertiseTxPower.MEDIUM,
    val response: BleAdData = BleAdData(),
    val includeName: Boolean = false,
)

/** 广播没发出去的原因。 */
enum class AdvertiseFailure {
    /** 内容超长（失败码 1，或系统在开始前就拒绝了）。 */
    TOO_LARGE,

    /** 系统的广播名额用完了（失败码 2）。 */
    TOO_MANY,

    /** 系统内部出错（失败码 3、4 和不认识的码）。 */
    INTERNAL,

    /** 这台手机的蓝牙不能当外设发广播（失败码 5，或拿不到广播器）。 */
    UNSUPPORTED,

    /** 蓝牙关着或刚被关掉。 */
    BLUETOOTH_OFF,

    /** 权限中途被收回。 */
    NO_PERMISSION,
}

/** 广播器的状态。 */
sealed interface AdvertiserState {
    data object Idle : AdvertiserState

    /** 已经交给系统，还没回话。 */
    data object Starting : AdvertiserState

    /**
     * 正在广播。
     *
     * @property sinceMillis 开始的时刻（`SystemClock.elapsedRealtime()` 基准）。
     * @property txPowerDbm 芯片实际选的发射功率。
     */
    data class Advertising(val sinceMillis: Long, val txPowerDbm: Int) : AdvertiserState

    /** 系统自己停了这组广播（不是本应用停的）。 */
    data object Paused : AdvertiserState

    /** 没发出去。[code] 是系统回调的失败码，异常导致的失败为 null。 */
    data class Failed(val reason: AdvertiseFailure, val code: Int? = null) : AdvertiserState
}

/** 正在占着一组广播（已交给系统或在发）。 */
val AdvertiserState.isActive: Boolean
    get() = this is AdvertiserState.Starting || this is AdvertiserState.Advertising

/**
 * 发广播的一方。页面的 ViewModel 持有，测试里换假的。调用方先取得权限。
 */
interface PeripheralAdvertiser {
    val state: StateFlow<AdvertiserState>

    /** 按 [spec] 开始一组广播；已有一组时先停掉旧的。 */
    fun start(spec: AdvertiseSpec)

    /** 原地换广播内容，不停、不换地址。没有在发时什么也不做。 */
    fun update(data: BleAdData)

    /** 系统暂停了这组广播以后重新打开。 */
    fun resume()

    /** 停掉。可以重复调用。 */
    fun stop()

    /** 蓝牙被关掉了：系统已经收回了广播，只把状态归位。 */
    fun onBluetoothOff()
}

/** `AdvertisingSetCallback.ADVERTISE_SUCCESS` 的数值。 */
const val ADVERTISE_STATUS_SUCCESS = 0

/**
 * 系统对一组广播的回调。[generation] 是发起这一组时 [AdvertiseTrack.begin] 给的代号，
 * 停掉或换了一组以后旧回调仍可能到达，代号对不上的一律丢掉。
 */
sealed interface AdvertiseEvent {
    val generation: Int

    /** `onAdvertisingSetStarted`：[status] 为 [ADVERTISE_STATUS_SUCCESS] 表示开始了，[txPowerDbm] 是芯片实际选的功率。 */
    data class Started(override val generation: Int, val status: Int, val txPowerDbm: Int) : AdvertiseEvent

    /** `onAdvertisingEnabled`：系统打开或关上了这一组。 */
    data class Enabled(override val generation: Int, val enable: Boolean, val status: Int) : AdvertiseEvent

    /** `onAdvertisingSetStopped`：这一组被系统收回了。 */
    data class Stopped(override val generation: Int) : AdvertiseEvent
}

/**
 * 广播器状态的归约：系统回调 → [AdvertiserState]。纯数据，单元测试覆盖；`BleAdvertiser` 只负责转发。
 *
 * @property generation 当前这一组的代号；停掉、失败、被系统收回时加一，之后旧回调全部作废。
 * @property txPowerDbm 芯片为当前这一组实际选的发射功率，暂停后重新打开时沿用。
 */
data class AdvertiseTrack(
    val generation: Int = 0,
    val state: AdvertiserState = AdvertiserState.Idle,
    val txPowerDbm: Int = 0,
) {
    /** 交给系统开始新的一组：换一个代号，回调用它来认。 */
    fun begin(): AdvertiseTrack = copy(generation = generation + 1, state = AdvertiserState.Starting)

    /** 这一组结束了（本应用停的，或开始前就失败）：旧回调作废，状态换成 [state]。 */
    fun end(state: AdvertiserState): AdvertiseTrack = copy(generation = generation + 1, state = state)

    /** 这个回调是不是当前这一组的。 */
    fun isCurrent(event: AdvertiseEvent): Boolean = event.generation == generation

    /** 收到一个回调后的样子；不是当前这一组的回调原样返回。 */
    fun on(event: AdvertiseEvent, nowMillis: Long): AdvertiseTrack {
        if (!isCurrent(event)) return this
        return when (event) {
            is AdvertiseEvent.Started ->
                if (event.status == ADVERTISE_STATUS_SUCCESS) {
                    copy(state = AdvertiserState.Advertising(nowMillis, event.txPowerDbm), txPowerDbm = event.txPowerDbm)
                } else {
                    end(AdvertiserState.Failed(advertiseFailureOf(event.status), event.status))
                }
            is AdvertiseEvent.Enabled -> when {
                event.status != ADVERTISE_STATUS_SUCCESS -> this
                // 已经在发时不重置开始时刻
                event.enable -> if (state is AdvertiserState.Advertising) this else copy(state = AdvertiserState.Advertising(nowMillis, txPowerDbm))
                // 本应用从不暂停广播组，收到「已关」就是系统停的
                else -> copy(state = AdvertiserState.Paused)
            }
            is AdvertiseEvent.Stopped -> end(AdvertiserState.Paused)
        }
    }
}

/** `AdvertisingSetCallback` 的失败码 → 原因。数值见 `AdvertisingSetCallback.ADVERTISE_FAILED_*`。 */
fun advertiseFailureOf(status: Int): AdvertiseFailure = when (status) {
    1 -> AdvertiseFailure.TOO_LARGE
    2 -> AdvertiseFailure.TOO_MANY
    5 -> AdvertiseFailure.UNSUPPORTED
    else -> AdvertiseFailure.INTERNAL
}

/** 一个服务 UUID 在广播里占几个字节：基础 UUID 上的 16 位、32 位短 UUID 各占 2、4 字节，其余 16 字节。 */
fun advertisedUuidWidth(uuid: String): Int {
    val short = bleShortUuid(uuid) ?: return 16
    return if (short <= 0xFFFF) 2 else 4
}

/**
 * 一组传统广播实际占多少字节，算法照系统在开始前的检查（AOSP `BluetoothLeAdvertiser.totalBytes`）：
 * 可连接时 Flags 3 字节；同宽度的服务 UUID 合成一段，2 + 个数 × 宽度；每条服务数据 2 + UUID 宽度 + 数据；
 * 每条厂商数据 4 + 数据。设备名、发射功率不发，不算。超过 [LEGACY_ADVERTISING_MAX_BYTES] 系统不让发。
 */
fun legacyAdvertisingSize(data: BleAdData, connectable: Boolean): Int {
    var size = if (connectable) 3 else 0
    val widths = data.serviceUuids.groupingBy(::advertisedUuidWidth).eachCount()
    for ((width, count) in widths) size += 2 + count * width
    for (s in data.serviceData) size += 2 + advertisedUuidWidth(s.uuid) + s.data.size
    for (m in data.manufacturerData) size += 4 + m.data.size
    return size
}

/**
 * 把内容分到广播包和扫描响应里，每包最多 [LEGACY_ADVERTISING_MAX_BYTES] 字节。先放厂商数据、服务数据，再放服务 UUID；
 * 第一包放不下的往第二包放，两包都放不下的丢掉（[PackedAdvertising.dropped] 是丢了几项）。
 *
 * @param includeName 第二包要留给手机名称：名称多长不知道，这时内容只放第一包。
 */
fun packAdvertising(data: BleAdData, connectable: Boolean, includeName: Boolean = false): PackedAdvertising {
    var first = BleAdData()
    var second = BleAdData()
    var dropped = 0
    fun put(add: (BleAdData) -> BleAdData) {
        val a = add(first)
        val b = add(second)
        when {
            legacyAdvertisingSize(a, connectable) <= LEGACY_ADVERTISING_MAX_BYTES -> first = a
            !includeName && legacyAdvertisingSize(b, connectable = false) <= LEGACY_ADVERTISING_MAX_BYTES -> second = b
            else -> dropped++
        }
    }
    data.manufacturerData.forEach { m -> put { it.copy(manufacturerData = it.manufacturerData + m) } }
    data.serviceData.forEach { d -> put { it.copy(serviceData = it.serviceData + d) } }
    data.serviceUuids.forEach { u -> put { it.copy(serviceUuids = it.serviceUuids + u) } }
    return PackedAdvertising(first, second, dropped)
}

/** [packAdvertising] 的结果。 */
data class PackedAdvertising(val data: BleAdData, val response: BleAdData, val dropped: Int)

/**
 * 把广播内容排成空中的字节（不含系统另加的 Flags），是 `parseBleAdvertising` 的反方向。
 * 各段先后照系统的实际顺序：厂商数据（0xFF）→ 16 位 UUID 表（0x03）→ 32 位（0x05）→ 128 位（0x07）→
 * 服务数据（0x16 / 0x20 / 0x21）。多字节的数一律小端。
 */
fun encodeBleAdvertising(data: BleAdData): ByteArray {
    val out = ArrayList<Byte>(LEGACY_ADVERTISING_MAX_BYTES)
    fun segment(type: Int, body: List<Byte>) {
        out += (body.size + 1).toByte()
        out += type.toByte()
        out += body
    }
    for (m in data.manufacturerData) {
        segment(0xFF, littleEndian(m.companyId.toLong(), 2) + m.data.toByteArray().toList())
    }
    for ((width, type) in listOf(2 to 0x03, 4 to 0x05, 16 to 0x07)) {
        val uuids = data.serviceUuids.filter { advertisedUuidWidth(it) == width }
        if (uuids.isNotEmpty()) segment(type, uuids.flatMap { uuidBytes(it, width) })
    }
    for (s in data.serviceData) {
        val width = advertisedUuidWidth(s.uuid)
        val type = when (width) {
            2 -> 0x16
            4 -> 0x20
            else -> 0x21
        }
        segment(type, uuidBytes(s.uuid, width) + s.data.toByteArray().toList())
    }
    return out.toByteArray()
}

/** [BleBytes] 的一份可改的副本。 */
fun BleBytes.toByteArray(): ByteArray = ByteArray(size).also { copyInto(it, 0) }

private fun littleEndian(value: Long, count: Int): List<Byte> = List(count) { ((value shr (8 * it)) and 0xFF).toByte() }

/** UUID 在广播里的字节：短 UUID 取数值小端；128 位的把通常写法整个倒过来（小端）。 */
private fun uuidBytes(uuid: String, width: Int): List<Byte> {
    if (width != 16) return littleEndian(bleShortUuid(uuid) ?: 0L, width)
    val hex = uuid.replace("-", "")
    return (15 downTo 0).map { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
