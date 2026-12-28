package dev.toolbox.feature.qrtransfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.qrcode.QRCodeReader
import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.camera.PlaneView
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.IOException
import kotlin.random.Random

/**
 * 屏幕传输：发送时按节拍把喷泉码的帧编成彩点码或二维码交给页面；接收时相机分析器逐帧读码、消元。
 *
 * 没有上游数据源：状态直接放在一个 [MutableStateFlow] 里。界面回调都在主线程；相机分析器在分析线程上用
 * `update` 改进度（线程安全），并按 [ReceiveUiState.generation] 丢掉「重新接收」之前的结果。
 *
 * @param store 收到的文件写到哪里。
 * @param canReceive 本机有后置摄像头。
 * @param compute 发送循环（编码）跑在哪。
 * @param io 读写文件跑在哪。
 * @param clock 单调时钟（纳秒），发送节拍和接收速率都用它。
 */
class QrTransferViewModel(
    private val store: ReceivedFileStore,
    canReceive: Boolean = true,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val random: Random = Random.Default,
    private val clock: () -> Long = System::nanoTime,
) : ViewModel() {

    private val _state = MutableStateFlow(QrTransferUiState(canReceive = canReceive))
    val state: StateFlow<QrTransferUiState> = _state.asStateFlow()

    private val _sendFrame = MutableStateFlow<SendFrame?>(null)

    /**
     * 读数区里画的那一帧。没在播放时是当前内容的第 0 帧（和点开始后的第一帧一模一样），内容还不能发时为 null；
     * 播放中每秒变好几次，只给画码的那一块收集。
     */
    val sendFrame: StateFlow<SendFrame?> = _sendFrame.asStateFlow()

    // 以下三个只在主线程读写
    private var fileData: ByteArray? = null
    private var sendJob: Job? = null
    private var loadJob: Job? = null
    private var previewJob: Job? = null

    /**
     * 这份内容、这种码用的会话号。内容、码或密度变了才换；停下再开始还用同一个，对面接着收。
     * 主线程写，发送循环换码、换密度时读。
     */
    @Volatile
    private var sessionId = random.nextInt(SESSION_IDS)

    init {
        // 文字没写时发默认内容：一打开读数区就有码
        refreshPreview()
    }

    // ── 发送 ──

    fun selectMode(mode: TransferMode) {
        if (mode == _state.value.mode) return
        stopSending()
        _state.update { it.copy(mode = mode) }
    }

    fun selectKind(kind: PayloadKind) = editSend { it.copy(kind = kind) }

    fun setText(text: String) {
        if (text == _state.value.send.text) return
        editSend { it.copy(text = text, textBytes = text.toByteArray(Charsets.UTF_8).size) }
    }

    /** 换一种码，速率跟着换成它的默认值。 */
    fun selectCode(code: CodeKind) {
        if (code == _state.value.send.code) return
        changeFormat { it.copy(code = code, fps = code.defaultFps) }
    }

    fun selectDensity(density: Density) {
        if (density == _state.value.send.density) return
        changeFormat { it.copy(density = density) }
    }

    /** 换码、换密度、换速度都不停下：发送循环每一帧都按最新的设定来。块的大小变了，换一个会话号。 */
    private fun changeFormat(change: (SendUiState) -> SendUiState) {
        // 先换会话号再改状态：发送循环看到新设定时读到的一定是新会话号
        sessionId = random.nextInt(SESSION_IDS)
        _state.update { it.copy(send = change(it.send)) }
        refreshPreview()
    }

    fun selectFps(fps: Int) = _state.update { it.copy(send = it.send.copy(fps = fps)) }

    /**
     * 读用户选中的文件。[read] 在 IO 线程上调用（安卓那边是 [AndroidTransferFiles.read]）；
     * 读的过程中再选一次，前一次的结果作废。
     */
    fun loadFile(read: () -> FileRead) {
        stopSending()
        loadJob?.cancel()
        _state.update { it.copy(send = it.send.copy(kind = PayloadKind.FILE, loading = true, noPicker = false)) }
        refreshPreview()
        loadJob = viewModelScope.launch {
            val result = withContext(io) { read() }
            when (result) {
                is FileRead.Ok -> {
                    fileData = result.data
                    editSend { it.copy(file = PickedFile(result.name, result.data.size), fileIssue = null, loading = false) }
                }
                is FileRead.TooLarge -> {
                    fileData = null
                    editSend { it.copy(file = PickedFile(result.name, 0), fileIssue = FileIssue.TOO_LARGE, loading = false) }
                }
                FileRead.Unreadable -> {
                    fileData = null
                    editSend { it.copy(file = null, fileIssue = FileIssue.UNREADABLE, loading = false) }
                }
            }
        }
    }

    /** 文件选择器打不开（系统里没有）。已经选好的文件不动，照样能发。 */
    fun onPickFailed() = editSend { it.copy(kind = PayloadKind.FILE, noPicker = true) }

    /**
     * 开始播放：打包、切块，按设定的帧率一帧帧编成码。内容不就绪时什么也不做。
     * 从第 0 帧开始，和没播放时画着的那一帧相同，点开始时码不会闪一下。
     * 播放中换速度，下一帧就按新的间隔；换码或密度，按新的块大小重新切块、换一个会话号接着播（对面从头收）。
     */
    fun startSending() {
        val send = _state.value.send
        if (!send.ready || send.playing) return
        val content = sendContent(send) ?: return
        previewJob?.cancel()
        val firstSession = sessionId
        _state.update { it.copy(send = it.send.copy(playing = true)) }
        sendJob = viewModelScope.launch(compute) {
            // 就绪时已经查过大小，这里不该是 null；万一是，就当没开始
            val stream = TransferContainer.pack(content)
            if (stream == null) {
                _state.update { it.copy(send = it.send.copy(playing = false)) }
                return@launch
            }
            var code = _state.value.send.code
            var encoder = FountainEncoder(stream, _state.value.send.blockSize, firstSession)
            var seq = 0L
            var next = clock()
            while (isActive) {
                val settings = _state.value.send
                if (settings.code != code || settings.blockSize != encoder.blockSize) {
                    code = settings.code
                    encoder = FountainEncoder(stream, settings.blockSize, sessionId)
                    seq = 0
                }
                val period = 1_000_000_000L / settings.fps
                val image = CodeImage.of(code, encoder.frame(seq).toBytes())
                if (image == null) {
                    // 三档帧长都放得进二维码，不该走到这里；万一走到，停下而不是一直白屏
                    _state.update { it.copy(send = it.send.copy(playing = false)) }
                    break
                }
                if (!isActive) break
                _sendFrame.value = SendFrame(image, seq, encoder.k)
                seq++
                next += period
                val waitMillis = (next - clock()) / 1_000_000
                if (waitMillis > 0) {
                    delay(waitMillis)
                } else {
                    // 落后了（编码慢、被系统挂起过）：从现在重新计，不连着补发
                    next = clock()
                    yield()
                }
            }
        }
    }

    /** 停止播放。点停止、退后台、离开页面、改内容都走这里。 */
    fun stopSending() {
        sendJob?.cancel()
        sendJob = null
        if (_state.value.send.playing) _state.update { it.copy(send = it.send.copy(playing = false)) }
        refreshPreview()
    }

    /** 现在要发的内容；还不能发时为 null。 */
    private fun sendContent(send: SendUiState): TransferContent? = when {
        !send.ready -> null
        send.kind == PayloadKind.TEXT -> TransferContent.Text(send.sendText)
        else -> {
            val name = send.file?.name
            val data = fileData
            if (name != null && data != null) TransferContent.File(name, data) else null
        }
    }

    /** 没在播放时，读数区画当前内容的第 0 帧；内容还不能发时清空。编码放在 [compute] 上，结果回主线程再写。 */
    private fun refreshPreview() {
        previewJob?.cancel()
        val send = _state.value.send
        if (send.playing) return
        val content = sendContent(send)
        if (content == null) {
            _sendFrame.value = null
            return
        }
        val session = sessionId
        previewJob = viewModelScope.launch {
            val frame = withContext(compute) {
                val stream = TransferContainer.pack(content) ?: return@withContext null
                val encoder = FountainEncoder(stream, send.blockSize, session)
                CodeImage.of(send.code, encoder.frame(0).toBytes())?.let { SendFrame(it, 0, encoder.k) }
            }
            // 已经被下一次刷新或开始播放取消时，这里不会走到
            _sendFrame.value = frame
        }
    }

    /** 退到后台：发送立即停。接收由相机会话自己停。 */
    fun onBackground() = stopSending()

    private inline fun editSend(change: (SendUiState) -> SendUiState) {
        val before = _state.value.send
        if (change(before) == before) return
        // 码就画在内容上面：播放中改了内容先停下，免得播的和下面写的不是一回事
        if (before.playing) stopSending()
        sessionId = random.nextInt(SESSION_IDS)
        _state.update { it.copy(send = change(it.send)) }
        refreshPreview()
    }

    // ── 接收 ──

    /** 分析器当前在用的代数；主线程只写一次加一，分析线程读。 */
    @Volatile
    private var generation = 0

    // 以下只在相机分析线程上用
    private val reader = QRCodeReader()
    private val dotReader = DotCodeReader()

    /** 最近读到的是哪种码，以及之后连着多少帧没读到。 */
    private var lastCode = CodeKind.DOTS
    private var misses = CODE_PATIENCE
    private var luma = ByteArray(0)
    private var session = ReceiveSession()
    private var sessionGeneration = 0

    /** 相机逐帧分析：取中心正方形的亮度、读码、交给本次接收。 */
    val analyzer = FrameAnalyzer { frame -> analyze(frame) }

    internal fun analyze(frame: CameraFrame) {
        val gen = generation
        if (gen != sessionGeneration) {
            session = ReceiveSession()
            sessionGeneration = gen
        }
        val parsed = readEither(frame)
        var progress = if (parsed != null) session.offer(parsed, clock()) else session.tick(clock())
        publish(gen, progress)
        if (progress.phase == ReceivePhase.SOLVING) {
            progress = session.finish(clock())
            publish(gen, progress)
            val content = progress.content
            if (content is TransferContent.File) writeReceived(gen, content)
        }
    }

    /** 先按上次读到的那种码读；连着好几帧都读不到，另一种也试，对面可能换了码。 */
    private fun readEither(frame: CameraFrame): TransferFrame? {
        read(lastCode, frame)?.let {
            misses = 0
            return it
        }
        if (misses < CODE_PATIENCE) {
            misses++
            return null
        }
        val other = if (lastCode == CodeKind.DOTS) CodeKind.QR else CodeKind.DOTS
        return read(other, frame)?.also {
            lastCode = other
            misses = 0
        }
    }

    private fun read(kind: CodeKind, frame: CameraFrame): TransferFrame? = when (kind) {
        CodeKind.DOTS -> dotReader.read(frame)?.let(TransferFrame::parse)
        CodeKind.QR -> {
            val side = minOf(frame.width, frame.height)
            if (luma.size < side * side) luma = ByteArray(side * side)
            if (copyCenterSquare(frame.y, frame.width, frame.height, luma)) {
                QrFrameCodec.read(reader, luma, side, side)?.let(QrFrameCodec::parse)
            } else {
                null
            }
        }
    }

    /** 「重新接收」「继续接收」：清掉进度，分析器下一帧换新的一次接收。 */
    fun restartReceive() {
        generation += 1
        val gen = generation
        _state.update { it.copy(receive = ReceiveUiState(generation = gen)) }
    }

    fun onCopied() = setOutcome(ReceiveOutcome.COPIED)

    fun onShareFailed() = setOutcome(ReceiveOutcome.SHARE_FAILED)

    /** 「保存到…」的系统界面打不开。 */
    fun onSaveFailed() = setOutcome(ReceiveOutcome.SAVE_FAILED)

    /** 把收到的文件复制到「保存到…」选的位置；[copy] 在 IO 线程上调用。 */
    fun saveReceived(copy: (File) -> Unit) {
        val receive = _state.value.receive
        val file = receive.savedFile ?: return
        val gen = receive.generation
        viewModelScope.launch {
            val ok = withContext(io) {
                try {
                    copy(file)
                    true
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: IllegalStateException) {
                    false
                }
            }
            setOutcome(if (ok) ReceiveOutcome.SAVED else ReceiveOutcome.SAVE_FAILED, gen)
        }
    }

    private fun setOutcome(outcome: ReceiveOutcome, gen: Int = _state.value.receive.generation) {
        _state.update { s -> if (s.receive.generation == gen) s.copy(receive = s.receive.copy(outcome = outcome)) else s }
    }

    private fun publish(gen: Int, progress: ReceiveProgress) {
        _state.update { s ->
            if (s.receive.generation == gen) s.copy(receive = s.receive.copy(progress = progress)) else s
        }
    }

    private fun writeReceived(gen: Int, content: TransferContent.File) {
        viewModelScope.launch(io) {
            val file = try {
                store.write(content.name, content.data)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            _state.update { s ->
                when {
                    s.receive.generation != gen -> s
                    file != null -> s.copy(receive = s.receive.copy(savedFile = file))
                    else -> s.copy(receive = s.receive.copy(outcome = ReceiveOutcome.WRITE_FAILED))
                }
            }
        }
    }

    companion object {
        /** 会话号是 16 位。 */
        private const val SESSION_IDS = 65_536

        /** 连着多少帧读不到，才两种码都试：两种都试一遍费时间，收的过程中漏几帧很平常。 */
        private const val CODE_PATIENCE = 8

        /**
         * 把 Y 平面中心的正方形（边长 `min(w, h)`）逐行拷进 [out]。复制出缓冲区的视图来读，不动相机缓冲区的
         * position。Y 平面的 pixelStride 应当是 1，不是时返回 false（这一帧不要了）。
         */
        internal fun copyCenterSquare(plane: PlaneView, width: Int, height: Int, out: ByteArray): Boolean {
            if (plane.pixelStride != 1) return false
            val side = minOf(width, height)
            if (side <= 0 || out.size < side * side) return false
            val left = (width - side) / 2
            val top = (height - side) / 2
            val buffer = plane.buffer.duplicate()
            val needed = (top + side - 1).toLong() * plane.rowStride + left + side
            if (needed > buffer.limit()) return false
            for (row in 0 until side) {
                buffer.position((top + row) * plane.rowStride + left)
                buffer.get(out, row * side, side)
            }
            return true
        }
    }
}
