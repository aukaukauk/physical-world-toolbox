package dev.toolbox.feature.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 页面和系统 HID 设备服务之间的接口；测试里换成假的。除 [send] 外都在主线程上调。 */
interface HidPort {
    /** 系统回调转成的事件，在主线程上发出。没有订阅者时发出的事件会丢掉，所以要先订阅再 [open]。 */
    val events: Flow<HidEvent>

    /** 向系统要 HID 设备代理；当场就要不到时返回 false。拿到后发 [HidEvent.ProxyReady]。已经要过时直接返回 true。 */
    fun open(): Boolean

    /** 注册成一套键盘 + 鼠标 + 多媒体键；系统当场拒绝时返回 false。结果另由 [HidEvent.AppStatus] 回来。 */
    fun register(): Boolean

    /** 配对过的经典或双模设备。每台都要问系统好几次；可以在任何线程上调。 */
    fun bonded(): List<HidHost>

    /** 主动连一台配对过的主机；当场失败返回 false。 */
    fun connect(address: String): Boolean

    /** 给当前连着的主机发一条输入报告。可以在任何线程上调。 */
    fun send(id: Int, data: ByteArray): Boolean

    fun unregister()

    /** 注销并交还代理。 */
    fun close()

    /** 本机的蓝牙名；读不到为 null。 */
    fun localName(): String?
}

/**
 * 系统 HID 设备服务（`BluetoothHidDevice`，API 28）的封装。调用方先过权限闸门（`AppPermission.BLUETOOTH_PERIPHERAL`），
 * 这里所有系统调用都接住 `SecurityException`（权限中途被收回）、`IllegalStateException`（蓝牙刚被关）、`IllegalArgumentException`。
 *
 * 系统的规矩（SDK 文档）：同一时间只有一个应用能注册；注册期间系统自己的 HID 主机服务停用（本机连着的蓝牙键盘鼠标会断开）；
 * 应用不在前台会被自动注销。回调走主线程（`context.mainExecutor`）。
 */
@SuppressLint("MissingPermission")
class HidLink(
    context: Context,
    private val adapter: () -> BluetoothAdapter?,
) : HidPort {
    private val app = context.applicationContext
    private val mutableEvents = MutableSharedFlow<HidEvent>(extraBufferCapacity = 64)
    override val events: Flow<HidEvent> = mutableEvents.asSharedFlow()

    // 能用的代理和连着的主机：回调在主线程上写，发报告在后台线程上读
    @Volatile private var hid: BluetoothHidDevice? = null

    @Volatile private var host: BluetoothDevice? = null

    // 以下只在主线程上读写
    private var listener: BluetoothProfile.ServiceListener? = null

    /** 系统给过的代理对象，断开后也留着：交还（closeProfileProxy）要用它。 */
    private var proxy: BluetoothHidDevice? = null

    /** 每次注册换一个回调，旧回调迟到的事件不再算数。 */
    private var callback: Callback? = null

    override fun open(): Boolean {
        // 同一个监听器在蓝牙关了再开以后，系统会自己重新连上代理，不用再要一次
        if (listener != null) return true
        val bt = adapter() ?: return false
        val l = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val device = proxy as? BluetoothHidDevice ?: return
                if (listener !== this) {
                    // 已经交还过（等太久判成不支持，或页面已离开）才迟到的代理：交还它，不留绑定
                    guarded(Unit) { adapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, device) }
                    return
                }
                this@HidLink.proxy = device
                hid = device
                mutableEvents.tryEmit(HidEvent.ProxyReady)
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile != BluetoothProfile.HID_DEVICE || listener !== this) return
                // 蓝牙被关时系统断开代理，注册随之作废
                hid = null
                host = null
                callback = null
                mutableEvents.tryEmit(HidEvent.ProxyLost)
            }
        }
        listener = l
        val ok = guarded(false) { bt.getProfileProxy(app, l, BluetoothProfile.HID_DEVICE) }
        if (!ok) listener = null
        return ok
    }

    override fun register(): Boolean {
        val device = hid ?: return false
        val sdp = BluetoothHidDeviceAppSdpSettings(
            SDP_NAME,
            SDP_DESCRIPTION,
            SDP_PROVIDER,
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HID_DESCRIPTOR,
        )
        val cb = Callback()
        callback = cb
        val ok = guarded(false) { device.registerApp(sdp, null, null, app.mainExecutor, cb) }
        if (!ok) callback = null
        return ok
    }

    override fun bonded(): List<HidHost> {
        val bt = adapter() ?: return emptyList()
        val devices = guarded(emptySet<BluetoothDevice>()) { bt.bondedDevices.orEmpty() }
        return devices
            // 只认经典或双模的：纯低功耗设备当不了 HID 主机
            .filter { guarded(BluetoothDevice.DEVICE_TYPE_UNKNOWN) { it.type } != BluetoothDevice.DEVICE_TYPE_LE }
            .map { HidHost(nameOf(it), it.address, hostKind(guarded(null) { it.bluetoothClass?.majorDeviceClass })) }
            .let(::sortHosts)
    }

    override fun connect(address: String): Boolean {
        val device = hid ?: return false
        val bt = adapter() ?: return false
        return guarded(false) { device.connect(bt.getRemoteDevice(address)) }
    }

    override fun send(id: Int, data: ByteArray): Boolean {
        val device = hid ?: return false
        val target = host ?: guarded(null) { device.connectedDevices.firstOrNull() } ?: return false
        return guarded(false) { device.sendReport(target, id, data) }
    }

    override fun unregister() {
        val device = hid ?: return
        if (callback == null) return
        // 先换掉回调：自己注销引起的「已注销」不再当成被系统收回
        callback = null
        host = null
        guarded(false) { device.unregisterApp() }
    }

    override fun close() {
        unregister()
        val device = proxy
        hid = null
        proxy = null
        listener = null
        if (device != null) guarded(Unit) { adapter()?.closeProfileProxy(BluetoothProfile.HID_DEVICE, device) }
    }

    override fun localName(): String? = guarded(null) { adapter()?.name?.takeIf { it.isNotBlank() } }

    private fun nameOf(device: BluetoothDevice): String? = guarded(null) { device.name?.takeIf { it.isNotBlank() } }

    private inner class Callback : BluetoothHidDevice.Callback() {
        private val current: Boolean get() = callback === this

        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (!current) return
            mutableEvents.tryEmit(HidEvent.AppStatus(registered))
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (!current) return
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> host = device
                BluetoothProfile.STATE_DISCONNECTED -> if (host?.address == device.address) host = null
            }
            mutableEvents.tryEmit(HidEvent.Host(nameOf(device), device.address, state))
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val proxy = hid ?: return
            // 主机来问当前状态：回一条全零（没按键、不动）；不认识的报告编号回错
            val reply = idleReport(id.toInt())
            guarded(false) {
                if (reply != null) {
                    proxy.replyReport(device, type, id, reply)
                } else {
                    proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
                }
            }
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray?) {
            // 描述符里没有输出报告（键盘灯），主机发来的一概应答成功、不处理
            val proxy = hid ?: return
            guarded(false) { proxy.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS) }
        }

        override fun onVirtualCableUnplug(device: BluetoothDevice) {
            if (!current) return
            if (host?.address == device.address) host = null
            mutableEvents.tryEmit(HidEvent.Host(nameOf(device), device.address, HostState.DISCONNECTED))
        }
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
        // 注册时交给系统的服务描述（SDP），各不超过 50 字节
        const val SDP_NAME = "Toolbox HID"
        const val SDP_DESCRIPTION = "Keyboard, mouse and media keys"
        const val SDP_PROVIDER = "dev.toolbox"
    }
}
