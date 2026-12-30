package dev.toolbox.feature.usb

import android.app.PendingIntent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.Closeable

/** 一个端口只用一次；读回调来自读线程，写、改参数和关闭都可能阻塞。 */
interface SerialPort : Closeable {
    /** 缓冲区只在回调期间有效，前 length 个字节是本次读到的内容。 */
    fun start(onData: (ByteArray, Int) -> Unit, onError: () -> Unit)
    /** 返回实际写入的字节数，未写完不能当作成功。 */
    fun write(bytes: ByteArray): Int
    fun setLineCoding(coding: LineCoding): Boolean
}

/** 设备枚举时固定快照和操作对象，读详情和打开端口使用同一次枚举得到的设备。 */
internal interface UsbAttachment {
    val snapshot: UsbDeviceSnapshot
    fun permission(intent: PendingIntent)
    fun details(): UsbDetails?
    fun open(coding: LineCoding): CdcAcmPort.OpenResult
}

internal class SystemAttachment(
    private val manager: UsbManager,
    private val device: UsbDevice,
) : UsbAttachment {
    override val snapshot = UsbHost.snapshot(manager, device)
    override fun permission(intent: PendingIntent) = manager.requestPermission(device, intent)
    override fun details() = UsbHost.readDetails(manager, device)
    override fun open(coding: LineCoding) = CdcAcmPort.open(manager, device, coding)
}
