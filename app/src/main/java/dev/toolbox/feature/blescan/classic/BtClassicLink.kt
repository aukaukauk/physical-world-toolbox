package dev.toolbox.feature.blescan.classic

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.toolbox.core.permission.AppPermission
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/** 系统报来的事。 */
sealed interface BtEvent {
    /** 发现里见到一台设备；同一台一轮里可能报好几次。 */
    data class Found(val device: BtSighting) : BtEvent

    /** 一轮发现开始了。 */
    data object DiscoveryStarted : BtEvent

    /** 一轮发现结束了（跑满约 12 秒，或者被取消）。 */
    data object DiscoveryFinished : BtEvent

    /** 蓝牙开关变了。 */
    data class Adapter(val on: Boolean) : BtEvent

    /** 发现之后系统又问到了设备名。 */
    data class Name(val address: String, val name: String) : BtEvent

    /** 一台设备的服务 UUID 查回来了。 */
    data class Uuids(val address: String, val uuids: List<String>) : BtEvent

    /** 一台设备的配对状态变了。 */
    data class Bond(val address: String, val bond: BtBond) : BtEvent
}

/** 页面和系统经典蓝牙之间的接口；测试里换成假的。都在主线程上调。 */
interface BtClassicLink {
    /** 系统广播转成的事件。收集期间才接收广播；停止收集时取消发现、注销接收器。先收集再 [start]。 */
    val events: Flow<BtEvent>

    /** 蓝牙开着没有（不需要权限）。 */
    fun bluetoothOn(): Boolean

    /** 开始一轮发现；系统当场拒绝时返回 false。系统已经在发现时直接算开始了。 */
    fun start(): Boolean

    /** 取消正在进行的发现。 */
    fun stop()

    /** 已配对的设备；没有连接权限、蓝牙关着或读不到时为 null。 */
    fun bonded(): List<BtSighting>?

    /** 向一台设备查服务（SDP），结果由 [BtEvent.Uuids] 回来；没有连接权限或系统当场拒绝时返回 false。 */
    fun fetchUuids(address: String): Boolean
}

/**
 * 系统经典蓝牙发现（`BluetoothAdapter.startDiscovery`）的封装。
 *
 * - 调用方先过「附近设备」闸门（Android 11 及以下是精确位置加定位开关）。
 * - 名称、设备类别、信号从发现广播自己带的内容里读，不需要连接权限；类型、配对状态、系统记着的服务 UUID
 *   要连接权限（Android 12 起的 `BLUETOOTH_CONNECT`），没有时不读、留空。
 * - 所有系统调用都接住 `SecurityException`（权限中途被收回）、`IllegalStateException`、`IllegalArgumentException`。
 * - 不连接、不配对任何设备；查服务（[fetchUuids]）只在用户点了才做。
 *
 * @param adapter 取蓝牙适配器；每次现取，蓝牙服务重启后不会握着旧的。
 */
@SuppressLint("MissingPermission") // 页面过了权限闸门才会调到这里；要连接权限的先查 connectGranted()，SecurityException 另外接住
class SystemBtClassicLink(
    context: Context,
    private val adapter: () -> BluetoothAdapter?,
) : BtClassicLink {
    private val app = context.applicationContext

    override val events: Flow<BtEvent> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                parse(intent)?.let { trySend(it) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        // 这些广播是蓝牙服务发的（别的应用发不了，都是受保护的动作），接收器要标成对外可见才收得到
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose {
            stop()
            try {
                app.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // 已经注销过
            }
        }
    }.buffer(Channel.UNLIMITED)

    override fun bluetoothOn(): Boolean = guarded(false) { adapter()?.isEnabled == true }

    override fun start(): Boolean {
        val bt = adapter() ?: return false
        // 系统设置页或别的应用正在发现时不再开一次：广播是全局的，这一轮照样收得到、也照样会报结束
        return guarded(false) { bt.isDiscovering || bt.startDiscovery() }
    }

    override fun stop() {
        val bt = adapter() ?: return
        guarded(false) { bt.isDiscovering && bt.cancelDiscovery() }
    }

    override fun bonded(): List<BtSighting>? {
        if (!connectGranted()) return null
        val bt = adapter() ?: return null
        return guarded(null) {
            if (!bt.isEnabled) null else bt.bondedDevices?.map { sighting(it, name = null, cod = null, rssiDbm = null) }
        }
    }

    override fun fetchUuids(address: String): Boolean {
        if (!connectGranted()) return false
        val bt = adapter() ?: return false
        return guarded(false) { bt.getRemoteDevice(address).fetchUuidsWithSdp() }
    }

    /** 连接权限给了没有。Android 11 及以下没有这项运行时权限（权限表为空），算给了。 */
    private fun connectGranted(): Boolean = AppPermission.BLUETOOTH_CONNECT.manifestPermissions.all {
        ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun parse(intent: Intent): BtEvent? = when (intent.action) {
        BluetoothAdapter.ACTION_DISCOVERY_STARTED -> BtEvent.DiscoveryStarted
        BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> BtEvent.DiscoveryFinished
        BluetoothAdapter.ACTION_STATE_CHANGED ->
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> BtEvent.Adapter(on = true)
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> BtEvent.Adapter(on = false)
                else -> null
            }
        BluetoothDevice.ACTION_FOUND -> deviceOf(intent)?.let { device ->
            val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
            val cls = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
            BtEvent.Found(
                sighting(
                    device,
                    name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME),
                    cod = cls?.let(::codOf),
                    rssiDbm = rssi.takeIf { it != Short.MIN_VALUE.toInt() },
                ),
            )
        }
        BluetoothDevice.ACTION_NAME_CHANGED -> deviceOf(intent)?.let { device ->
            intent.getStringExtra(BluetoothDevice.EXTRA_NAME)?.takeIf { it.isNotBlank() }?.let { BtEvent.Name(device.address, it) }
        }
        BluetoothDevice.ACTION_UUID -> deviceOf(intent)?.let { device ->
            val extra = IntentCompat.getParcelableArrayExtra(intent, BluetoothDevice.EXTRA_UUID, ParcelUuid::class.java)
            // 这次没查到时广播里是空的，退回系统记着的那一份
            val uuids = extra?.mapNotNull { (it as? ParcelUuid)?.uuid?.toString() } ?: cachedUuids(device)
            uuids?.let { BtEvent.Uuids(device.address, it) }
        }
        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> deviceOf(intent)?.let { device ->
            bondOf(intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR))?.let { BtEvent.Bond(device.address, it) }
        }
        else -> null
    }

    private fun deviceOf(intent: Intent): BluetoothDevice? =
        IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    /**
     * 一台设备现在读得到的内容。[name]、[cod]、[rssiDbm] 是广播里带的；广播没带名称、类别而有连接权限时向系统要。
     * 没有连接权限时系统对配对状态一律答「没配对」，所以那几项干脆不读。
     */
    private fun sighting(device: BluetoothDevice, name: String?, cod: Int?, rssiDbm: Int?): BtSighting {
        val connect = connectGranted()
        return BtSighting(
            address = device.address,
            name = name?.takeIf { it.isNotBlank() }
                ?: if (connect) guarded(null) { device.name?.takeIf { it.isNotBlank() } } else null,
            cod = cod ?: if (connect) guarded(null) { device.bluetoothClass?.let(::codOf) } else null,
            rssiDbm = rssiDbm,
            type = if (connect) guarded(null) { typeOf(device.type) } else null,
            bond = if (connect) guarded(null) { bondOf(device.bondState) } else null,
            uuids = if (connect) cachedUuids(device) else null,
        )
    }

    private fun cachedUuids(device: BluetoothDevice): List<String>? =
        if (connectGranted()) guarded(null) { device.uuids?.map { it.uuid.toString() } } else null

    /**
     * 24 位设备类别。`BluetoothClass` 公开的只有主类加子类（[BluetoothClass.getDeviceClass]）和逐个问服务类位
     * （[BluetoothClass.hasService]），这里拼回原值。
     */
    private fun codOf(cls: BluetoothClass): Int {
        var cod = cls.deviceClass and DEVICE_CLASS_MASK
        for (service in BtServiceClass.entries) {
            val mask = 1 shl service.bit
            if (cls.hasService(mask)) cod = cod or mask
        }
        return cod
    }

    private fun typeOf(type: Int): BtType? = when (type) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> BtType.CLASSIC
        BluetoothDevice.DEVICE_TYPE_DUAL -> BtType.DUAL
        BluetoothDevice.DEVICE_TYPE_LE -> BtType.LE
        else -> null
    }

    private fun bondOf(state: Int): BtBond? = when (state) {
        BluetoothDevice.BOND_NONE -> BtBond.NONE
        BluetoothDevice.BOND_BONDING -> BtBond.BONDING
        BluetoothDevice.BOND_BONDED -> BtBond.BONDED
        else -> null
    }

    private inline fun <T> guarded(fallback: T, block: () -> T): T = try {
        block()
    } catch (_: SecurityException) {
        fallback
    } catch (_: IllegalStateException) {
        fallback
    } catch (_: IllegalArgumentException) {
        fallback
    }

    private companion object {
        /** 设备类别里主类加子类占的位（第 2–12 位）。 */
        const val DEVICE_CLASS_MASK = 0x1FFC
    }
}
