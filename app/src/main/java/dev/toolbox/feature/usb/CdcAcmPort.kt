package dev.toolbox.feature.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一个打开的 CDC-ACM 串口。自己实现，不用第三方库：
 *
 * 1. 打开设备连接，认领控制接口和数据接口（数据接口用备用设置时先切过去）；
 * 2. SET_LINE_CODING 设波特率和帧格式，SET_CONTROL_LINE_STATE 拉高 DTR、RTS（很多开发板要看到 DTR 才开始发）；
 * 3. 一条后台线程循环做批量读（每次最多等 [READ_TIMEOUT_MILLIS]），读到就回调 [onData]；
 * 4. 写入按 [CdcAcm.write] 分块做批量写；
 * 5. 关闭时停线程、拉低 DTR、释放接口、关连接。
 *
 * 读线程报错（设备拔掉）时回调 [onError] 并停止。所有调用都可能阻塞，别在主线程上调。
 */
class CdcAcmPort private constructor(
    private val connection: UsbDeviceConnection,
    private val control: UsbInterface?,
    private val data: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    private val layout: AcmLayout,
) : SerialPort {

    private val running = AtomicBoolean(false)
    private var reader: Thread? = null
    private val writeLock = Any()

    /** 开始读。只调一次。 */
    override fun start(onData: (ByteArray, Int) -> Unit, onError: () -> Unit) {
        if (!running.compareAndSet(false, true)) return
        val size = maxOf(bulkIn.maxPacketSize, 64) * 16
        reader = Thread({
            val buffer = ByteArray(size)
            var fastFailures = 0
            while (running.get()) {
                val started = System.nanoTime()
                val n = try {
                    connection.bulkTransfer(bulkIn, buffer, buffer.size, READ_TIMEOUT_MILLIS)
                } catch (_: RuntimeException) {
                    if (running.get()) onError()
                    break
                }
                if (n > 0 && running.get()) onData(buffer, n)
                // 超时和出错都返回 −1：超时会等满 READ_TIMEOUT_MILLIS，设备拔掉以后则每次立刻返回。
                // 连续很多次「立刻失败」才当作出错
                fastFailures = if (n < 0 && System.nanoTime() - started < FAST_FAILURE_NANOS) fastFailures + 1 else 0
                if (fastFailures > FAST_FAILURE_LIMIT) {
                    if (running.get()) onError()
                    break
                }
            }
        }, "usb-serial-read").apply {
            isDaemon = true
            start()
        }
    }

    /** 写入；只有返回值等于原长度才算全部发送成功。 */
    override fun write(bytes: ByteArray): Int = synchronized(writeLock) {
        CdcAcm.write(bytes.size, timeoutMillis = WRITE_TIMEOUT_MILLIS) { offset, length, timeout ->
            if (running.get()) connection.bulkTransfer(bulkOut, bytes, offset, length, timeout) else -1
        }
    }

    /** 改线路编码（开着的时候也能改）。成功返回 true。 */
    override fun setLineCoding(coding: LineCoding): Boolean = synchronized(writeLock) {
        val request = CdcAcm.setLineCoding(layout.controlInterface, coding)
        send(request) == request.length
    }

    override fun close() {
        running.set(false)
        reader?.let { runCatching { it.join(READ_TIMEOUT_MILLIS * 3L) } }
        reader = null
        synchronized(writeLock) {
            runCatching { send(CdcAcm.setControlLineState(layout.controlInterface, dtr = false, rts = false)) }
            runCatching { connection.releaseInterface(data) }
            control?.let { c -> runCatching { connection.releaseInterface(c) } }
            runCatching { connection.close() }
        }
        Log.i(TAG, "closed")
    }

    private fun send(r: ControlRequest): Int =
        connection.controlTransfer(r.requestType, r.request, r.value, r.index, r.data, r.length, CONTROL_TIMEOUT_MILLIS)

    /** 打开失败的原因，页面按它写说明。 */
    enum class Failure { NO_LAYOUT, OPEN, CLAIM, LINE_CODING }

    sealed interface OpenResult {
        data class Opened(val port: SerialPort) : OpenResult
        data class Failed(val reason: Failure) : OpenResult
    }

    companion object {
        private const val TAG = "CdcAcmPort"
        const val READ_TIMEOUT_MILLIS = 100
        private const val WRITE_TIMEOUT_MILLIS = 1_000
        private const val CONTROL_TIMEOUT_MILLIS = 1_000
        private const val FAST_FAILURE_LIMIT = 20
        private const val FAST_FAILURE_NANOS = 10_000_000L

        /** 打开并配置。已经有权限才能调；没有权限时 `openDevice` 会返回 null。 */
        fun open(manager: UsbManager, device: UsbDevice, coding: LineCoding): OpenResult {
            val layout = CdcAcm.layout(UsbHost.interfacesOf(device)) ?: return OpenResult.Failed(Failure.NO_LAYOUT)
            val interfaces = UsbHost.rawInterfaces(device)
            val control = interfaces.firstOrNull { it.id == layout.controlInterface }
            val data = interfaces.firstOrNull { it.id == layout.dataInterface && it.alternateSetting == layout.dataAlternateSetting }
                ?: return OpenResult.Failed(Failure.NO_LAYOUT)
            val bulkIn = findEndpoint(data, layout.bulkIn.address) ?: return OpenResult.Failed(Failure.NO_LAYOUT)
            val bulkOut = findEndpoint(data, layout.bulkOut.address) ?: return OpenResult.Failed(Failure.NO_LAYOUT)
            val connection = runCatching { manager.openDevice(device) }.getOrNull() ?: return OpenResult.Failed(Failure.OPEN)
            var opened = false
            try {
                if ((control != null && !connection.claimInterface(control, true)) ||
                    !connection.claimInterface(data, true) ||
                    !CdcAcm.selectDataInterface(layout.dataAlternateSetting) { connection.setInterface(data) }
                ) {
                    return OpenResult.Failed(Failure.CLAIM)
                }
                val port = CdcAcmPort(connection, control, data, bulkIn, bulkOut, layout)
                if (!port.setLineCoding(coding)) {
                    // 个别设备不认 SET_LINE_CODING（波特率对它没意义，比如原生 USB 的开发板），照样能收发，只记日志
                    Log.w(TAG, "SET_LINE_CODING failed")
                }
                port.send(CdcAcm.setControlLineState(layout.controlInterface, dtr = true, rts = true))
                Log.i(TAG, "opened ${coding.summary} if=${layout.controlInterface}/${layout.dataInterface}")
                opened = true
                return OpenResult.Opened(port)
            } catch (_: RuntimeException) {
                return OpenResult.Failed(Failure.OPEN)
            } finally {
                if (!opened) runCatching { connection.close() }
            }
        }

        private fun findEndpoint(i: UsbInterface, address: Int): UsbEndpoint? =
            (0 until i.endpointCount).map { i.getEndpoint(it) }.firstOrNull { it.address == address }
    }
}
