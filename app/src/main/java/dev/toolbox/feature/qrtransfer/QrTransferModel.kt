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
 * 屏幕上放哪种码。接收端两种都认，不用选。
 *
 * @property defaultFps 换到这种码时用的速率。
 */
enum class CodeKind(val defaultFps: Int) {
    /** 彩点码（[DotCodeLayout]），一帧装得多，要读准颜色。 */
    DOTS(12),

    /** 黑白二维码，颜色读不准的手机上用。 */
    QR(8),
}

/**
 * 二维码的密度：每帧多少字节。所有帧等长，整段传输的二维码版本不变（纠错 L、字母数字模式）。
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

/** 速度（帧 / 秒）的几档。 */
object TransferSpeed {
    val options = listOf(5, 8, 12, 15)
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
 * @property noPicker 系统里打不开文件选择器。单独记，不动已经选好的文件和它的状态。
 * @property density 只对二维码有用。
 */
data class SendUiState(
    val kind: PayloadKind = PayloadKind.TEXT,
    val text: String = "",
    val textBytes: Int = 0,
    val file: PickedFile? = null,
    val fileIssue: FileIssue? = null,
    val loading: Boolean = false,
    val noPicker: Boolean = false,
    val code: CodeKind = CodeKind.DOTS,
    val density: Density = Density.MEDIUM,
    val fps: Int = code.defaultFps,
    val playing: Boolean = false,
) {
    /** 实际要发的文字：没写（只有空格、换行也算）时发 [SAMPLE_TEXT]。 */
    val sendText: String get() = if (text.isBlank()) SAMPLE_TEXT else text

    /** 要传的数据字节数；还没有内容时为 null。文字没写时是默认内容的字节数。 */
    val dataBytes: Int?
        get() = when (kind) {
            PayloadKind.TEXT -> if (text.isBlank()) SAMPLE_BYTES else textBytes
            PayloadKind.FILE -> file?.size
        }

    /** 容器里文件名占的字节（文字为 0）。 */
    val nameBytes: Int
        get() = if (kind == PayloadKind.FILE) file?.let { safeFileName(it.name).toByteArray(Charsets.UTF_8).size } ?: 0 else 0

    private val maxBytes: Int
        get() = if (kind == PayloadKind.TEXT) TransferContainer.MAX_TEXT_BYTES else TransferContainer.MAX_DATA_BYTES

    val status: SendStatus
        get() = when {
            kind == PayloadKind.FILE && fileIssue == FileIssue.TOO_LARGE -> SendStatus.TOO_LARGE
            dataBytes == null -> SendStatus.EMPTY
            dataBytes!! > maxBytes -> SendStatus.TOO_LARGE
            else -> SendStatus.READY
        }

    /** 正在读的文件只挡住发文件；读的过程中切回文字照样能发。 */
    val ready: Boolean get() = status == SendStatus.READY && !loadingFile

    /** 当前选的是文件，而且正在读。 */
    val loadingFile: Boolean get() = kind == PayloadKind.FILE && loading

    /** 每帧装多少字节数据（不含帧头）。 */
    val blockSize: Int
        get() = when (code) {
            CodeKind.DOTS -> DotCodeCodec.frameBytes - TransferFrame.HEADER_BYTES
            CodeKind.QR -> density.blockSize
        }

    /** 整段（容器）切成几块；不能发时为 null。 */
    val blocks: Int?
        get() = if (status != SendStatus.READY) null else {
            TransferFrame.blockCount(TransferContainer.packedSize(nameBytes, dataBytes!!), blockSize)
        }

    /** 一轮（每块各发一次）要几秒。 */
    val roundSeconds: Double? get() = blocks?.let { QrTransferFormat.roundSeconds(it, fps) }

    companion object {
        /** 文字没写时默认发的内容：本项目的仓库网址。 */
        const val SAMPLE_TEXT = "https://github.com/aukaukauk/physical-world-toolbox"

        private val SAMPLE_BYTES = SAMPLE_TEXT.toByteArray(Charsets.UTF_8).size
    }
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

/** 内容卡最后一行写什么。 */
enum class ContentNote(val alert: Boolean = false) {
    NONE,
    TEXT_SIZE,
    TEXT_TOO_LARGE(alert = true),
    FILE_LOADING,
    NO_PICKER(alert = true),
    FILE_TOO_LARGE(alert = true),
    FILE_UNREADABLE(alert = true),
    FILE_SIZE,
}

/** 内容卡最后一行：大小，或问题。和 [SendUiState.status] 用同一套判断，只有空白的文字不写大小。 */
fun contentNote(send: SendUiState): ContentNote = when (send.kind) {
    PayloadKind.TEXT -> when {
        send.status == SendStatus.TOO_LARGE -> ContentNote.TEXT_TOO_LARGE
        send.dataBytes == null -> ContentNote.NONE
        else -> ContentNote.TEXT_SIZE
    }
    PayloadKind.FILE -> when {
        send.loading -> ContentNote.FILE_LOADING
        send.noPicker -> ContentNote.NO_PICKER
        send.fileIssue == FileIssue.TOO_LARGE -> ContentNote.FILE_TOO_LARGE
        send.fileIssue == FileIssue.UNREADABLE -> ContentNote.FILE_UNREADABLE
        send.file != null -> ContentNote.FILE_SIZE
        else -> ContentNote.NONE
    }
}

/** 读数区和下面几张卡显示哪一套。 */
enum class TransferSlot { SEND, RECEIVE, UNSUPPORTED }

/** 发送；接收但本机没有后置相机；接收。没有后置相机时底部不放按钮。 */
fun transferSlot(state: QrTransferUiState): TransferSlot = when {
    state.mode == TransferMode.SEND -> TransferSlot.SEND
    !state.canReceive -> TransferSlot.UNSUPPORTED
    else -> TransferSlot.RECEIVE
}

/** 相机（和接收时的常亮）只在「接收」、有后置相机、有权限、还没收完或校验失败时打开。 */
fun cameraWanted(state: QrTransferUiState, permissionReady: Boolean): Boolean =
    transferSlot(state) == TransferSlot.RECEIVE && permissionReady && !state.receive.progress.phase.finished

/** 接收底部的主按钮是哪一个。 */
enum class ReceivePrimary { RESTART, SAVE, COPY }

/**
 * 接收底部的按钮。
 *
 * @property enabled 主按钮能不能点。
 * @property copied 文字已经复制过（「复制」的按钮写「已复制」）。
 * @property again 有次按钮「继续接收」。
 */
data class ReceiveButtons(val primary: ReceivePrimary, val enabled: Boolean, val copied: Boolean, val again: Boolean)

/**
 * 没收完：「重新接收」，收到过帧或校验失败后才可点；收完：文件「保存到…」（写进缓存后才可点）/ 文字「复制」，
 * 都带次按钮「继续接收」。
 */
fun receiveButtons(receive: ReceiveUiState): ReceiveButtons {
    val progress = receive.progress
    val copied = receive.outcome == ReceiveOutcome.COPIED
    return when {
        progress.phase != ReceivePhase.DONE -> ReceiveButtons(
            ReceivePrimary.RESTART,
            enabled = progress.anyFrame || progress.phase == ReceivePhase.FAILED,
            copied = false,
            again = false,
        )
        progress.content is TransferContent.File ->
            ReceiveButtons(ReceivePrimary.SAVE, enabled = receive.savedFile != null, copied = false, again = true)
        else -> ReceiveButtons(ReceivePrimary.COPY, enabled = true, copied = copied, again = true)
    }
}

/** 屏幕上的一个码。 */
sealed interface CodeImage {
    class Dots(val colors: ByteArray) : CodeImage
    class Qr(val grid: ModuleGrid) : CodeImage

    companion object {
        /** 帧字节 → 码；二维码放不下时返回 null。 */
        fun of(kind: CodeKind, frame: ByteArray): CodeImage? = when (kind) {
            CodeKind.DOTS -> Dots(DotCodeCodec.encode(frame))
            CodeKind.QR -> QrFrameCodec.toGrid(frame)?.let(::Qr)
        }
    }
}

/** 发送时读数区要画的一帧。单独一个流，只有画码的那一块收集。 */
class SendFrame(val image: CodeImage, val seq: Long, val k: Int)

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

    /**
     * 「512 B」「86.4 KB」「1.0 MB」，和记录页同一套写法（1000 进位）。数和单位之间是不换行空格，
     * 放进一句话里折行时不会把单位单独甩到下一行。
     */
    fun bytes(bytes: Int): String = RecordFormat.bytes(bytes.toLong()).replace(' ', '\u00A0')

    /** 每秒字节数 →「2.9」（KB/s 的数）。 */
    fun kbPerSecond(bytesPerSecond: Double): String = String.format(Locale.ROOT, "%.1f", bytesPerSecond / 1000.0)

    /** 一轮的秒数：每块各发一次。 */
    fun roundSeconds(blocks: Int, fps: Int): Double = blocks.toDouble() / fps

    /** 秒数向上取整成整数秒（至少 1）。 */
    fun wholeSeconds(seconds: Double): Int = ceil(seconds).toInt().coerceAtLeast(1)

    /** 一帧都不漏时每秒多少字节。 */
    fun maxBytesPerSecond(blockSize: Int, fps: Int): Double = blockSize.toDouble() * fps

    /** 文字结果只显示前 [TEXT_PREVIEW_CHARS] 个字；不切开代理对。 */
    fun previewText(text: String): String {
        if (text.length <= TEXT_PREVIEW_CHARS) return text
        var end = TEXT_PREVIEW_CHARS
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }
}
