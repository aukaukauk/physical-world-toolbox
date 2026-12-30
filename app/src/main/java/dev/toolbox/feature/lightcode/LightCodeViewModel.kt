package dev.toolbox.feature.lightcode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import java.io.File
import java.io.IOException
import kotlin.random.Random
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

/**
 * 光码传输：发送时按节拍把喷泉码的帧编成彩点码交给页面；接收时相机分析器逐帧读码、消元。
 *
 * 没有上游数据源：状态直接放在一个 [MutableStateFlow] 里。界面回调都在主线程；相机分析器在分析线程上用
 * `update` 改进度（线程安全），并按 [ReceiveUiState.generation] 丢掉「重新接收」之前的结果。
 *
 * @param store 收到的文件写到哪里。
 * @param canReceive 本机有后置摄像头。
 * @param compute 发送循环（编码）跑在哪。
 * @param io 读写文件跑在哪。
 * @param clock 单调时钟（纳秒），接收速率用它。
 * @param awaitFrame 等到屏幕下一次刷新，返回那一刻（和 [clock] 同一个时钟）；换码跟着刷新走，每帧停留的时间才均匀。
 * @param log 接收时每两秒写一行实际的帧率和读码用时，调速度时看。
 */
class LightCodeViewModel(
    private val store: ReceivedFileStore,
    canReceive: Boolean = true,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val random: Random = Random.Default,
    private val clock: () -> Long = System::nanoTime,
    private val awaitFrame: suspend () -> Long,
    private val log: (String) -> Unit = {},
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val _state = MutableStateFlow(
        LightCodeUiState(
            canReceive = canReceive,
            mode = options.choice(OptionKey.MODE, TransferMode.SEND).takeIf { canReceive } ?: TransferMode.SEND,
            send = SendUiState(
                kind = options.choice(OptionKey.KIND, PayloadKind.TEXT),
                fps = options.int(OptionKey.SPEED, TransferSpeed.DEFAULT, 1..60).takeIf { it in TransferSpeed.options } ?: TransferSpeed.DEFAULT,
            ),
        ),
    )
    val state: StateFlow<LightCodeUiState> = _state.asStateFlow()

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
     * 这份内容用的会话号。内容变了才换；停下再开始还用同一个，对面接着收。只在主线程读写。
     */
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
        options.put(OptionKey.MODE, mode)
    }

    fun selectKind(kind: PayloadKind) {
        options.put(OptionKey.KIND, kind)
        editSend { it.copy(kind = kind) }
    }

    fun setText(text: String) {
        if (text == _state.value.send.text) return
        editSend { it.copy(text = text, textBytes = text.toByteArray(Charsets.UTF_8).size) }
    }

    fun selectFps(fps: Int) {
        _state.update { it.copy(send = it.send.copy(fps = fps)) }
        options.put(OptionKey.SPEED, fps)
    }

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
                    fileRead { it.copy(file = PickedFile(result.name, result.data.size), fileIssue = null, loading = false) }
                }
                is FileRead.TooLarge -> {
                    fileData = null
                    fileRead { it.copy(file = PickedFile(result.name, 0), fileIssue = FileIssue.TOO_LARGE, loading = false) }
                }
                FileRead.Unreadable -> {
                    fileData = null
                    fileRead { it.copy(file = null, fileIssue = FileIssue.UNREADABLE, loading = false) }
                }
            }
        }
    }

    /** 文件选择器打不开（系统里没有）。已经选好的文件不动，照样能发。 */
    fun onPickFailed() = editSend { it.copy(kind = PayloadKind.FILE, noPicker = true) }

    /**
     * 开始播放：打包、切块，按设定的帧率一帧帧编成码。内容不就绪时什么也不做。
     * 从第 0 帧开始，和没播放时画着的那一帧相同，点开始时码不会闪一下。
     * 播放中换速度，下一帧就按新的间隔。
     */
    fun startSending() {
        val send = _state.value.send
        if (!send.ready || send.playing) return
        val content = sendContent(send) ?: return
        previewJob?.cancel()
        val session = sessionId
        _state.update { it.copy(send = it.send.copy(playing = true)) }
        sendJob = viewModelScope.launch(compute) {
            // 就绪时已经查过大小，这里不该是 null；万一是，就当没开始
            val stream = TransferContainer.pack(content)
            if (stream == null) {
                _state.update { it.copy(send = it.send.copy(playing = false)) }
                return@launch
            }
            val encoder = FountainEncoder(stream, LightCodeFormat.blockSize, session)
            var seq = 0L
            var due = clock()
            while (isActive) {
                // 先编好，再等到该换的那次刷新
                val frame = SendFrame(encoder, seq)
                if (seq > 0) {
                    // 离该换的时刻还远时先睡着，不用跟着屏幕每次刷新都醒一趟
                    val spare = due - WAKE_EARLY_NANOS - clock()
                    if (spare > 0) delay(spare / 1_000_000)
                    var now = awaitFrame()
                    while (now < due - PACE_TOLERANCE_NANOS) now = awaitFrame()
                    // 落后太多（被系统挂起过）：从现在重新计，不连着补发
                    if (now - due > MAX_LATE_NANOS) due = now
                }
                _sendFrame.value = frame
                seq++
                due += 1_000_000_000L / _state.value.send.fps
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
                SendFrame(FountainEncoder(stream, LightCodeFormat.blockSize, session), 0)
            }
            // 已经被下一次刷新或开始播放取消时，这里不会走到
            _sendFrame.value = frame
        }
    }

    /** 退到后台：发送立即停。接收由相机会话自己停。 */
    fun onBackground() = stopSending()

    /** 文件读完了。读的过程中改发文字的，正在播的码和它无关：只记下文件，不停下，对面也不用从头收。 */
    private inline fun fileRead(change: (SendUiState) -> SendUiState) {
        if (_state.value.send.kind == PayloadKind.FILE) editSend(change) else _state.update { it.copy(send = change(it.send)) }
    }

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
    private val reader = DotCodeReader()
    private val pace = ReceivePace()
    private var session = ReceiveSession()
    private var sessionGeneration = 0

    /** 相机逐帧分析：读码、交给本次接收。 */
    val analyzer = FrameAnalyzer { frame -> analyze(frame) }

    internal fun analyze(frame: CameraFrame) {
        val gen = generation
        if (gen != sessionGeneration) {
            session = ReceiveSession()
            sessionGeneration = gen
        }
        val begin = System.nanoTime()
        val parsed = reader.read(frame)?.let(TransferFrame::parse)
        pace.add(frame, reader.stage, System.nanoTime() - begin)?.let(log)
        var progress = if (parsed != null) session.offer(parsed, clock()) else session.tick(clock())
        publish(gen, progress)
        if (progress.phase == ReceivePhase.SOLVING) {
            progress = session.finish(clock())
            val content = progress.content
            publish(gen, progress, content?.let(::receivedPreview))
            if (content is TransferContent.File) writeReceived(gen, content)
        }
    }

    /** 「重新接收」「继续接收」：清掉进度，分析器下一帧换新的一次接收。 */
    fun restartReceive() {
        generation += 1
        val gen = generation
        _state.update { it.copy(receive = ReceiveUiState(generation = gen)) }
    }

    /** 从结果卡打开预览窗口，或者关掉它。 */
    fun setPreviewOpen(open: Boolean) =
        _state.update { s -> s.copy(receive = s.receive.copy(previewOpen = open && s.receive.preview != null)) }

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

    /** [preview] 只在收完那一次给，给了就打开预览窗口。 */
    private fun publish(gen: Int, progress: ReceiveProgress, preview: ReceivedPreview? = null) {
        _state.update { s ->
            when {
                s.receive.generation != gen -> s
                preview == null -> s.copy(receive = s.receive.copy(progress = progress))
                else -> s.copy(receive = s.receive.copy(progress = progress, preview = preview, previewOpen = true))
            }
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

        /** 离该换码的时刻差这么点就算到了：刷新的时刻总有些抖动。要小于 120 Hz 屏刷新间隔的一半。 */
        private const val PACE_TOLERANCE_NANOS = 3_000_000L

        /** 该换码之前这么久就醒过来等刷新：醒得晚了十几毫秒，也还赶得上该换的那一次。 */
        private const val WAKE_EARLY_NANOS = 20_000_000L

        /** 晚了这么久就不追了。 */
        private const val MAX_LATE_NANOS = 25_000_000L
    }
}
