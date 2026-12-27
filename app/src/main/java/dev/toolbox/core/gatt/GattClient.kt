package dev.toolbox.core.gatt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 调用方先取得 [gattPermissions]。一个实例管理一次前台连接，断开后使用新实例重新发现。 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class GattClient(context: Context, private val address: String) : GattLink {
    private val app = context.applicationContext
    private val guard = Any()
    private val connectMutex = Mutex()
    private val mtuMutex = Mutex()
    private val queue = GattQueue { release(null, "请求超时或取消，连接已释放") }
    private val mutableState = MutableStateFlow<GattConnectionState>(GattConnectionState.Disconnected(null, null))
    override val state: StateFlow<GattConnectionState> = mutableState.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var closed = false
    private var discovered: List<GattServiceInfo>? = null
    private var negotiatedMtu = 23
    private var mtuReported = false
    override val mtu: Int get() = synchronized(guard) { negotiatedMtu }

    private val mutablePhy = MutableStateFlow<GattPhy?>(null)
    override val phy: StateFlow<GattPhy?> = mutablePhy.asStateFlow()
    override val phyOptions: List<GattPhy> by lazy {
        val adapter = adapter()
        buildList {
            add(GattPhy.LE_1M)
            if (runCatching { adapter?.isLe2MPhySupported }.getOrNull() == true) add(GattPhy.LE_2M)
            if (runCatching { adapter?.isLeCodedPhySupported }.getOrNull() == true) add(GattPhy.CODED)
        }
    }

    private val subscriptions = GattSubscriptions(::configureSubscription) { failure ->
        release(null, failure.message ?: "停用订阅失败")
    }
    private val cccd = uuid16(0x2902)

    override suspend fun connect(): List<GattServiceInfo> = connectMutex.withLock {
        synchronized(guard) {
            check(!closed) { "连接已经释放" }
            discovered?.let { return@withLock it }
            mutableState.value = GattConnectionState.Connecting
        }
        try {
            queue.execute(GattOperation(GattAction.CONNECT), 15000) {
                synchronized(guard) {
                    check(!closed) { "连接已经释放" }
                    val adapter = adapter() ?: throw IOException("设备不支持蓝牙")
                    gatt = adapter.getRemoteDevice(address).connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE)
                    gatt != null
                }
            }
            synchronized(guard) { if (!closed) mutableState.value = GattConnectionState.Discovering }
            // 属性多、连接间隔长的外设发现服务常要好几秒，和建立连接用同一个上限
            queue.execute(GattOperation(GattAction.DISCOVER), 15000) { link().discoverServices() }
            synchronized(guard) {
                val snapshot = link().services.map { service ->
                    GattServiceInfo(service.uuid, service.type == BluetoothGattService.SERVICE_TYPE_PRIMARY,
                        service.characteristics.map { ch ->
                            GattCharacteristicInfo(ch.uuid, ch.properties, ch.descriptors.map { it.uuid }, ch.instanceId)
                        })
                }
                discovered = snapshot
                mutableState.value = GattConnectionState.Connected
                snapshot
            }
        } catch (failure: Exception) {
            release(null, failure.message ?: "连接或发现服务失败")
            throw failure
        }
    }

    override suspend fun read(service: UUID, characteristic: UUID, timeoutMs: Long, instance: Int?): ByteArray {
        val ch = lookup(link(), service, characteristic, instance)
        return queue.execute(GattOperation(GattAction.READ, ch.target()), timeoutMs) {
            require(ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) { "特征不支持读取" }
            link().readCharacteristic(ch)
        }.value
    }

    override suspend fun write(
        service: UUID,
        characteristic: UUID,
        value: ByteArray,
        withResponse: Boolean,
        timeoutMs: Long,
        instance: Int?,
    ) {
        val ch = lookup(link(), service, characteristic, instance)
        val bytes = value.copyOf()
        queue.execute(GattOperation(GattAction.WRITE, ch.target()), timeoutMs) {
            val current = link()
            val property = if (withResponse) BluetoothGattCharacteristic.PROPERTY_WRITE else BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
            require(ch.properties and property != 0) { "特征不支持所选写入方式" }
            require(bytes.size <= 512 && (withResponse || bytes.size <= mtu - 3)) { "写入数据超过属性或当前 MTU 的容量" }
            val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            if (Build.VERSION.SDK_INT >= 33) {
                current.writeCharacteristic(ch, bytes, type) == BluetoothStatusCodes.SUCCESS
            } else {
                ch.writeType = type
                ch.value = bytes
                current.writeCharacteristic(ch)
            }
        }
    }

    override fun notifications(service: UUID, characteristic: UUID, instance: Int?, onActive: () -> Unit): Flow<ByteArray> = flow {
        emitAll(subscriptions.values(lookup(link(), service, characteristic, instance).target(), onActive))
    }

    override suspend fun readDescriptor(service: UUID, characteristic: UUID, descriptor: UUID, timeoutMs: Long, instance: Int?): ByteArray {
        val ch = lookup(link(), service, characteristic, instance)
        return queue.execute(GattOperation(GattAction.DESCRIPTOR_READ, ch.target(), descriptor), timeoutMs) {
            val d = ch.descriptors.singleOrNull { it.uuid == descriptor } ?: throw IOException("找不到唯一匹配的描述符")
            link().readDescriptor(d)
        }.value
    }

    override suspend fun readRssi(): Int =
        queue.execute(GattOperation(GattAction.RSSI)) { link().readRemoteRssi() }.rssi

    // PHY 不是 GATT 请求，不进队列：对方不理会时也不会因为超时把连接放掉
    override fun refreshPhy() {
        synchronized(guard) { gatt }?.let { runCatching { it.readPhy() } }
    }

    override fun requestPhy(target: GattPhy) {
        val current = synchronized(guard) { gatt } ?: return
        runCatching { current.setPreferredPhy(target.mask, target.mask, BluetoothDevice.PHY_OPTION_NO_PREFERRED) }
    }

    override fun bond(): GattBond = when (runCatching { device()?.bondState }.getOrNull()) {
        BluetoothDevice.BOND_BONDED -> GattBond.PAIRED
        BluetoothDevice.BOND_BONDING -> GattBond.PAIRING
        else -> GattBond.NONE
    }

    override fun pair(): Boolean = runCatching { device()?.createBond() }.getOrNull() == true

    private suspend fun configureSubscription(target: Attribute, enable: Boolean) {
        val current = link()
        val ch = lookup(current, target.service, target.characteristic, target.instance)
        val bytes = cccdValue(ch.properties, enable)
        val descriptor = ch.getDescriptor(cccd) ?: throw IOException("特征缺少客户端配置描述符")
        var localEnabled = false
        try {
            queue.execute(GattOperation(GattAction.CCCD, target)) {
                if (enable) {
                    if (!current.setCharacteristicNotification(ch, true)) throw IOException("系统未能启用本地通知")
                    localEnabled = true
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    current.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
                } else {
                    descriptor.value = bytes
                    current.writeDescriptor(descriptor)
                }
            }
        } catch (failure: Exception) {
            if (localEnabled && active(current)) {
                // 外设没有确认启用，撤回本机注册；其他特征的订阅仍有效。
                try {
                    if (!current.setCharacteristicNotification(ch, false)) release(null, "回滚本地订阅失败")
                } catch (_: SecurityException) {
                    release(null, "系统已撤销蓝牙连接权限")
                }
            }
            throw failure
        }
        if (!enable && !current.setCharacteristicNotification(ch, false)) throw IOException("系统未能停用本地通知")
    }

    override suspend fun requestMtu(mtu: Int): Int = mtuMutex.withLock {
        require(mtu in 23..517) { "MTU 必须在 23 到 517 之间" }
        synchronized(guard) {
            check(discovered != null) { "尚未连接并发现服务" }
            // Android 14 起同一 ACL 连接只处理第一次 MTU 协商，后续返回已知的实际值。
            if (mtu == negotiatedMtu || (Build.VERSION.SDK_INT >= 34 && mtuReported)) return@withLock negotiatedMtu
        }
        queue.execute(GattOperation(GattAction.MTU)) { link().requestMtu(mtu) }.mtu
    }

    override fun close() = release(null, "连接已关闭")

    private fun link(): BluetoothGatt = synchronized(guard) { gatt ?: throw IOException("蓝牙连接不可用") }

    private fun adapter() = app.getSystemService(BluetoothManager::class.java)?.adapter

    private fun device(): BluetoothDevice? = adapter()?.getRemoteDevice(address)

    private fun lookup(current: BluetoothGatt, service: UUID, characteristic: UUID, instance: Int?): BluetoothGattCharacteristic {
        synchronized(guard) { check(discovered != null && current === gatt) { "尚未连接并发现服务" } }
        // 重复的 UUID 靠实例号分；没给实例号时两个 UUID 无法唯一定位，避免误写另一个。
        return current.services.filter { it.uuid == service }.flatMap { it.characteristics }
            .singleOrNull { it.uuid == characteristic && (instance == null || it.instanceId == instance) }
            ?: throw IOException("找不到唯一匹配的特征")
    }

    private fun release(status: Int?, reason: String) {
        val current = synchronized(guard) {
            if (closed) return
            closed = true
            discovered = null
            negotiatedMtu = 23
            mutableState.value = GattConnectionState.Disconnected(status, reason)
            val previous = gatt
            gatt = null
            queue.close(reason)
            subscriptions.close(reason)
            previous
        }
        try {
            current?.disconnect()
        } catch (_: SecurityException) {
            // 用户可在会话中撤销权限，仍需尝试释放本地句柄。
        } finally {
            try { current?.close() } catch (_: SecurityException) { /* 系统已撤销连接权限。 */ }
        }
    }

    private fun active(current: BluetoothGatt) = synchronized(guard) { !closed && gatt === current }
    private fun BluetoothGattCharacteristic.target() = Attribute(service.uuid, uuid, instanceId)

    private fun changed(current: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
        if (active(current)) subscriptions.changed(ch.target(), value)
    }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (!active(gatt)) return
            if (status != 0 || newState == BluetoothProfile.STATE_DISCONNECTED) {
                release(status, if (status == 0) "外设已断开连接" else statusReason(status))
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                queue.complete(GattOperation(GattAction.CONNECT), GattReply(status))
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (active(gatt)) queue.complete(GattOperation(GattAction.DISCOVER), GattReply(status))
        }

        override fun onPhyRead(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) = onPhyUpdate(gatt, txPhy, rxPhy, status)

        override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            if (active(gatt) && status == 0) mutablePhy.value = GattPhy.of(rxPhy)
        }

        override fun onServiceChanged(gatt: BluetoothGatt) {
            if (active(gatt)) release(null, "外设服务已变更，请重新连接")
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (active(gatt)) queue.complete(GattOperation(GattAction.READ, ch.target()), GattReply(status, value.copyOf()))
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            // 旧系统通过特征对象交付数据，在回调返回前复制。
            if (active(gatt)) queue.complete(GattOperation(GattAction.READ, ch.target()), GattReply(status, ch.value?.copyOf() ?: byteArrayOf()))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (active(gatt)) queue.complete(GattOperation(GattAction.WRITE, ch.target()), GattReply(status))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == cccd && active(gatt)) {
                queue.complete(GattOperation(GattAction.CCCD, descriptor.characteristic.target()), GattReply(status))
            }
        }

        override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int, value: ByteArray) {
            if (active(gatt)) {
                val op = GattOperation(GattAction.DESCRIPTOR_READ, descriptor.characteristic.target(), descriptor.uuid)
                queue.complete(op, GattReply(status, value.copyOf()))
            }
        }

        override fun onDescriptorRead(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            // 旧系统通过描述符对象交付数据，在回调返回前复制。
            if (active(gatt)) {
                val op = GattOperation(GattAction.DESCRIPTOR_READ, descriptor.characteristic.target(), descriptor.uuid)
                queue.complete(op, GattReply(status, descriptor.value?.copyOf() ?: byteArrayOf()))
            }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (active(gatt)) queue.complete(GattOperation(GattAction.RSSI), GattReply(status, rssi = rssi))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) =
            changed(gatt, ch, value)

        override fun onCharacteristicChanged(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) =
            changed(gatt, ch, ch.value ?: byteArrayOf())

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            synchronized(guard) {
                if (!active(gatt)) return
                if (status == 0) {
                    negotiatedMtu = mtu
                    mtuReported = true
                }
            }
            queue.complete(GattOperation(GattAction.MTU), GattReply(status, mtu = mtu))
        }
    }
}
