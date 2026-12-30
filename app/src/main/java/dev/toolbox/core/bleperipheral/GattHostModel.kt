package dev.toolbox.core.bleperipheral

import dev.toolbox.core.source.bluetooth.BleBytes
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/*
 * 手机当 GATT server 的纯逻辑：有哪些服务和特征、对方的请求怎么回、通知该发给谁、停的时候断开谁。
 * 不碰 Android 的类，单元测试覆盖；BleGattHost 只把系统回调转进来、把这里给的答复交回系统。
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

    /** 在等上一轮关好，或者服务正在一个一个交给系统。 */
    data object Opening : HostState

    /** 开好了。 */
    data class Open(val stats: HostStats = HostStats()) : HostState

    /** 没开起来（拿不到 server、加服务失败、没有权限）。 */
    data object Failed : HostState
}

/** 对外只需要按特征取上一次远端写入。返回的快照在后续请求到达时仍有效。 */
sealed interface HostWrites {
    operator fun get(key: HostKey): HostWrite?

    data object Empty : HostWrites {
        override fun get(key: HostKey): HostWrite? = null
    }
}

/** 字节相同也可能是另一次写入。只写过一个特征时，直接用这条记录作为快照。 */
data class HostWrite(val key: HostKey, val sequence: Int, val value: BleBytes) : HostWrites {
    override fun get(key: HostKey): HostWrite? = if (this.key == key) this else null
}

/** 各服务的特征在同一张表中按顺序排列。核对键，避免越界下标指向相邻服务中的特征。 */
private class WriteSnapshot(
    private val starts: IntArray,
    private val entries: Array<HostWrite?>,
) : HostWrites {
    override fun get(key: HostKey): HostWrite? {
        val start = starts.getOrNull(key.service) ?: return null
        return entries.getOrNull(start + key.characteristic)?.get(key)
    }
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
    val written: HostWrites = HostWrites.Empty,
)

/** 模拟设备的 GATT server。页面的 ViewModel 持有，测试里换假的。所有方法在主线程上调。 */
interface GattHost {
    val state: StateFlow<HostState>

    /** 开 server、加上这些服务。已开着时先关掉旧的，旧的关好了才开新的。 */
    fun open(services: List<HostService>)

    /** 换一个特征的值；[notify] 为真时发给订阅了它的设备。没开着时什么也不做。 */
    fun publish(key: HostKey, value: BleBytes, notify: Boolean = true)

    /** 关掉。[state] 马上变，连上来的设备随后一两秒内断开；开之前就连着的不动。可以重复调用。 */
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
 * 系统对本机所有 BLE 连接（手表、耳机、键盘）都会报连接状态。开 server 之前就连着的（[HostGuests.wasHere]）
 * 不交给 [connected]，不算进 [HostStats.devices]，除非它真的来读、写过。
 */
class GattHostTable(private val services: List<HostService>) {
    // 服务表在打开期间不变，同一套下标可用于当前值和远端写入历史。
    private val starts = IntArray(services.size)
    private val values = ArrayList<BleBytes>()
    private val written: Array<HostWrite?>
    private var single: HostWrite? = null
    private var distinct = 0
    private val subscriptions = LinkedHashMap<String, MutableSet<HostKey>>()
    private val devices = LinkedHashSet<String>()
    private val prepared = HashMap<String, LinkedHashMap<HostKey, Prepared>>()
    private var reads = 0
    private var writes = 0
    private var published = HostStats()

    // 对方可能很久都不提交，甚至一直覆盖同一个字节。每个特征只留当前的拼接结果。
    private class Prepared {
        private var single: BleBytes? = null
        private var buffer: ByteArray? = null
        private var size = 0
        var gap = false
            private set

        fun append(offset: Int, part: BleBytes) {
            if (gap) return
            if (offset > size) {
                gap = true
                return
            }
            if (offset == 0 && part.size >= size) {
                single = part
                size = part.size
                return
            }
            val bytes = buffer ?: ByteArray(ATT_MAX_VALUE_BYTES).also { buffer = it }
            single?.copyInto(bytes, 0)
            single = null
            part.copyInto(bytes, offset)
            size = maxOf(size, offset + part.size)
        }

        fun result(): BleBytes = single ?: BleBytes(checkNotNull(buffer), 0, size)
    }

    init {
        services.forEachIndexed { s, service ->
            starts[s] = values.size
            for (ch in service.characteristics) values.add(ch.value)
        }
        written = arrayOfNulls(values.size)
    }

    private fun index(key: HostKey) = starts[key.service] + key.characteristic

    // 读请求与设备进出只改计数。上次交给界面的记录一直只读，下一次写入后再整体替换。
    val stats: HostStats
        get() {
            if (published.writes != writes) {
                val snapshot = single ?: WriteSnapshot(starts, written.copyOf())
                published = HostStats(devices.size, reads, writes, snapshot)
            } else if (published.reads != reads || published.devices != devices.size) {
                published = published.copy(devices = devices.size, reads = reads)
            }
            return published
        }

    fun info(key: HostKey): HostCharacteristic? = services.getOrNull(key.service)?.characteristics?.getOrNull(key.characteristic)

    fun value(key: HostKey): BleBytes? = if (info(key) != null) values[index(key)] else null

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
        devices += address
    }

    fun disconnected(address: String) {
        devices -= address
        subscriptions -= address
        prepared -= address
    }

    /** 换一个值，返回要发的通知（[notify] 为假时没有）。 */
    fun set(key: HostKey, value: BleBytes, notify: Boolean): List<HostNotification> {
        if (info(key) == null) return emptyList()
        values[index(key)] = value
        if (!notify) return emptyList()
        return subscriptions.filterValues { key in it }.keys.map { HostNotification(it, key, value) }
    }

    /** 读特征。长的值分几次读，只有从头开始的那次算一次读取。 */
    fun read(address: String, key: HostKey?, offset: Int): HostReply {
        if (key == null || info(key)?.read != true) return HostReply(AttStatus.READ_NOT_PERMITTED)
        val value = values[index(key)]
        if (offset !in 0..value.size) return HostReply(AttStatus.INVALID_OFFSET)
        devices += address
        if (offset == 0) reads++
        return HostReply(AttStatus.SUCCESS, value.slice(offset))
    }

    /** 写特征。分段写（[isPrepared]）先攒着，等 [execute]。 */
    fun write(address: String, key: HostKey?, data: BleBytes, offset: Int, isPrepared: Boolean): HostReply {
        if (key == null || info(key)?.write != true) return HostReply(AttStatus.WRITE_NOT_PERMITTED)
        if (offset < 0) return HostReply(AttStatus.INVALID_OFFSET)
        if (offset > ATT_MAX_VALUE_BYTES - data.size) return HostReply(AttStatus.INVALID_LENGTH)
        devices += address
        if (isPrepared) {
            val pending = prepared.getOrPut(address) { LinkedHashMap() }
            pending.getOrPut(key) { Prepared() }.append(offset, data)
        } else {
            store(key, data)
        }
        // 分段写的答复要把收到的那一段原样带回，对方拿它核对
        return HostReply(AttStatus.SUCCESS, data)
    }

    /** 分段写收尾：[commit] 为假时全部作废。 */
    fun execute(address: String, commit: Boolean): HostReply {
        val pending = prepared.remove(address)
        if (!commit || pending == null) return HostReply(AttStatus.SUCCESS)
        // 全部检查通过才一起提交。按每个特征首次出现的先后顺序分配写入序号。
        if (pending.values.any { it.gap }) return HostReply(AttStatus.INVALID_OFFSET)
        for ((key, part) in pending) store(key, part.result())
        return HostReply(AttStatus.SUCCESS)
    }

    private fun store(key: HostKey, value: BleBytes) {
        val i = index(key)
        values[i] = value
        if (written[i] == null) distinct++
        val entry = HostWrite(key, ++writes, value)
        written[i] = entry
        single = if (distinct == 1) entry else null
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
 * 这一轮里连上来的设备，也就是停的时候要断开的那些。只在主线程用。
 *
 * 和 [HostStats.devices] 分开记：原来就连着的来读过值也会算进「已连接」，但绝不能去断，断开又连上的也不算。
 * 原来就连着的不只有问系统问得到的那些（手表、耳机）；键盘、鼠标问不到，server 一开系统才报上来。
 * 那时还没开始广播，不会有谁是冲着模拟来的，所以 [opened] 之前报上来的都算原来就连着的。
 *
 * @param D 系统的设备对象。
 * @param known 开 server 之前问系统问到的地址。
 */
class HostGuests<D : Any>(known: Set<String> = emptySet()) {
    private val before = known.toMutableSet()
    private val guests = LinkedHashMap<String, D>()
    private var open = false

    /** 停了，在等还没走的断开。 */
    var leaving = false
        private set

    /** 停了，而且都断开了：server 可以关了。 */
    val gone: Boolean get() = leaving && guests.isEmpty()

    /** 服务都加好了，接着就要开始广播。 */
    fun opened() {
        open = true
    }

    /** 报上来连着的这一台，是不是原来就连着的。 */
    fun wasHere(address: String): Boolean {
        if (!open) before += address
        return address in before
    }

    /** 有设备连上来。返回它是不是新来的，是就要占住它的链路。 */
    fun arrived(address: String, device: D): Boolean {
        if (wasHere(address) || address in guests) return false
        guests[address] = device
        return true
    }

    /** 有设备断开了。返回它是不是这里记着的。 */
    fun left(address: String): Boolean = guests.remove(address) != null

    /** 停。返回要断开的设备。 */
    fun leave(): List<D> {
        leaving = true
        return guests.values.toList()
    }
}

/**
 * 一轮一轮地开 server：前一轮还在等设备断开，后一轮先等着。不等的话，正要断开的设备会被后一轮当成原来就连着的，
 * 既不算「已连接」，停的时候也不会去断。
 *
 * 全应用共用一份：离开页面再进来用的是另一个 [GattHost]，也得等前一个关好。只在主线程用。
 */
class HostTurns {
    private val unfinished = HashSet<Any>()
    private val waiting = LinkedHashMap<Any, () -> Unit>()

    /** 前面的都关好了就马上 [start]，否则等着。同一个 [owner] 只留最后一次。 */
    fun open(owner: Any, start: () -> Unit) {
        if (unfinished.isEmpty()) start() else waiting[owner] = start
    }

    /** [owner] 不等了。 */
    fun cancel(owner: Any) {
        waiting.remove(owner)
    }

    /** [round] 停了，还没关好。 */
    fun closing(round: Any) {
        unfinished.add(round)
    }

    /** [round] 关好了。前面都关好了，就让等着的开始。 */
    fun closed(round: Any) {
        unfinished.remove(round)
        if (unfinished.isNotEmpty()) return
        val starts = waiting.values.toList()
        waiting.clear()
        for (start in starts) start()
    }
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
