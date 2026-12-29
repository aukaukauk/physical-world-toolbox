package dev.toolbox.core.bleperipheral

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleBytes
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 用 `BluetoothManager.openGattServer` 模拟一台外设。调用方先过权限闸门
 * （[dev.toolbox.core.permission.AppPermission.BLUETOOTH_PERIPHERAL]，Android 12 起含 `BLUETOOTH_CONNECT`）。
 *
 * 系统回调在 Binder 线程上，一律转到主线程再动状态；每个回调只做「查表 → 回一条响应」，表在 [GattHostTable]。
 * 每次打开是新的一轮（[Round]），关掉以后迟到的旧回调直接丢掉。系统一次只收一个服务，前一个加好了（`onServiceAdded`）才加下一个。
 *
 * 只关 server，连上来的设备不会断开。所以关掉时先断开它们，等断干净了再关 server；页面已经离开也会做完。
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleGattHost(context: Context) : GattHost {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow<HostState>(HostState.Closed)
    override val state: StateFlow<HostState> = mutableState.asStateFlow()

    // 以下字段只在主线程上读写
    private var round: Round? = null
    private val server: BluetoothGattServer? get() = round?.server
    private var table: GattHostTable? = null
    private val pending = ArrayDeque<BluetoothGattService>()
    private val byKey = HashMap<HostKey, BluetoothGattCharacteristic>()
    private val byObject = IdentityHashMap<BluetoothGattCharacteristic, HostKey>()
    private val queue = NotifyQueue()

    override fun open(services: List<HostService>) {
        close()
        mutableState.value = HostState.Opening
        turns.open(this) { start(services) }
    }

    private fun start(services: List<HostService>) {
        val manager = app.getSystemService(BluetoothManager::class.java)
        val known = guarded { manager?.getConnectedDevices(BluetoothProfile.GATT)?.map { it.address }?.toSet() }.orEmpty()
        val next = Round(known)
        val opened = guarded { manager?.openGattServer(app, next) }
        if (opened == null) {
            fail()
            return
        }
        next.server = opened
        round = next
        table = GattHostTable(services)
        services.forEachIndexed { s, item ->
            val service = BluetoothGattService(item.uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            item.characteristics.forEachIndexed { c, ch -> service.addCharacteristic(build(HostKey(s, c), ch)) }
            pending += service
        }
        addNext()
    }

    private fun build(key: HostKey, item: HostCharacteristic): BluetoothGattCharacteristic {
        var properties = 0
        var permissions = 0
        if (item.read) {
            properties = properties or BluetoothGattCharacteristic.PROPERTY_READ
            permissions = permissions or BluetoothGattCharacteristic.PERMISSION_READ
        }
        if (item.write) {
            properties = properties or BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            permissions = permissions or BluetoothGattCharacteristic.PERMISSION_WRITE
        }
        if (item.notify) properties = properties or BluetoothGattCharacteristic.PROPERTY_NOTIFY
        val ch = BluetoothGattCharacteristic(item.uuid, properties, permissions)
        if (item.notify) {
            ch.addDescriptor(
                BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE),
            )
        }
        byKey[key] = ch
        byObject[ch] = key
        return ch
    }

    private fun addNext() {
        val service = pending.removeFirstOrNull()
        if (service == null) {
            round?.opened()
            mutableState.value = HostState.Open(table?.stats ?: HostStats())
            return
        }
        if (guarded { server?.addService(service) } != true) fail()
    }

    override fun publish(key: HostKey, value: BleBytes, notify: Boolean) {
        val t = table ?: return
        val now = SystemClock.elapsedRealtime()
        for (item in t.set(key, value, notify)) queue.offer(item, now)?.let(::send)
    }

    private fun send(item: HostNotification) {
        val current = server ?: return
        val ch = byKey[item.key] ?: return
        val device = guarded { app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(item.address) } ?: return
        // 发失败就丢掉这一次，下一次发新的
        guarded {
            if (Build.VERSION.SDK_INT >= 33) {
                current.notifyCharacteristicChanged(device, ch, false, item.value.toByteArray())
            } else {
                ch.value = item.value.toByteArray()
                current.notifyCharacteristicChanged(device, ch, false)
            }
        }
    }

    override fun close() {
        release()
        mutableState.value = HostState.Closed
    }

    private fun fail() {
        release()
        mutableState.value = HostState.Failed
    }

    private fun release() {
        turns.cancel(this)
        val last = round
        round = null
        table = null
        pending.clear()
        byKey.clear()
        byObject.clear()
        queue.clear()
        last?.leave()
    }

    private fun sync() {
        val stats = table?.stats ?: return
        if (mutableState.value is HostState.Open) mutableState.value = HostState.Open(stats)
    }

    private fun respond(device: BluetoothDevice, requestId: Int, offset: Int, reply: HostReply) {
        val current = server ?: return
        guarded { current.sendResponse(device, requestId, reply.status, offset, reply.value?.toByteArray()) }
    }

    /** 跑一次系统调用，接住权限被收回、蓝牙刚被关、参数不合法这几种异常；出错返回 null。 */
    private inline fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 用什么占住一台设备的链路，见 [holdOf]。 */
    private enum class Hold { NONE, SERVER, CLIENT }

    /**
     * 怎么占住这台设备的链路（[Round.arrived]）。由 server 去占时，走经典蓝牙还是低功耗由系统按设备类型挑：
     * 只支持经典的走经典；两种都支持的（两台手机互相配对过就是）在 Android 15 及更早也走经典，占不到对方连上来的
     * 低功耗链路，反而会另外连出去一条。后一种改由一个客户端去占，客户端可以指定走低功耗。
     */
    private fun holdOf(device: BluetoothDevice): Hold = when (guarded { device.type }) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> Hold.NONE
        BluetoothDevice.DEVICE_TYPE_DUAL -> if (Build.VERSION.SDK_INT >= 36) Hold.SERVER else Hold.CLIENT
        else -> Hold.SERVER
    }

    /**
     * 替 server 占着一条低功耗链路的客户端（[Hold.CLIENT]）。只在主线程上用。
     *
     * 占上了再放手，链路才断得掉；而系统要过几毫秒才占上，在那之前就关掉，有的版本干脆不占了，有的照样会去占。
     * 所以 [drop] 早了的，等系统来了消息再关。
     */
    private inner class LinkClient(device: BluetoothDevice) : BluetoothGattCallback() {
        /** 系统来过消息：占上了，或者没占成。 */
        private var settled = false
        private var dropped = false
        private val gatt = guarded { device.connectGatt(app, false, this, BluetoothDevice.TRANSPORT_LE) }

        /** @param gone 链路已经断了，不用等占上。 */
        fun drop(gone: Boolean = false) {
            dropped = true
            if (!settled && !gone) return
            guarded { gatt?.disconnect() }
            guarded { gatt?.close() }
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            main.post {
                settled = true
                if (dropped) drop()
            }
        }
    }

    /** 开着的一轮：系统的回调、连上来的设备，和停下时怎么收尾。停下以后外面就不管它了，由它自己做完。 */
    private inner class Round(known: Set<String>) : BluetoothGattServerCallback() {
        var server: BluetoothGattServer? = null
        private val guests = HostGuests<BluetoothDevice>(known)

        private val clients = HashMap<String, LinkClient>()
        private val timeout = Runnable { finish() }

        fun opened() = guests.opened()

        /**
         * 停：断开连上来的设备。都断了就关 server，等够 [LEAVE_MILLIS] 还没断完也关。
         * 没有人连着了也等 [ARRIVING_MILLIS] 再关：可能有一台刚连上来，消息还在路上，server 关了就断不掉它了。
         */
        fun leave() {
            turns.closing(this)
            guests.leave().forEach { cut(it) }
            finishLater()
        }

        /** 每断开一台、又来一台，都从头等。 */
        private fun finishLater() {
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, if (guests.gone) ARRIVING_MILLIS else LEAVE_MILLIS)
        }

        private fun finish() {
            server?.let { current ->
                guarded { current.clearServices() }
                guarded { current.close() }
            }
            server = null
            turns.closed(this)
        }

        /**
         * 对方连过来的链路，系统不算这个 server 在用，之后叫它断开也不断；所以先占住，停的时候才断得掉。
         * 链路本来就在，占住不会多一次回调，断了以后也不会自己连回去。
         */
        private fun arrived(device: BluetoothDevice) {
            val hold = holdOf(device)
            if (hold == Hold.NONE || !guests.arrived(device.address, device)) return
            if (hold == Hold.CLIENT) {
                clients[device.address] = LinkClient(device)
            } else {
                guarded { server?.connect(device, false) }
            }
            // 停下的那一刻刚好连上来的，也让它走
            if (guests.leaving) {
                cut(device)
                finishLater()
            }
        }

        private fun left(device: BluetoothDevice) {
            if (!guests.left(device.address)) return
            // 占的时候它要是刚好断了，系统会改成主动去连它：撤掉
            cut(device, gone = true)
            if (guests.gone) finishLater()
        }

        /** 放手，让它断开。[gone] 是已经断了。 */
        private fun cut(device: BluetoothDevice, gone: Boolean = false) {
            // 还没登记好的要等一会儿才放得了手，先留着：它要是先断了，就不用再等
            val client = if (gone) clients.remove(device.address) else clients[device.address]
            if (client != null) client.drop(gone) else guarded { server?.cancelConnection(device) }
        }

        private fun onMain(block: (GattHostTable) -> Unit) {
            main.post { if (round === this) table?.let(block) }
        }

        private fun key(t: GattHostTable, ch: BluetoothGattCharacteristic?): HostKey? =
            ch?.let { byObject[it] ?: t.find(it.service?.uuid, it.uuid) }

        override fun onServiceAdded(status: Int, service: BluetoothGattService?) = onMain {
            if (mutableState.value == HostState.Opening) {
                if (status == BluetoothGatt.GATT_SUCCESS) addNext() else fail()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val d = device ?: return
            // 停下以后也要听：关 server 之前等的就是断开的消息
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    arrived(d)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    left(d)
                }
            }
            onMain { t ->
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (!guests.wasHere(d.address)) t.connected(d.address)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    t.disconnected(d.address)
                    queue.drop(d.address)
                }
                sync()
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice?, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic?) {
            val d = device ?: return
            onMain { t ->
                respond(d, requestId, offset, t.read(d.address, key(t, characteristic), offset))
                sync()
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val d = device ?: return
            val data = BleBytes(value ?: ByteArray(0))
            onMain { t ->
                val reply = t.write(d.address, key(t, characteristic), data, offset, preparedWrite)
                if (responseNeeded) respond(d, requestId, offset, reply)
                sync()
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice?, requestId: Int, execute: Boolean) {
            val d = device ?: return
            onMain { t ->
                respond(d, requestId, 0, t.execute(d.address, execute))
                sync()
            }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice?, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor?) {
            val d = device ?: return
            onMain { t -> respond(d, requestId, offset, t.subscription(d.address, key(t, descriptor?.characteristic), offset)) }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            descriptor: BluetoothGattDescriptor?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val d = device ?: return
            val data = BleBytes(value ?: ByteArray(0))
            onMain { t ->
                val reply = t.subscribe(d.address, key(t, descriptor?.characteristic), data)
                if (responseNeeded) respond(d, requestId, offset, reply)
                sync()
            }
        }

        override fun onNotificationSent(device: BluetoothDevice?, status: Int) {
            val address = device?.address ?: return
            onMain { queue.sent(address, SystemClock.elapsedRealtime())?.let(::send) }
        }
    }

    private companion object {
        /** 客户端特征配置描述符：对方往里写来订阅。 */
        val CCCD = uuid16(0x2902)

        /** 停下时最多等这么久。没人再用这条链路以后，系统还要过 1 秒才真去断，断开的消息随后就到。 */
        const val LEAVE_MILLIS = 2_000L
        const val ARRIVING_MILLIS = 100L

        /** 全应用共用，见 [HostTurns]。 */
        val turns = HostTurns()
    }
}
