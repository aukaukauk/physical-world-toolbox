package dev.toolbox.core.bleperipheral

import dev.toolbox.core.source.bluetooth.BleBytes
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/*
 * 手机当 GATT server 的纯逻辑：有哪些服务和特征、对方的请求怎么回、通知该发给谁。不碰 Android 的类，单元测试覆盖；
 * BleGattHost 只把系统回调转进来、把这里给的答复交回系统。
 */

/** 模拟的一个特征：能不能读、写、订阅，和现在的值。 */
data class HostCharacteristic(
    val uuid: UUID,
    val read: Boolean,
    val write: Boolean,
    val notify: Boolean,
    val value: BleBytes = BleBytes(ByteArray(0)),
)

data class HostService(val uuid: UUID, val characteristics: List<HostCharacteristic>)

/** 第几个服务的第几个特征。 */
data class HostKey(val service: Int, val characteristic: Int)

/** GATT server 的状态。 */
sealed interface HostState {
    data object Closed : HostState

    /** 服务正在一个一个交给系统。 */
    data object Opening : HostState

    /** 开好了。 */
    data class Open(val stats: HostStats = HostStats()) : HostState

    /** 没开起来（拿不到 server、加服务失败、没有权限）。 */
    data object Failed : HostState
}

/**
 * 开着的时候发生过什么。
 *
 * @property devices 连着的设备有几台。
 * @property reads 特征被读了几次；[writes] 被写了几次。
 * @property written 对方写进来的值（每个特征最近的一次）。
 */
data class HostStats(
    val devices: Int = 0,
    val reads: Int = 0,
    val writes: Int = 0,
    val written: Map<HostKey, BleBytes> = emptyMap(),
)

/** 模拟设备的 GATT server。页面的 ViewModel 持有，测试里换假的。所有方法在主线程上调。 */
interface GattHost {
    val state: StateFlow<HostState>

    /** 开 server、加上这些服务。已开着时先关掉旧的。 */
    fun open(services: List<HostService>)

    /** 换一个特征的值；[notify] 为真时发给订阅了它的设备。没开着时什么也不做。 */
    fun publish(key: HostKey, value: BleBytes, notify: Boolean = true)

    /** 关掉，连着的设备会断开。可以重复调用。 */
    fun close()
}

/** ATT 的状态码（Core Vol 3, Part F §3.4.1.1），数值同 `BluetoothGatt.GATT_*`。 */
object AttStatus {
    const val SUCCESS = 0
    const val READ_NOT_PERMITTED = 2
    const val WRITE_NOT_PERMITTED = 3
    const val REQUEST_NOT_SUPPORTED = 6
    const val INVALID_OFFSET = 7
    const val INVALID_LENGTH = 13
}

/** 对一条请求的答复：状态码和要带回的值。 */
data class HostReply(val status: Int, val value: BleBytes? = null)

/** 一条要发的通知。 */
data class HostNotification(val address: String, val key: HostKey, val value: BleBytes)

/** 一个属性值最多 512 字节（Core Vol 3, Part F §3.2.9）。 */
const val ATT_MAX_VALUE_BYTES = 512

/**
 * server 的全部状态。只在一个线程上用（系统回调都转到主线程再交进来）。
 *
 * 系统对本机所有 BLE 连接（手表、耳机）都会报连接状态，[known] 是开 server 之前就连着的那些，不算进 [HostStats.devices]，
 * 除非它真的来读、写过。
 */
class GattHostTable(private val services: List<HostService>, private val known: Set<String> = emptySet()) {
    private val values = HashMap<HostKey, BleBytes>()
    private val subscriptions = LinkedHashMap<String, MutableSet<HostKey>>()
    private val devices = LinkedHashSet<String>()
    private val prepared = HashMap<String, MutableList<Prepared>>()
    private var reads = 0
    private var writes = 0
    private val written = HashMap<HostKey, BleBytes>()

    private class Prepared(val key: HostKey, val offset: Int, val data: BleBytes)

    init {
        services.forEachIndexed { s, service ->
            service.characteristics.forEachIndexed { c, ch -> values[HostKey(s, c)] = ch.value }
        }
    }

    val stats: HostStats get() = HostStats(devices.size, reads, writes, written.toMap())

    fun info(key: HostKey): HostCharacteristic? = services.getOrNull(key.service)?.characteristics?.getOrNull(key.characteristic)

    fun value(key: HostKey): BleBytes? = values[key]

    /** 按 UUID 找第一个，系统给回来的特征不是交出去的那个对象时用。 */
    fun find(service: UUID?, characteristic: UUID?): HostKey? {
        services.forEachIndexed { s, item ->
            if (item.uuid == service) {
                val c = item.characteristics.indexOfFirst { it.uuid == characteristic }
                if (c >= 0) return HostKey(s, c)
            }
        }
        return null
    }

    fun connected(address: String) {
        if (address !in known) devices += address
    }

    fun disconnected(address: String) {
        devices -= address
        subscriptions -= address
        prepared -= address
    }

    /** 换一个值，返回要发的通知（[notify] 为假时没有）。 */
    fun set(key: HostKey, value: BleBytes, notify: Boolean): List<HostNotification> {
        if (key !in values) return emptyList()
        values[key] = value
        if (!notify) return emptyList()
        return subscriptions.filterValues { key in it }.keys.map { HostNotification(it, key, value) }
    }

    /** 读特征。长的值分几次读，只有从头开始的那次算一次读取。 */
    fun read(address: String, key: HostKey?, offset: Int): HostReply {
        val value = key?.let { values[it] }
        if (value == null || info(key)?.read != true) return HostReply(AttStatus.READ_NOT_PERMITTED)
        if (offset !in 0..value.size) return HostReply(AttStatus.INVALID_OFFSET)
        devices += address
        if (offset == 0) reads++
        return HostReply(AttStatus.SUCCESS, value.slice(offset))
    }

    /** 写特征。分段写（[isPrepared]）先攒着，等 [execute]。 */
    fun write(address: String, key: HostKey?, data: BleBytes, offset: Int, isPrepared: Boolean): HostReply {
        if (key == null || info(key)?.write != true) return HostReply(AttStatus.WRITE_NOT_PERMITTED)
        if (offset < 0) return HostReply(AttStatus.INVALID_OFFSET)
        if (offset + data.size > ATT_MAX_VALUE_BYTES) return HostReply(AttStatus.INVALID_LENGTH)
        devices += address
        if (isPrepared) {
            prepared.getOrPut(address) { mutableListOf() } += Prepared(key, offset, data)
        } else {
            store(key, data)
        }
        // 分段写的答复要把收到的那一段原样带回，对方拿它核对
        return HostReply(AttStatus.SUCCESS, data)
    }

    /** 分段写收尾：[commit] 为假时全部作废。 */
    fun execute(address: String, commit: Boolean): HostReply {
        val parts = prepared.remove(address).orEmpty()
        if (!commit) return HostReply(AttStatus.SUCCESS)
        for ((key, list) in parts.groupBy { it.key }) {
            val buffer = ArrayList<Byte>()
            for (part in list) {
                if (part.offset > buffer.size) return HostReply(AttStatus.INVALID_OFFSET)
                for (i in 0 until part.data.size) {
                    val at = part.offset + i
                    val byte = part.data[i].toByte()
                    if (at < buffer.size) buffer[at] = byte else buffer += byte
                }
            }
            store(key, BleBytes(buffer.toByteArray()))
        }
        return HostReply(AttStatus.SUCCESS)
    }

    private fun store(key: HostKey, value: BleBytes) {
        values[key] = value
        written[key] = value
        writes++
    }

    /** 写订阅开关（CCCD）：`01 00` 打开，`00 00` 关闭，别的不支持。 */
    fun subscribe(address: String, key: HostKey?, data: BleBytes): HostReply {
        if (key == null || info(key)?.notify != true) return HostReply(AttStatus.WRITE_NOT_PERMITTED)
        if (data.size != 2) return HostReply(AttStatus.INVALID_LENGTH)
        when (data[0] or (data[1] shl 8)) {
            1 -> subscriptions.getOrPut(address) { LinkedHashSet() } += key
            0 -> subscriptions[address]?.remove(key)
            else -> return HostReply(AttStatus.REQUEST_NOT_SUPPORTED)
        }
        devices += address
        return HostReply(AttStatus.SUCCESS, data)
    }

    /** 读订阅开关。 */
    fun subscription(address: String, key: HostKey?, offset: Int): HostReply {
        if (key == null || info(key)?.notify != true) return HostReply(AttStatus.READ_NOT_PERMITTED)
        if (offset !in 0..2) return HostReply(AttStatus.INVALID_OFFSET)
        val on: Byte = if (isSubscribed(address, key)) 1 else 0
        return HostReply(AttStatus.SUCCESS, BleBytes(byteArrayOf(on, 0)).slice(offset))
    }

    fun isSubscribed(address: String, key: HostKey): Boolean = subscriptions[address]?.contains(key) == true
}

/**
 * 发通知的次序：同一台设备一次只有一条在途，上一条发完（[sent]）才发下一条。
 * 还没轮到的同一个特征只留最新的值，对方跟不上时不会越积越多。
 *
 * @param timeoutMillis 系统一直不回话时，过这么久就当上一条已经发完。
 */
class NotifyQueue(private val timeoutMillis: Long = 2_000) {
    private class Lane {
        val waiting = LinkedHashMap<HostKey, BleBytes>()
        var busySince: Long? = null
    }

    private val lanes = HashMap<String, Lane>()

    /** 排一条，返回现在就该发的那条（没有轮到为 null）。 */
    fun offer(item: HostNotification, nowMillis: Long): HostNotification? {
        val lane = lanes.getOrPut(item.address) { Lane() }
        lane.waiting[item.key] = item.value
        val since = lane.busySince
        if (since != null && nowMillis - since < timeoutMillis) return null
        return next(item.address, lane, nowMillis)
    }

    /** 上一条发完了，返回接着该发的那条。 */
    fun sent(address: String, nowMillis: Long): HostNotification? {
        val lane = lanes[address] ?: return null
        lane.busySince = null
        return next(address, lane, nowMillis)
    }

    fun drop(address: String) {
        lanes -= address
    }

    fun clear() = lanes.clear()

    private fun next(address: String, lane: Lane, nowMillis: Long): HostNotification? {
        val (key, value) = lane.waiting.entries.firstOrNull() ?: return null
        lane.waiting -= key
        lane.busySince = nowMillis
        return HostNotification(address, key, value)
    }
}
