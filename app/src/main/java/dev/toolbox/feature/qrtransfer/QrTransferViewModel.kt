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
 * 屏幕传文件：发送时按节拍把喷泉码的帧编成二维码交给页面；接收时相机分析器逐帧读码、消元。
 *
 * 没有上游数据源：状态直接放在一个 [MutableStateFlow] 里。界面回调都在主线程；相机分析器在分析线程上用
 * `update` 改进度（线程安全），并按 [ReceiveUiState.generation] 丢掉「重新接收」之前的结果。
 *
 * @param store 收到的文件写到哪里。
 * @param canReceive 本机有后置摄像头。
 * @param compute 发送循环（编码二维码）跑在哪。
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

    /** 发送中正在显示的那一帧；不在发送时为 null。每秒变好几次，只给画码的那一块收集。 */
    val sendFrame: StateFlow<SendFrame?> = _sendFrame.asStateFlow()

    // 以下三个只在主线程读写
    private var fileData: ByteArray? = null
    private var sendJob: Job? = null
    private var loadJob: Job? = null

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

    fun selectDensity(density: Density) = editSend { it.copy(density = density) }

    fun selectFps(fps: Int) = editSend { it.copy(fps = fps) }

    /**
     * 读用户选中的文件。[read] 在 IO 线程上调用（安卓那边是 [AndroidTransferFiles.read]）；
     * 读的过程中再选一次，前一次的结果作废。
     */
    fun loadFile(read: () -> FileRead) {
        stopSending()
        loadJob?.cancel()
        _state.update { it.copy(send = it.send.copy(kind = PayloadKind.FILE, loading = true, noPicker = false)) }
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

    /** 开始播放：打包、切块，按设定的帧率一帧帧编成二维码。内容不就绪时什么也不做。 */
    fun startSending() {
        val send = _state.value.send
        if (!send.ready || send.playing) return
        val content = when (send.kind) {
            PayloadKind.TEXT -> TransferContent.Text(send.text)
            PayloadKind.FILE -> TransferContent.File(send.file?.name ?: return, fileData ?: return)
        }
        val density = send.density
        val fps = send.fps
        _sendFrame.value = null
        _state.update { it.copy(send = it.send.copy(playing = true)) }
        sendJob = viewModelScope.launch(compute) {
            // 就绪时已经查过大小，这里不该是 null；万一是，就当没开始
            val stream = TransferContainer.pack(content)
            if (stream == null) {
                _state.update { it.copy(send = it.send.copy(playing = false)) }
                return@launch
            }
            val encoder = FountainEncoder(stream, density.blockSize, random.nextInt(SESSION_IDS))
            val period = 1_000_000_000L / fps
            var seq = 0L
            var next = clock()
            while (isActive) {
                val grid = QrFrameCodec.toGrid(encoder.frame(seq).toBytes())
                if (grid == null) {
                    // 三档帧长都放得进二维码，不该走到这里；万一走到，停下而不是一直白屏
                    _state.update { it.copy(send = it.send.copy(playing = false)) }
                    break
                }
                if (!isActive) break
                _sendFrame.value = SendFrame(grid, seq, encoder.k)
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

    /** 停止播放。点停止、退后台、离开页面、改内容或设置都走这里。 */
    fun stopSending() {
        sendJob?.cancel()
        sendJob = null
        _sendFrame.value = null
        if (_state.value.send.playing) _state.update { it.copy(send = it.send.copy(playing = false)) }
    }

    /** 退到后台：发送立即停。接收由相机会话自己停。 */
    fun onBackground() = stopSending()

    private inline fun editSend(change: (SendUiState) -> SendUiState) {
        // 码就画在设置上面：播放中改了内容或设置先停下，免得播的和下面写的不是一回事
        val before = _state.value.send
        if (before.playing && change(before).copy(playing = true) != before) stopSending()
        _state.update { it.copy(send = change(it.send)) }
    }

    // ── 接收 ──

    /** 分析器当前在用的代数；主线程只写一次加一，分析线程读。 */
    @Volatile
    private var generation = 0

    // 以下只在相机分析线程上用
    private val reader = QRCodeReader()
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
        val side = minOf(frame.width, frame.height)
        if (luma.size < side * side) luma = ByteArray(side * side)
        val parsed = if (copyCenterSquare(frame.y, frame.width, frame.height, luma)) {
            QrFrameCodec.read(reader, luma, side, side)?.let(QrFrameCodec::parse)
        } else {
            null
        }
        var progress = if (parsed != null) session.offer(parsed, clock()) else session.tick(clock())
        publish(gen, progress)
        if (progress.phase == ReceivePhase.SOLVING) {
            progress = session.finish(clock())
            publish(gen, progress)
            val content = progress.content
            if (content is TransferContent.File) writeReceived(gen, content)
        }
    }

    /** 「重新接收」「再收一个」：清掉进度，分析器下一帧换新的一次接收。 */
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
