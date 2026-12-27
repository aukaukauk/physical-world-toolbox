package dev.toolbox.core.bleperipheral

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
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
 * 每次打开换一个代号，关掉以后迟到的旧回调直接丢掉。系统一次只收一个服务，前一个加好了（`onServiceAdded`）才加下一个。
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleGattHost(context: Context) : GattHost {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow<HostState>(HostState.Closed)
    override val state: StateFlow<HostState> = mutableState.asStateFlow()

    // 以下字段只在主线程上读写
    private var server: BluetoothGattServer? = null
    private var table: GattHostTable? = null
    private var generation = 0
    private val pending = ArrayDeque<BluetoothGattService>()
    private val byKey = HashMap<HostKey, BluetoothGattCharacteristic>()
    private val byObject = IdentityHashMap<BluetoothGattCharacteristic, HostKey>()
    private val queue = NotifyQueue()

    override fun open(services: List<HostService>) {
        close()
        generation++
        mutableState.value = HostState.Opening
        val manager = app.getSystemService(BluetoothManager::class.java)
        val known = guarded { manager?.getConnectedDevices(BluetoothProfile.GATT)?.map { it.address }?.toSet() }.orEmpty()
        val opened = guarded { manager?.openGattServer(app, Callback(generation)) }
        if (opened == null) {
            fail()
            return
        }
        server = opened
        table = GattHostTable(services, known)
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
        generation++
        val current = server
        server = null
        table = null
        pending.clear()
        byKey.clear()
        byObject.clear()
        queue.clear()
        if (current != null) {
            guarded { current.clearServices() }
            guarded { current.close() }
        }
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

    private inner class Callback(private val gen: Int) : BluetoothGattServerCallback() {
        private fun onMain(block: (GattHostTable) -> Unit) {
            main.post { if (gen == generation) table?.let(block) }
        }

        private fun key(t: GattHostTable, ch: BluetoothGattCharacteristic?): HostKey? =
            ch?.let { byObject[it] ?: t.find(it.service?.uuid, it.uuid) }

        override fun onServiceAdded(status: Int, service: BluetoothGattService?) = onMain {
            if (mutableState.value == HostState.Opening) {
                if (status == BluetoothGatt.GATT_SUCCESS) addNext() else fail()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val address = device?.address ?: return
            onMain { t ->
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    t.connected(address)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    t.disconnected(address)
                    queue.drop(address)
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
    }
}
