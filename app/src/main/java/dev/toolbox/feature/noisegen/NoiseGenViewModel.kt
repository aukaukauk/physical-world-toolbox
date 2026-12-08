package dev.toolbox.feature.noisegen

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.R
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.export.Exports
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.stateInScreen
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 用户设定的参数。 */
data class NoiseSettings(
    val kind: NoiseKind = NoiseKind.WHITE,
    val sweep: SweepSettings = SweepSettings(),
    val levelDb: Int = AudioLevel.DEFAULT_DB,
)

/** 导出 WAV 进行到哪。 */
sealed interface WavExportState {
    data object Idle : WavExportState

    /** 正在后台写，[progress] 0..1。 */
    data class Writing(val progress: Float) : WavExportState

    /** 写好了（已经交给分享面板）。[notice] 是之后分享 / 另存的结果。 */
    data class Done(val fileName: String, val bytes: Long, val notice: ExportNotice? = null) : WavExportState

    /** 没写成。[neededBytes] 是这个文件要的空间。 */
    data class Failed(val reason: ExportFailure, val neededBytes: Long) : WavExportState
}

enum class ExportFailure {
    /** 存储空间不够。 */
    NO_SPACE,

    /** 其他写文件的错误。 */
    WRITE_FAILED,
}

/** 写好之后分享、另存的结果。 */
enum class ExportNotice { SHARE_FAILED, SAVED, SAVE_FAILED }

/**
 * 噪声 / 扫频的界面状态（纯数据）。
 *
 * @property sampleRate 播放和导出的采样率（`AudioOutput.sampleRate`）。
 * @property export 导出 WAV 的进度和结果。
 */
data class NoiseGenUiState(
    val settings: NoiseSettings = NoiseSettings(),
    val playing: Boolean = false,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val stopReason: StopReason? = null,
    val sampleRate: Int = 48_000,
    val export: WavExportState = WavExportState.Idle,
) {
    val kind: NoiseKind get() = settings.kind
    val canLevelDown: Boolean get() = settings.levelDb > AudioLevel.MIN_DB
    val canLevelUp: Boolean get() = settings.levelDb < AudioLevel.MAX_DB
    val canShorten: Boolean get() = settings.sweep.seconds > NoiseMath.MIN_SWEEP_SECONDS
    val canLengthen: Boolean get() = settings.sweep.seconds < NoiseMath.MAX_SWEEP_SECONDS
    val loud: Boolean get() = settings.levelDb >= AudioLevel.LOUD_DB

    /** 现在点「导出 WAV」会导出什么（时长、大小）。 */
    val exportSpec: WavExportSpec get() = WavExportSpec(settings, sampleRate)
}

/**
 * 噪声 / 扫频。参数一改就写进 [NoiseGenerator]（`@Volatile` 字段），正在放时下一个缓冲生效：
 * 换类型交叉淡变，改扫频模式或时长从当前位置重新扫一轮。电平写进 [AudioOutput.gain]。
 *
 * 导出 WAV（[onExport]）：在 IO 线程上用一个新的生成器把当前设置离线渲染进 `cache/exports/`（[NoiseWavWriter]），
 * 不需要正在播放，也不影响正在播放的那个。写好后经 [shareRequests] 让页面打开系统分享面板。
 * 写的过程中再点一次就取消；页面关掉（[onCleared]，`viewModelScope` 取消）也取消。取消、出错时删掉没写完的文件。
 */
class NoiseGenViewModel(context: Context) : ViewModel() {

    private val appContext = context.applicationContext
    private val output = AudioOutput(context)
    private val generator = NoiseGenerator(output.sampleRate)
    private val settings = MutableStateFlow(NoiseSettings())
    private val export = MutableStateFlow<WavExportState>(WavExportState.Idle)
    private var exportJob: Job? = null

    @Volatile
    private var exportedFile: File? = null

    private val shares = Channel<File>(Channel.CONFLATED)

    /** 写好的文件：页面收到后打开系统分享面板。 */
    val shareRequests: Flow<File> = shares.receiveAsFlow()

    val state: StateFlow<NoiseGenUiState> = combine(
        settings,
        output.state,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
        export,
    ) { s, out, predicted, ex ->
        NoiseGenUiState(
            settings = s,
            playing = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
            sampleRate = output.sampleRate,
            export = ex,
        )
    }.stateInScreen(viewModelScope, NoiseGenUiState(sampleRate = output.sampleRate))

    fun toggle() {
        if (output.state.value.active) {
            stop()
        } else {
            val s = settings.value
            generator.kind = s.kind
            generator.sweep = s.sweep
            output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
            output.start(generator)
        }
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用。 */
    fun stop() = output.stop()

    fun selectKind(kind: NoiseKind) {
        settings.update { it.copy(kind = kind) }
        generator.kind = kind
        settingsChanged()
    }

    fun selectSweepMode(mode: SweepMode) = updateSweep { it.copy(mode = mode) }

    fun stepSweepSeconds(up: Boolean) = updateSweep { it.copy(seconds = NoiseMath.stepSweepSeconds(it.seconds, up)) }

    private fun updateSweep(change: (SweepSettings) -> SweepSettings) {
        val next = change(settings.value.sweep)
        settings.update { it.copy(sweep = next) }
        generator.sweep = next
        settingsChanged()
    }

    fun stepLevel(up: Boolean) = enterLevel(AudioLevel.stepDb(settings.value.levelDb, up))

    /** 直接输入的电平（已经夹到范围里）。 */
    fun enterLevel(db: Int) {
        settings.update { it.copy(levelDb = db) }
        output.gain = AudioLevel.dbToGain(db.toDouble())
        settingsChanged()
    }

    /** 设置变了：上一次导出的结果说的已经不是现在的设置，收起（正在写的那个照常写完，按点击时的设置）。 */
    private fun settingsChanged() {
        export.update { if (it is WavExportState.Done || it is WavExportState.Failed) WavExportState.Idle else it }
    }

    /**
     * 此刻（[nanoTime]，帧时间）扬声器里放到的扫频频率；没在扫频时为 null。
     * 按 `AudioTrack` 的时间戳对齐，和耳朵听到的一致（不是生成器已经写到的位置，那要早一个缓冲）。
     */
    fun sweepHzAt(nanoTime: Long): Double? {
        if (settings.value.kind != NoiseKind.SWEEP) return null
        val plan = generator.plan ?: return null
        val frame = output.presentedFrame(nanoTime) ?: return null
        return plan.frequencyAt(frame)
    }

    /** 「导出 WAV」：没在导出就按当前设置开始；正在导出就取消。 */
    fun onExport() {
        exportJob?.let { job ->
            if (job.isActive) {
                job.cancel()
                return
            }
        }
        val spec = WavExportSpec(settings.value, output.sampleRate)
        val name = exportFileName(exportTitle(spec), "wav", System.currentTimeMillis())
        export.value = WavExportState.Writing(0f)
        exportJob = viewModelScope.launch {
            var file: File? = null
            var complete = false
            try {
                withContext(Dispatchers.IO) {
                    val f = Exports.newFile(appContext, name).also { file = it }
                    if (allocatableBytes(f) < spec.fileBytes + SPACE_MARGIN_BYTES) throw NoSpaceException()
                    var shown = -1
                    f.outputStream().buffered(WRITE_BUFFER_BYTES).use { out ->
                        NoiseWavWriter.write(
                            spec,
                            out,
                            checkCancelled = { ensureActive() },
                            onProgress = { p ->
                                val pct = (p * 100).toInt()
                                if (pct != shown) {
                                    shown = pct
                                    export.value = WavExportState.Writing(p)
                                }
                            },
                        )
                    }
                }
                complete = true
                exportedFile = file
                export.value = WavExportState.Done(name, spec.fileBytes)
                file?.let { shares.trySend(it) }
            } catch (e: CancellationException) {
                export.value = WavExportState.Idle
                throw e
            } catch (_: NoSpaceException) {
                export.value = WavExportState.Failed(ExportFailure.NO_SPACE, spec.fileBytes)
            } catch (e: IOException) {
                val noSpace = e.message?.contains("ENOSPC") == true
                export.value = WavExportState.Failed(if (noSpace) ExportFailure.NO_SPACE else ExportFailure.WRITE_FAILED, spec.fileBytes)
            } catch (_: Exception) {
                export.value = WavExportState.Failed(ExportFailure.WRITE_FAILED, spec.fileBytes)
            } finally {
                if (!complete) file?.let { f -> withContext(NonCancellable + Dispatchers.IO) { f.delete() } }
            }
        }
    }

    /** [file] 所在的卷还能写多少字节（算上系统可以替我们清掉的缓存）；查不到时不拦，写的时候出错再说。 */
    private fun allocatableBytes(file: File): Long = runCatching {
        val storage = appContext.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(file.parentFile ?: file))
    }.getOrDefault(Long.MAX_VALUE)

    /** 再分享一次刚写好的文件。 */
    fun shareAgain() {
        exportedFile?.takeIf { it.isFile }?.let { shares.trySend(it) } ?: notice(ExportNotice.SHARE_FAILED)
    }

    /** 没有能接收的应用。 */
    fun onShareFailed() = notice(ExportNotice.SHARE_FAILED)

    /** 「保存到…」的建议文件名：刚写好的那个。 */
    fun exportedFileName(): String? = exportedFile?.name

    /** 文档选择器选好了位置：在 IO 线程上复制过去。 */
    fun saveTo(resolver: ContentResolver, target: Uri) {
        val file = exportedFile ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(Dispatchers.IO) { Exports.copyTo(resolver, file, target) } }.isSuccess
            notice(if (ok) ExportNotice.SAVED else ExportNotice.SAVE_FAILED)
        }
    }

    private fun notice(n: ExportNotice) {
        export.update { if (it is WavExportState.Done) it.copy(notice = n) else it }
    }

    /** 文件名里的标题：种类、扫频的模式和范围、时长、电平。 */
    private fun exportTitle(spec: WavExportSpec): String {
        val res = appContext.resources
        val level = NoiseExportText.levelTag(spec.settings.levelDb)
        return if (spec.kind == NoiseKind.SWEEP) {
            val mode = res.getStringArray(R.array.noisegen_sweep_modes)[spec.settings.sweep.mode.ordinal]
            res.getString(R.string.noisegen_export_name_sweep, mode, spec.seconds, level)
        } else {
            val kind = res.getStringArray(R.array.noisegen_kinds)[spec.kind.ordinal]
            res.getString(R.string.noisegen_export_name_noise, kind, spec.seconds, level)
        }
    }

    override fun onCleared() {
        // viewModelScope 已经取消：正在写的导出会停下并删掉没写完的文件
        output.release()
    }

    private class NoSpaceException : IOException()

    private companion object {
        /** 写之前至少要多留出的空间。 */
        const val SPACE_MARGIN_BYTES = 2L * 1024 * 1024
        const val WRITE_BUFFER_BYTES = 64 * 1024
    }
}

/** 导出相关的文字（纯函数）。 */
object NoiseExportText {
    /** 文件名里的电平：「-12dBFS」「0dBFS」（ASCII 负号，文件名在别的系统上也好认）。 */
    fun levelTag(db: Int): String = "${db}dBFS"

    /** 「48 kHz」「44.1 kHz」。 */
    fun sampleRate(hz: Int): String =
        if (hz % 1000 == 0) "${hz / 1000} kHz" else String.format(java.util.Locale.ROOT, "%.1f kHz", hz / 1000.0)
}
