package dev.toolbox.feature.qrtransfer

import dev.toolbox.core.record.RecordFormat
import dev.toolbox.feature.barcode.ModuleGrid
import dev.toolbox.ui.haptics.HapticKind
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/** 发送还是接收。 */
enum class TransferMode { SEND, RECEIVE }

/** 发文字还是文件。 */
enum class PayloadKind { TEXT, FILE }

/**
 * 密度：每帧多少字节。所有帧等长，整段传输的二维码版本不变（纠错 L、字母数字模式）。
 * 这三档按「1280 × 960 的分析帧、2 倍变焦、25 厘米外每个模块 5–8 像素」估的，没在真机上调过。
 */
enum class Density(val frameBytes: Int) {
    /** 384 个字符，版本 10（57 × 57）。 */
    SMALL(256),

    /** 744 个字符，版本 15（77 × 77）。 */
    MEDIUM(496),

    /** 1236 个字符，版本 20（97 × 97）。 */
    LARGE(824),
    ;

    val blockSize: Int get() = frameBytes - TransferFrame.HEADER_BYTES
}

/** 速度（帧 / 秒）的几档和默认值。 */
object TransferSpeed {
    val options = listOf(5, 8, 12)
    const val DEFAULT = 8
}

/** 选好的文件：名字、大小（数据本身在 ViewModel 里）。 */
data class PickedFile(val name: String, val size: Int)

/** 读文件出的问题。 */
enum class FileIssue { TOO_LARGE, UNREADABLE }

/** 发送这边能不能开始。 */
enum class SendStatus { EMPTY, READY, TOO_LARGE }

/**
 * 发送这边的状态。
 *
 * @property textBytes 文字的 UTF-8 字节数（每次改文字时算好）。
 * @property file 选好的文件；[fileIssue] 不为 null 时是上一次没选成的原因。
 * @property loading 正在读选中的文件。
 */
data class SendUiState(
    val kind: PayloadKind = PayloadKind.TEXT,
    val text: String = "",
    val textBytes: Int = 0,
    val file: PickedFile? = null,
    val fileIssue: FileIssue? = null,
    val loading: Boolean = false,
    val density: Density = Density.MEDIUM,
    val fps: Int = TransferSpeed.DEFAULT,
    val playing: Boolean = false,
) {
    /** 要传的数据字节数；还没有内容时为 null。只有空格、换行的文字也算没有。 */
    val dataBytes: Int?
        get() = when (kind) {
            PayloadKind.TEXT -> if (text.isBlank()) null else textBytes
            PayloadKind.FILE -> file?.size
        }

    /** 容器里文件名占的字节（文字为 0）。 */
    val nameBytes: Int
        get() = if (kind == PayloadKind.FILE) file?.let { safeFileName(it.name).toByteArray(Charsets.UTF_8).size } ?: 0 else 0

    val status: SendStatus
        get() = when {
            kind == PayloadKind.FILE && fileIssue == FileIssue.TOO_LARGE -> SendStatus.TOO_LARGE
            dataBytes == null -> SendStatus.EMPTY
            dataBytes!! > TransferContainer.MAX_DATA_BYTES -> SendStatus.TOO_LARGE
            else -> SendStatus.READY
        }

    val ready: Boolean get() = status == SendStatus.READY && !loading

    /** 整段（容器）切成几块；不能发时为 null。 */
    val blocks: Int?
        get() = if (status != SendStatus.READY) null else {
            TransferFrame.blockCount(TransferContainer.packedSize(nameBytes, dataBytes!!), density.blockSize)
        }

    /** 一轮（每块各发一次）要几秒。 */
    val roundSeconds: Double? get() = blocks?.let { QrTransferFormat.roundSeconds(it, fps) }
}

/**
 * 接收这边的状态。
 *
 * @property generation 第几次接收；「重新接收」加一，相机分析器据此丢掉旧的结果。
 * @property savedFile 收到的文件写进缓存后的位置（分享、另存用）；还没写好或写失败时为 null。
 * @property outcome 最近一次「保存到…」「分享」「复制」的结果。
 */
data class ReceiveUiState(
    val generation: Int = 0,
    val progress: ReceiveProgress = ReceiveProgress(),
    val savedFile: File? = null,
    val outcome: ReceiveOutcome? = null,
)

/** 收完后对结果做的事情的结果。 */
enum class ReceiveOutcome { SAVED, SAVE_FAILED, SHARE_FAILED, WRITE_FAILED, COPIED }

/**
 * 整页的状态。
 *
 * @property canReceive 本机有后置摄像头；没有时「接收」只显示本机不支持，发送照常。
 */
data class QrTransferUiState(
    val canReceive: Boolean = true,
    val mode: TransferMode = TransferMode.SEND,
    val send: SendUiState = SendUiState(),
    val receive: ReceiveUiState = ReceiveUiState(),
)

/** 发送时全屏层要画的一帧。单独一个流，只有全屏层收集。 */
class SendFrame(val grid: ModuleGrid, val seq: Long, val k: Int)

/** 收完 / 校验失败时的触感：收完 [HapticKind.CONFIRM]，失败 [HapticKind.REJECT]，其余没有。 */
fun receiveHaptic(from: ReceivePhase, to: ReceivePhase): HapticKind? = when {
    from == to -> null
    to == ReceivePhase.DONE -> HapticKind.CONFIRM
    to == ReceivePhase.FAILED -> HapticKind.REJECT
    else -> null
}

/** 数字的格式（`Locale.ROOT`）。纯函数。 */
object QrTransferFormat {
    /** 文字最多显示这么多个字，复制的是全文。 */
    const val TEXT_PREVIEW_CHARS = 2000

    /** 「512 B」「86.4 KB」「256 KB」，和记录页同一套写法（1000 进位）。 */
    fun bytes(bytes: Int): String = RecordFormat.bytes(bytes.toLong())

    /** 每秒字节数 →「2.9」（KB/s 的数）。 */
    fun kbPerSecond(bytesPerSecond: Double): String = String.format(Locale.ROOT, "%.1f", bytesPerSecond / 1000.0)

    /** 一轮的秒数：每块各发一次。 */
    fun roundSeconds(blocks: Int, fps: Int): Double = blocks.toDouble() / fps

    /** 秒数向上取整成整数秒（至少 1）。 */
    fun wholeSeconds(seconds: Double): Int = ceil(seconds).toInt().coerceAtLeast(1)

    /** 按这个密度和速度，理论上每秒最多多少字节。 */
    fun maxBytesPerSecond(density: Density, fps: Int): Double = density.blockSize.toDouble() * fps

    /** 文字结果只显示前 [TEXT_PREVIEW_CHARS] 个字；不切开代理对。 */
    fun previewText(text: String): String {
        if (text.length <= TEXT_PREVIEW_CHARS) return text
        var end = TEXT_PREVIEW_CHARS
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }
}
