package dev.toolbox.feature.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * 和系统 USB 主机服务打交道的部分：列设备、把 `UsbDevice` 转成快照、按设备申请授权、授权后读原始描述符，
 * 以及页面在的时候监听插拔和授权结果的广播。
 *
 * USB 不是运行时权限：每台设备由系统弹窗单独授权（「允许 物理世界工具箱 访问 …」），结果通过我们自己的
 * PendingIntent 广播回来。拔掉再插上要重新授权。
 */
object UsbHost {
    private const val TAG = "UsbHost"

    /** 授权结果广播的 action。只发给本应用（PendingIntent 指定了包名，接收器不导出）。 */
    const val ACTION_PERMISSION = "dev.toolbox.feature.usb.PERMISSION"

    /** 系统列出来的设备，按设备路径排序（同一台设备插拔之前路径不变，列表顺序稳定）。 */
    fun devices(manager: UsbManager): List<UsbDevice> =
        runCatching { manager.deviceList.values.sortedBy { it.deviceName } }
            .onFailure { Log.w(TAG, "deviceList failed", it) }
            .getOrDefault(emptyList())

    /** 授权之前就能拿到的信息。厂商名、产品名是系统枚举时读好的，不用授权；序列号要授权（见 [readDetails]）。 */
    fun snapshot(manager: UsbManager, device: UsbDevice): UsbDeviceSnapshot = UsbDeviceSnapshot(
        name = device.deviceName,
        vendorId = device.vendorId,
        productId = device.productId,
        deviceClass = device.deviceClass,
        deviceSubclass = device.deviceSubclass,
        deviceProtocol = device.deviceProtocol,
        manufacturer = runCatching { device.manufacturerName }.getOrNull()?.trim(),
        product = runCatching { device.productName }.getOrNull()?.trim(),
        version = runCatching { device.version }.getOrNull(),
        configurations = (0 until device.configurationCount).map { i ->
            val c = device.getConfiguration(i)
            UsbConfigInfo(
                id = c.id,
                maxPowerMilliAmps = c.maxPower,
                selfPowered = c.isSelfPowered,
                remoteWakeup = c.isRemoteWakeup,
                interfaceCount = c.interfaceCount,
            )
        },
        interfaces = interfacesOf(device),
        hasPermission = runCatching { manager.hasPermission(device) }.getOrDefault(false),
    )

    /**
     * 第一个配置里的接口（含备用设置）。`UsbDevice.getInterface` 会把所有配置的接口首尾相接，
     * 多配置的设备上会混进别的配置，所以按配置取。
     */
    fun rawInterfaces(device: UsbDevice): List<UsbInterface> =
        if (device.configurationCount > 0) {
            val c = device.getConfiguration(0)
            (0 until c.interfaceCount).map { c.getInterface(it) }
        } else {
            (0 until device.interfaceCount).map { device.getInterface(it) }
        }

    fun interfacesOf(device: UsbDevice): List<UsbInterfaceInfo> = rawInterfaces(device).map { i ->
        UsbInterfaceInfo(
            id = i.id,
            alternateSetting = i.alternateSetting,
            interfaceClass = i.interfaceClass,
            interfaceSubclass = i.interfaceSubclass,
            interfaceProtocol = i.interfaceProtocol,
            name = i.name?.trim()?.takeIf { it.isNotEmpty() },
            endpoints = (0 until i.endpointCount).map { e ->
                val ep = i.getEndpoint(e)
                EndpointDescriptor(ep.address, ep.attributes, ep.maxPacketSize, ep.interval)
            },
        )
    }

    /** 给 [UsbManager.requestPermission] 的 PendingIntent。系统要往里面塞设备和结果，所以必须可变；指定包名，只发给自己。 */
    fun permissionIntent(context: Context): PendingIntent {
        val intent = Intent(ACTION_PERMISSION).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    /**
     * 授权后读一次：打开连接，取原始描述符和序列号，马上关掉。读不到（没授权、设备刚拔掉）时为 null。
     * 会阻塞，别在主线程上调。
     */
    fun readDetails(manager: UsbManager, device: UsbDevice): UsbDetails? {
        val connection = runCatching { manager.openDevice(device) }.getOrNull() ?: return null
        return try {
            val raw = runCatching { connection.rawDescriptors }.getOrNull()
            val serial = runCatching { connection.serial }.getOrNull()
                ?: runCatching { device.serialNumber }.getOrNull()
            UsbDetails(
                serial = serial?.trim()?.takeIf { it.isNotEmpty() },
                descriptors = raw?.takeIf { it.isNotEmpty() }?.let(UsbDescriptorParser::parse),
            )
        } finally {
            runCatching { connection.close() }
        }
    }
}

/**
 * 页面在组合里的时候监听：设备插上、拔掉（[onDevicesChanged]），以及授权弹窗的结果（[onPermission]，设备路径和是否允许）。
 * 插拔广播是系统发的，接收器不导出也收得到。
 */
@Composable
fun UsbBroadcasts(onDevicesChanged: () -> Unit, onPermission: (deviceName: String?, granted: Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val changed by rememberUpdatedState(onDevicesChanged)
    val permission by rememberUpdatedState(onPermission)
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED -> changed()
                    UsbHost.ACTION_PERMISSION -> {
                        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        permission(device?.deviceName, intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbHost.ACTION_PERMISSION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
}
