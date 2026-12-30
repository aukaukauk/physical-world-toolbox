package dev.toolbox.feature.lightcode

import dev.toolbox.core.fixed
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.ui.haptics.HapticKind
import java.io.File
import kotlin.math.ceil

/** 发送还是接收。 */
enum class TransferMode { SEND, RECEIVE }

/** 发文字还是文件。 */
enum class PayloadKind { TEXT, FILE }

/**
 * 速度（帧 / 秒）的几档，都能整除 60：屏幕每次刷新的时刻固定，除得尽，每帧停留的时间才一样长。
 *
 * 接收端每帧画面从开始曝光到读完要二十毫秒左右，这段时间里屏幕不能换码。相机每秒 60 帧时 30 帧也跟得上；
 * 只有 30 帧的手机到 20 帧就开始漏，再快反而慢。
 */
object TransferSpeed {
    val options = listOf(10, 15, 20, 30)
    const val DEFAULT = 20
}

/** 选好的文件：名字、大小（数据本身在 ViewModel 里）。 */
data class PickedFile(val name: String, val size: Int) {
    // 块数、轮长和速度提示会多次读取，文件没有变就不必反复清洗名字和编码。
    internal val nameBytes = safeFileName(name).toByteArray(Charsets.UTF_8).size
}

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
 */
data class SendUiState(
    val kind: PayloadKind = PayloadKind.TEXT,
    val text: String = "",
    val textBytes: Int = 0,
    val file: PickedFile? = null,
    val fileIssue: FileIssue? = null,
    val loading: Boolean = false,
    val noPicker: Boolean = false,
    val fps: Int = TransferSpeed.DEFAULT,
    val playing: Boolean = false,
) {
    private val useSample = text.isBlank()

    /** 实际要发的文字：没写（只有空格、换行也算）时发 [SAMPLE_TEXT]。 */
    val sendText: String get() = if (useSample) SAMPLE_TEXT else text

    /** 要传的数据字节数；还没有内容时为 null。文字没写时是默认内容的字节数。 */
    val dataBytes: Int?
        get() = when (kind) {
            PayloadKind.TEXT -> if (useSample) SAMPLE_BYTES else textBytes
            PayloadKind.FILE -> file?.size
        }

    /** 容器里文件名占的字节（文字为 0）。 */
    val nameBytes: Int
        get() = if (kind == PayloadKind.FILE) file?.nameBytes ?: 0 else 0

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

    /** 整段（容器）切成几块；不能发时为 null。 */
    val blocks: Int?
        get() = if (status != SendStatus.READY) null else {
            TransferFrame.blockCount(TransferContainer.packedSize(nameBytes, dataBytes!!), LightCodeFormat.blockSize)
        }

    /** 一轮（每块各发一次）要几秒。 */
    val roundSeconds: Double? get() = blocks?.let { LightCodeFormat.roundSeconds(it, fps) }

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
 * @property preview 收完的内容能怎么预览；没收完、不能预览时为 null。
 * @property previewOpen 预览窗口开着：收完自动打开，关掉后可以从结果卡再打开。
 * @property outcome 最近一次「保存到…」「分享」「复制」的结果。
 */
data class ReceiveUiState(
    val generation: Int = 0,
    val progress: ReceiveProgress = ReceiveProgress(),
    val savedFile: File? = null,
    val preview: ReceivedPreview? = null,
    val previewOpen: Boolean = false,
    val outcome: ReceiveOutcome? = null,
)

/** 收完后对结果做的事情的结果。 */
enum class ReceiveOutcome { SAVED, SAVE_FAILED, SHARE_FAILED, WRITE_FAILED, COPIED }

/**
 * 整页的状态。
 *
 * @property canReceive 本机有后置摄像头；没有时「接收」只显示本机不支持，发送照常。
 */
data class LightCodeUiState(
    val canReceive: Boolean = true,
    val mode: TransferMode = TransferMode.SEND,
    val send: SendUiState = SendUiState(),
    val receive: ReceiveUiState = ReceiveUiState(),
)

/**
 * 只留决定版式、按钮和触感的部分。收到几块、速率、还要多久在接收时每秒变几十次，这里都清掉，由写它们的那几个字自己去读；
 * 页面按这里返回的画，它们变了不用整页重来。
 */
fun LightCodeUiState.layout(): LightCodeUiState {
    val progress = receive.progress
    return copy(
        receive = receive.copy(
            progress = ReceiveProgress(phase = progress.phase, useful = if (progress.anyFrame) 1 else 0, content = progress.content),
        ),
    )
}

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
fun transferSlot(state: LightCodeUiState): TransferSlot = when {
    state.mode == TransferMode.SEND -> TransferSlot.SEND
    !state.canReceive -> TransferSlot.UNSUPPORTED
    else -> TransferSlot.RECEIVE
}

/** 相机（和接收时的常亮）只在「接收」、有后置相机、有权限、还没收完或校验失败时打开。 */
fun cameraWanted(state: LightCodeUiState, permissionReady: Boolean): Boolean =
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

/**
 * 发送时读数区要画的一帧。单独一个流，只有画码的那一块收集。
 *
 * @property colors 每个格子的颜色，[DotCodeCodec.encode] 的结果。
 */
class SendFrame(val colors: ByteArray, val seq: Long, val k: Int) {
    constructor(encoder: FountainEncoder, seq: Long) : this(DotCodeCodec.encode(encoder.frame(seq).toBytes()), seq, encoder.k)
}

/** 收完 / 校验失败时的触感：收完 [HapticKind.CONFIRM]，失败 [HapticKind.REJECT]，其余没有。 */
fun receiveHaptic(from: ReceivePhase, to: ReceivePhase): HapticKind? = when {
    from == to -> null
    to == ReceivePhase.DONE -> HapticKind.CONFIRM
    to == ReceivePhase.FAILED -> HapticKind.REJECT
    else -> null
}

/** 数字的格式（`Locale.ROOT`）。纯函数。 */
object LightCodeFormat {
    /** 每帧装多少字节数据（不含帧头）。 */
    val blockSize: Int = DotCodeCodec.frameBytes - TransferFrame.HEADER_BYTES

    /** 文字最多显示这么多个字，复制的是全文。 */
    const val TEXT_PREVIEW_CHARS = 2000

    /**
     * 「512 B」「86.4 KB」「1.0 MB」，和记录页同一套写法（1000 进位）。数和单位之间是不换行空格，
     * 放进一句话里折行时不会把单位单独甩到下一行。
     */
    fun bytes(bytes: Int): String = RecordFormat.bytes(bytes.toLong()).replace(' ', '\u00A0')

    /** 每秒字节数 →「2.9」（KB/s 的数）。 */
    fun kbPerSecond(bytesPerSecond: Double): String = fixed(bytesPerSecond / 1000.0, 1)

    /** 一轮的秒数：每块各发一次。 */
    fun roundSeconds(blocks: Int, fps: Int): Double = blocks.toDouble() / fps

    /** 秒数向上取整成整数秒（至少 1）：不到一分钟写「45 s」，再长写「2:58」。 */
    fun duration(seconds: Double): String {
        val whole = ceil(seconds).toLong().coerceAtLeast(1)
        return if (whole < 60) "$whole\u00A0s" else RecordFormat.duration(whole * 1000)
    }

    /** 一帧都不漏时每秒多少字节。 */
    fun maxBytesPerSecond(fps: Int): Double = blockSize.toDouble() * fps

    /** 文字结果只显示前 [TEXT_PREVIEW_CHARS] 个字；不切开代理对。 */
    fun previewText(text: String): String {
        if (text.length <= TEXT_PREVIEW_CHARS) return text
        var end = TEXT_PREVIEW_CHARS
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }
}
