package dev.toolbox.feature.soundgen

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
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.export.Exports
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.doubleOrNull
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
 * 声音发生器的界面状态（纯数据）。
 *
 * @property stopReason 上一次不是用户自己停的原因（拔耳机、被抢焦点、打不开）；为 null 不提示。
 * @property export 导出 WAV 的进度和结果。
 */
data class SoundGenUiState(
    val settings: SoundSettings = SoundSettings(),
    val playing: Boolean = false,
    val stopReason: StopReason? = null,
    val export: WavExportState = WavExportState.Idle,
) {
    val mode: SoundMode get() = settings.mode
}

/** 扫频此刻放到哪：频率，和这一轮走了几成（0..1）。 */
data class SweepPosition(val hz: Double, val progress: Float)

/**
 * 声音发生器。参数一改就写进 [SoundGenerator]，正在放时下一个缓冲就听到：改频率相位连续，换波形、换档交叉淡变，
 * 改扫频的方式或时长从当前位置重新扫一轮。音量写进 [AudioOutput.gain]，平滑地滑过去。
 *
 * 导出 WAV（[onExport]）：在 IO 线程上用一个新的生成器把当前设置离线渲染进 `cache/exports/`（[SoundWavWriter]），
 * 不需要正在播放，也不影响正在播放的那个。写好后经 [shareRequests] 让页面打开系统分享面板。
 * 写的过程中再点一次就取消；页面关掉（[onCleared]，`viewModelScope` 取消）也取消。取消、出错时删掉没写完的文件。
 */
class SoundGenViewModel(
    context: Context,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val output = AudioOutput(context)
    private val generator = SoundGenerator(output.sampleRate)
    private val settings = MutableStateFlow(savedSettings())
    private val export = MutableStateFlow<WavExportState>(WavExportState.Idle)
    private var exportJob: Job? = null

    @Volatile
    private var exportedFile: File? = null

    private val shares = Channel<File>(Channel.CONFLATED)

    /** 写好的文件：页面收到后打开系统分享面板。 */
    val shareRequests: Flow<File> = shares.receiveAsFlow()

    val state: StateFlow<SoundGenUiState> = combine(settings, output.state, export) { s, out, ex ->
        SoundGenUiState(
            settings = s,
            playing = out.active,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
            export = ex,
        )
    }.stateInScreen(viewModelScope, SoundGenUiState(settings.value))

    /** 播放 / 停止。 */
    fun toggle() {
        if (output.state.value.active) {
            stop()
        } else {
            val s = settings.value
            generator.apply(s)
            output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
            output.start(generator)
        }
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用。 */
    fun stop() = output.stop()

    fun selectMode(mode: SoundMode) = change { it.copy(mode = mode) }

    /** 拖刻度或直接输入的频率，夹到 20–20000 Hz。 */
    fun setHz(hz: Double) = change { it.copy(hz = ToneMath.clamp(hz)) }

    fun selectWaveform(waveform: Waveform) = change { it.copy(waveform = waveform) }

    fun selectSweepMode(mode: SweepMode) = change { it.copy(sweep = it.sweep.copy(mode = mode)) }

    fun setSweepSeconds(seconds: Int) =
        change { it.copy(sweep = it.sweep.copy(seconds = seconds.coerceIn(SweepMath.MIN_SECONDS, SweepMath.MAX_SECONDS))) }

    fun selectNoise(kind: NoiseKind) = change { it.copy(noise = kind) }

    fun setLevel(db: Int) = change { it.copy(levelDb = db.coerceIn(AudioLevel.MIN_DB, AudioLevel.MAX_DB)) }

    /** 音量不记：一打开就很响会吓人。 */
    private fun savedSettings(): SoundSettings {
        val default = SoundSettings()
        return default.copy(
            mode = options.choice(OptionKey.MODE, default.mode),
            hz = options.doubleOrNull(OptionKey.HZ)?.let(ToneMath::clamp) ?: default.hz,
            waveform = options.choice(OptionKey.WAVEFORM, default.waveform),
            sweep = SweepSettings(
                mode = options.choice(OptionKey.SWEEP_MODE, default.sweep.mode),
                seconds = options.int(OptionKey.SWEEP_SECONDS, default.sweep.seconds, SweepMath.MIN_SECONDS..SweepMath.MAX_SECONDS),
            ),
            noise = options.choice(OptionKey.NOISE, default.noise),
        )
    }

    private fun save(s: SoundSettings) {
        options.put(OptionKey.MODE, s.mode)
        options.put(OptionKey.HZ, s.hz)
        options.put(OptionKey.WAVEFORM, s.waveform)
        options.put(OptionKey.SWEEP_MODE, s.sweep.mode)
        options.put(OptionKey.SWEEP_SECONDS, s.sweep.seconds)
        options.put(OptionKey.NOISE, s.noise)
    }

    private fun change(edit: (SoundSettings) -> SoundSettings) {
        val next = settings.updateAndGet(edit)
        save(next)
        generator.apply(next)
        output.gain = AudioLevel.dbToGain(next.levelDb.toDouble())
        settingsChanged()
    }

    /** 设置变了：上一次导出的结果说的已经不是现在的设置，收起（正在写的那个照常写完，按点击时的设置）。 */
    private fun settingsChanged() {
        export.update { if (it is WavExportState.Done || it is WavExportState.Failed) WavExportState.Idle else it }
    }

    /**
     * 此刻（[nanoTime]，帧时间）扬声器里放到的扫频位置；没在扫频时为 null。
     * 按 `AudioTrack` 的时间戳对齐，和耳朵听到的一致（不是生成器已经写到的位置，那要早一个缓冲）。
     */
    fun sweepAt(nanoTime: Long): SweepPosition? {
        if (settings.value.mode != SoundMode.SWEEP) return null
        val plan = generator.sweepPlan ?: return null
        val frame = output.presentedFrame(nanoTime) ?: return null
        return SweepPosition(plan.frequencyAt(frame), plan.progressAt(frame).toFloat())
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
                        SoundWavWriter.write(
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

    /** 文件名里的标题：声音的种类、频率或范围、时长、音量。 */
    private fun exportTitle(spec: WavExportSpec): String {
        val res = appContext.resources
        val s = spec.settings
        val level = SoundExportText.levelTag(s.levelDb)
        return when (s.mode) {
            SoundMode.TONE -> res.getString(
                R.string.soundgen_export_name_tone,
                res.getStringArray(R.array.soundgen_waveforms)[s.waveform.ordinal], ToneMath.formatHz(s.hz), spec.seconds, level,
            )
            SoundMode.SWEEP -> res.getString(
                R.string.soundgen_export_name_sweep,
                res.getStringArray(R.array.soundgen_sweep_modes)[s.sweep.mode.ordinal], spec.seconds, level,
            )
            SoundMode.NOISE -> res.getString(
                R.string.soundgen_export_name_noise,
                res.getStringArray(R.array.soundgen_noises)[s.noise.ordinal], spec.seconds, level,
            )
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
object SoundExportText {
    /** 文件名里的音量：「-12dBFS」「0dBFS」（ASCII 负号，文件名在别的系统上也好认）。 */
    fun levelTag(db: Int): String = "${db}dBFS"
}
