package dev.toolbox.feature.blesensor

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
import dev.toolbox.core.gatt.shortOrNull
import dev.toolbox.core.gatt.uuid16
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** GATT 服务端的状态。 */
sealed interface ServerState {
    data object Closed : ServerState

    /** 已经交给系统加服务，还没回话。 */
    data object Opening : ServerState

    /** 服务加好了。[readers] 是读过或订阅过的设备地址（完整地址，界面上只显示末两段）。 */
    data class Open(val readers: List<String> = emptyList()) : ServerState

    /** 没开起来（拿不到服务端、加服务失败、没有权限）。 */
    data object Failed : ServerState
}

/** BLE 传感器的 GATT 服务端。页面的 ViewModel 持有，测试里换假的。所有方法在主线程上调。 */
interface SensorServer {
    val state: StateFlow<ServerState>

    /** 开服务端、加环境传感服务；本机有哪个传感器就加哪个特征。已开着时先关掉旧的。 */
    fun open(hasPressure: Boolean, hasLight: Boolean)

    /** 换上第 [tick] 秒的读数，并给订阅了的设备发通知。没开着时什么也不做。 */
    fun publish(pressureHpa: Double?, lux: Double?, tick: Long)

    /** 关掉。可以重复调用。 */
    fun close()
}

/**
 * 用 `BluetoothManager.openGattServer` 开一个环境传感服务（0x181A）。调用方先过权限闸门
 * （[dev.toolbox.core.permission.AppPermission.BLUETOOTH_PERIPHERAL]，Android 12 起含 `BLUETOOTH_CONNECT`）。
 *
 * 系统回调在 Binder 线程上，一律转到主线程再动状态；每个回调只做「查表 → 回一条响应」，表在 [SensorGattTable]。
 * 每次打开换一个代号，关掉以后迟到的旧回调直接丢掉。系统调用全部接住 `SecurityException`（权限中途被收回）、
 * `IllegalStateException`（蓝牙刚被关）、`IllegalArgumentException`。
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class SensorGattServer(context: Context) : SensorServer {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow<ServerState>(ServerState.Closed)
    override val state: StateFlow<ServerState> = mutableState.asStateFlow()

    // 以下字段只在主线程上读写
    private var server: BluetoothGattServer? = null
    private var table: SensorGattTable? = null
    private var generation = 0
    private val characteristics = HashMap<Int, BluetoothGattCharacteristic>()

    override fun open(hasPressure: Boolean, hasLight: Boolean) {
        close()
        generation++
        val gen = generation
        mutableState.value = ServerState.Opening
        val manager = app.getSystemService(BluetoothManager::class.java)
        val opened = guarded { manager?.openGattServer(app, Callback(gen)) }
        if (opened == null) {
            fail()
            return
        }
        server = opened
        table = SensorGattTable(hasPressure, hasLight)
        val service = BluetoothGattService(uuid16(SensorGattIds.ENVIRONMENTAL_SENSING), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        if (hasPressure) service.addCharacteristic(characteristic(SensorGattIds.PRESSURE, withFormat = false))
        if (hasLight) service.addCharacteristic(characteristic(SensorGattIds.ILLUMINANCE, withFormat = true))
        if (guarded { opened.addService(service) } != true) fail()
    }

    override fun publish(pressureHpa: Double?, lux: Double?, tick: Long) {
        val current = server ?: return
        val t = table ?: return
        if (mutableState.value !is ServerState.Open) return
        t.setReadings(pressureHpa, lux)
        for (n in t.notifications(tick)) {
            val ch = characteristics[n.characteristic] ?: continue
            val device = guarded { device(n.address) } ?: continue
            // 发失败就丢掉这一次，下一轮再发新的
            guarded {
                if (Build.VERSION.SDK_INT >= 33) {
                    current.notifyCharacteristicChanged(device, ch, false, n.value)
                } else {
                    ch.value = n.value
                    current.notifyCharacteristicChanged(device, ch, false)
                }
            }
        }
    }

    override fun close() {
        generation++
        val current = server
        server = null
        table = null
        characteristics.clear()
        if (current != null) {
            guarded { current.clearServices() }
            guarded { current.close() }
        }
        mutableState.value = ServerState.Closed
    }

    private fun fail() {
        val current = server
        server = null
        table = null
        characteristics.clear()
        if (current != null) guarded { current.close() }
        generation++
        mutableState.value = ServerState.Failed
    }

    private fun characteristic(id: Int, withFormat: Boolean): BluetoothGattCharacteristic {
        val ch = BluetoothGattCharacteristic(
            uuid16(id),
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        ch.addDescriptor(
            BluetoothGattDescriptor(
                uuid16(SensorGattIds.CCCD),
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        if (withFormat) {
            ch.addDescriptor(BluetoothGattDescriptor(uuid16(SensorGattIds.PRESENTATION_FORMAT), BluetoothGattDescriptor.PERMISSION_READ))
        }
        characteristics[id] = ch
        return ch
    }

    private fun device(address: String): BluetoothDevice? =
        app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)

    /** 表变了以后把读数设备列表同步到状态。 */
    private fun syncReaders() {
        val t = table ?: return
        val current = mutableState.value
        if (current is ServerState.Open && current.readers != t.readers) mutableState.value = ServerState.Open(t.readers)
    }

    private fun respond(device: BluetoothDevice, requestId: Int, offset: Int, reply: GattReply) {
        val current = server ?: return
        guarded { current.sendResponse(device, requestId, reply.status, offset, reply.value) }
    }

    /** 跑一次系统调用，接住它会抛的几种异常；出错返回 null。 */
    private inline fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 带着打开时的代号；关掉或重开以后到达的旧回调在主线程上被丢掉。 */
    private inner class Callback(private val gen: Int) : BluetoothGattServerCallback() {
        private fun onMain(block: (SensorGattTable) -> Unit) {
            main.post {
                if (gen != generation) return@post
                val t = table ?: return@post
                block(t)
            }
        }

        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            main.post {
                if (gen != generation || mutableState.value != ServerState.Opening) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) mutableState.value = ServerState.Open() else fail()
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val address = device?.address ?: return
            if (newState != BluetoothProfile.STATE_DISCONNECTED) return
            onMain { t ->
                t.disconnected(address)
                syncReaders()
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice?, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic?) {
            val d = device ?: return
            val id = characteristic?.uuid?.shortOrNull() ?: -1
            onMain { t ->
                respond(d, requestId, offset, t.read(d.address, id, offset))
                syncReaders()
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
            if (!responseNeeded) return
            onMain { t -> respond(d, requestId, offset, t.writeCharacteristic()) }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice?, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor?) {
            val d = device ?: return
            val ch = descriptor?.characteristic?.uuid?.shortOrNull() ?: -1
            val id = descriptor?.uuid?.shortOrNull() ?: -1
            onMain { t -> respond(d, requestId, offset, t.readDescriptor(d.address, ch, id, offset)) }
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
            val ch = descriptor?.characteristic?.uuid?.shortOrNull() ?: -1
            val id = descriptor?.uuid?.shortOrNull() ?: -1
            val bytes = value?.copyOf()
            onMain { t ->
                val reply = t.writeDescriptor(d.address, ch, id, bytes, preparedWrite)
                // 不要回应的写（Write Command）也照样记下订阅，只是不回
                if (responseNeeded) respond(d, requestId, offset, reply)
                syncReaders()
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice?, requestId: Int, execute: Boolean) {
            val d = device ?: return
            // 长写一律不支持，这里只是把对方的执行请求回掉，免得它一直等
            onMain { respond(d, requestId, 0, GattReply.error(GattStatus.REQUEST_NOT_SUPPORTED)) }
        }
    }
}
