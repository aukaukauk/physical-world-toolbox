package dev.toolbox.feature.usb

/*
 * CDC-ACM（USB 通信设备类的「抽象控制模型」，即标准 USB 串口）的纯逻辑：控制请求、线路编码的字节、
 * 端点的选择、写入的分块。不碰 Android 对象，单元测试覆盖。真正收发数据的在 CdcAcmPort。
 *
 * 依据 USB CDC 1.2 规范 PSTN 子类：
 * - SET_LINE_CODING（0x20）/ GET_LINE_CODING（0x21）：7 字节，波特率（4 字节小端）、停止位、校验、数据位。
 * - SET_CONTROL_LINE_STATE（0x22）：wValue 第 0 位 DTR、第 1 位 RTS，没有数据。
 * - SEND_BREAK（0x23）：wValue 是持续毫秒数。
 * 主机发给接口的类请求，bmRequestType 是 0x21（主机到设备、类、接口），读的是 0xA1。wIndex 是控制接口号。
 */

enum class StopBits(val code: Int, val label: String) {
    ONE(0, "1"),
    ONE_AND_HALF(1, "1.5"),
    TWO(2, "2"),
}

enum class Parity(val code: Int, val letter: Char) {
    NONE(0, 'N'),
    ODD(1, 'O'),
    EVEN(2, 'E'),
    MARK(3, 'M'),
    SPACE(4, 'S'),
}

/** 线路编码。默认 115200 · 8N1。 */
data class LineCoding(
    val baudRate: Int = 115_200,
    val dataBits: Int = 8,
    val parity: Parity = Parity.NONE,
    val stopBits: StopBits = StopBits.ONE,
) {
    init {
        require(baudRate > 0) { "波特率必须为正" }
        require(dataBits in VALID_DATA_BITS) { "数据位只能是 5、6、7、8、16" }
    }

    /** 「8N1」这种写法。 */
    val frameLabel: String get() = "$dataBits${parity.letter}${stopBits.label}"

    /** 「115200 · 8N1」。 */
    val summary: String get() = "$baudRate · $frameLabel"

    /** SET_LINE_CODING 的 7 个字节。 */
    fun encode(): ByteArray = byteArrayOf(
        (baudRate and 0xFF).toByte(),
        ((baudRate shr 8) and 0xFF).toByte(),
        ((baudRate shr 16) and 0xFF).toByte(),
        ((baudRate shr 24) and 0xFF).toByte(),
        stopBits.code.toByte(),
        parity.code.toByte(),
        dataBits.toByte(),
    )

    companion object {
        val VALID_DATA_BITS = setOf(5, 6, 7, 8, 16)

        /** GET_LINE_CODING 的回复 → 线路编码；长度不够或值不合法时为 null。 */
        fun decode(bytes: ByteArray): LineCoding? {
            if (bytes.size < 7) return null
            fun u8(i: Int) = bytes[i].toInt() and 0xFF
            val baud = u8(0) or (u8(1) shl 8) or (u8(2) shl 16) or (u8(3) shl 24)
            val stop = StopBits.entries.firstOrNull { it.code == u8(4) } ?: return null
            val parity = Parity.entries.firstOrNull { it.code == u8(5) } ?: return null
            val bits = u8(6)
            if (baud <= 0 || bits !in VALID_DATA_BITS) return null
            return LineCoding(baud, bits, parity, stop)
        }

        /** 页面上给的波特率。 */
        val BAUD_RATES = listOf(9_600, 19_200, 38_400, 57_600, 115_200, 230_400, 460_800, 921_600)

        /** 页面上给的几种帧格式。 */
        val FRAMES = listOf(
            LineCoding(dataBits = 8, parity = Parity.NONE, stopBits = StopBits.ONE),
            LineCoding(dataBits = 8, parity = Parity.EVEN, stopBits = StopBits.ONE),
            LineCoding(dataBits = 8, parity = Parity.ODD, stopBits = StopBits.ONE),
            LineCoding(dataBits = 7, parity = Parity.EVEN, stopBits = StopBits.ONE),
            LineCoding(dataBits = 8, parity = Parity.NONE, stopBits = StopBits.TWO),
        )
    }
}

/** 一次控制传输的参数，和 `UsbDeviceConnection.controlTransfer` 的参数一一对应。 */
data class ControlRequest(
    val requestType: Int,
    val request: Int,
    val value: Int,
    val index: Int,
    val data: ByteArray?,
) {
    val length: Int get() = data?.size ?: 0

    override fun equals(other: Any?): Boolean = other is ControlRequest &&
        requestType == other.requestType && request == other.request && value == other.value && index == other.index &&
        (data contentEquals other.data)

    override fun hashCode(): Int = ((requestType * 31 + request) * 31 + value) * 31 + index + (data?.contentHashCode() ?: 0)
}

/**
 * 选好的端点：控制接口（发类请求、可能有通知用的中断端点）和数据接口的一对批量端点。
 *
 * @property controlInterface 控制接口号，类请求的 wIndex。
 * @property dataAlternateSetting 数据接口用的备用设置；不是 0 时打开前要先切过去。
 */
data class AcmLayout(
    val controlInterface: Int,
    val dataInterface: Int,
    val dataAlternateSetting: Int,
    val bulkIn: EndpointDescriptor,
    val bulkOut: EndpointDescriptor,
    val notify: EndpointDescriptor?,
)

object CdcAcm {
    const val CLASS_COMM = 0x02
    const val SUBCLASS_ACM = 0x02
    const val CLASS_DATA = 0x0A

    const val REQUEST_TYPE_OUT = 0x21
    const val REQUEST_TYPE_IN = 0xA1
    const val SET_LINE_CODING = 0x20
    const val GET_LINE_CODING = 0x21
    const val SET_CONTROL_LINE_STATE = 0x22
    const val SEND_BREAK = 0x23

    /** 一次批量写最多这么多字节；更长的分几次写。 */
    const val WRITE_CHUNK = 4_096

    /**
     * 从接口列表里找 CDC-ACM：通信类 / ACM 子类的控制接口，加上一个有批量 IN、批量 OUT 的数据类接口
     * （优先接口号紧跟在控制接口后面的那个，这是绝大多数设备的排法）。找不到返回 null。
     */
    fun layout(interfaces: List<UsbInterfaceInfo>): AcmLayout? {
        val control = interfaces.firstOrNull { it.interfaceClass == CLASS_COMM && it.interfaceSubclass == SUBCLASS_ACM } ?: return null
        val candidates = interfaces.filter { it.interfaceClass == CLASS_DATA && bulkPair(it) != null }
        val data = candidates.firstOrNull { it.id == control.id + 1 } ?: candidates.firstOrNull() ?: return null
        val (bulkIn, bulkOut) = bulkPair(data) ?: return null
        return AcmLayout(
            controlInterface = control.id,
            dataInterface = data.id,
            dataAlternateSetting = data.alternateSetting,
            bulkIn = bulkIn,
            bulkOut = bulkOut,
            notify = control.endpoints.firstOrNull { it.isIn && it.type == EndpointType.INTERRUPT },
        )
    }

    private fun bulkPair(i: UsbInterfaceInfo): Pair<EndpointDescriptor, EndpointDescriptor>? {
        val bulkIn = i.endpoints.firstOrNull { it.type == EndpointType.BULK && it.isIn } ?: return null
        val bulkOut = i.endpoints.firstOrNull { it.type == EndpointType.BULK && !it.isIn } ?: return null
        return bulkIn to bulkOut
    }

    fun setLineCoding(controlInterface: Int, coding: LineCoding) =
        ControlRequest(REQUEST_TYPE_OUT, SET_LINE_CODING, 0, controlInterface, coding.encode())

    fun getLineCoding(controlInterface: Int) =
        ControlRequest(REQUEST_TYPE_IN, GET_LINE_CODING, 0, controlInterface, ByteArray(7))

    /** DTR 告诉设备「终端已就绪」，很多开发板要看到 DTR 才开始发数据；RTS 是流控线。 */
    fun setControlLineState(controlInterface: Int, dtr: Boolean, rts: Boolean) =
        ControlRequest(REQUEST_TYPE_OUT, SET_CONTROL_LINE_STATE, (if (dtr) 1 else 0) or (if (rts) 2 else 0), controlInterface, null)

    fun sendBreak(controlInterface: Int, millis: Int) =
        ControlRequest(REQUEST_TYPE_OUT, SEND_BREAK, millis.coerceIn(0, 0xFFFF), controlInterface, null)

    /** 需要备用接口的设备只有切换成功才能收发。默认设置不重复切，避免清空端点。 */
    internal inline fun selectDataInterface(alternate: Int, select: () -> Boolean): Boolean =
        alternate == 0 || select()

    /**
     * 不复制分块。短写从实际接收的位置续传，一个逻辑块共用原来的超时时间。
     * 返回系统已经确认的字节数；超时、零进度或失败就停在原处，绝不跳过或重放。
     */
    internal inline fun write(
        size: Int,
        chunk: Int = WRITE_CHUNK,
        timeoutMillis: Int = 1_000,
        nanos: () -> Long = System::nanoTime,
        transfer: (offset: Int, length: Int, timeout: Int) -> Int,
    ): Int {
        require(chunk > 0 && timeoutMillis > 0 && size >= 0)
        var sent = 0
        while (sent < size) {
            val end = sent + minOf(size - sent, chunk)
            val started = nanos()
            var timeout = timeoutMillis
            while (sent < end) {
                val length = end - sent
                val count = try {
                    transfer(sent, length, timeout)
                } catch (_: RuntimeException) {
                    return sent
                }
                if (count !in 1..length) return sent
                sent += count
                if (sent < end) {
                    val left = timeoutMillis * 1_000_000L - (nanos() - started)
                    if (left <= 0) return sent
                    timeout = ((left + 999_999L) / 1_000_000L).toInt()
                }
            }
        }
        return sent
    }
}
