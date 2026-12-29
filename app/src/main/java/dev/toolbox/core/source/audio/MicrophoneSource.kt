package dev.toolbox.core.source.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.plus

/**
 * 一帧麦克风采样。
 *
 * @property samples 单声道 PCM，归一化到 −1..1。
 * @property sampleRateHz 采样率，目标 48 000。
 * @property audioSource 这一帧实际来自哪个音源。两种音源的标称灵敏度不同，换算声压级要按它取偏移。
 */
class AudioFrame(
    val samples: FloatArray,
    val sampleRateHz: Int,
    override val timestampNanos: Long,
    val audioSource: MicAudioSource = MicAudioSource.VOICE_RECOGNITION,
) : Reading

/** 采集用的系统音源。都尽量绕开系统的降噪和自动增益。 */
enum class MicAudioSource(val androidSource: Int, @StringRes val label: Int) {
    /** `MediaRecorder.AudioSource.UNPROCESSED`：不做任何处理。机型声明支持时才用。 */
    UNPROCESSED(MediaRecorder.AudioSource.UNPROCESSED, R.string.sound_source_unprocessed),

    /** `VOICE_RECOGNITION`：CDD 要求关闭降噪和自动增益，频响基本平直。所有机型都有。 */
    VOICE_RECOGNITION(MediaRecorder.AudioSource.VOICE_RECOGNITION, R.string.sound_source_voice_recognition),
}

/**
 * 麦克风的硬件信息：用了哪个音源、实际采样率。
 *
 * @param builtInName 内置麦克风的名字。要跨进程问音频服务，而数据源在应用启动时就在主线程上建好，
 *   所以等真有人看 [name] 时才去问。
 */
data class MicrophoneInfo(
    private val builtInName: Lazy<String>,
    override val vendor: String,
    val sampleRateHz: Int,
    /** 实际用上的音源，如「未处理」或「语音识别」。 */
    val audioSourceName: String,
    /** 实际用上的音源。打开前是按系统声明预计会用的那个。 */
    val audioSource: MicAudioSource = MicAudioSource.VOICE_RECOGNITION,
    /** 系统是否声明支持「未处理」音源。 */
    val unprocessedSupported: Boolean = false,
) : SourceInfo {
    override val name: String get() = builtInName.value
}

/**
 * 麦克风数据源：48 kHz 单声道 16 位 `AudioRecord`，每帧 20 ms（960 个采样）。
 *
 * - 音源：系统声明支持 `UNPROCESSED` 时用它，否则（或者打开失败时）用 `VOICE_RECOGNITION`。
 *   实际用的是哪个见 [info]。
 * - 第一个订阅者到来时打开，没有订阅者或 app 不在前台时立即 stop + release（[shareWhileForeground]）。
 * - 打开和关闭（`AudioRecord` 构造、`startRecording`、`stop`、`release`）都在一条专用的后台线程上，
 *   一次一个：这几步会阻塞几十到几百毫秒，不能放在主线程（页面转场会卡），也不该占 Default 的计算线程。
 *   关掉旧的一次之后才会打开新的一次。
 * - 采集在一条独立的高优先级线程上做阻塞读，不占主线程。读到的每一帧交给 [frameDispatcher]，分给各个订阅者。
 * - 没有 RECORD_AUDIO 权限、或者打不开（被别的 app 占用、机型不支持）时，流直接结束，不抛异常。
 *
 * 日志标签 `MicrophoneSource` 打印每次打开和释放，以及在哪条线程上做的。
 */
class MicrophoneSource(
    private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<AudioFrame> {
    override val key: SourceKey = DataSourceId.MICROPHONE.key
    override val id = DataSourceId.MICROPHONE

    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)

    private val unprocessedSupported: Boolean =
        runCatching { audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true" }
            .getOrDefault(false)

    @Volatile
    private var currentInfo: MicrophoneInfo = MicrophoneInfo(
        builtInName = lazy { builtInMicName() },
        vendor = "",
        sampleRateHz = PREFERRED_SAMPLE_RATE,
        audioSourceName = sourceName(preferredSources().first()),
        audioSource = preferredSources().first(),
        unprocessedSupported = unprocessedSupported,
    )

    /** 打开之后反映实际用上的音源和采样率。打开之前是按系统声明预计的值；要实际值看 [status]。 */
    override val info: MicrophoneInfo get() = currentInfo

    private val statusFlow = MutableStateFlow<MicStatus>(MicStatus.Idle)

    /** 打开、录音中、打不开 / 中途出错。页面据此显示原因和「重试」。 */
    val status: StateFlow<MicStatus> = statusFlow.asStateFlow()

    /** 第几次尝试打开；[retry] 加一，让上游重新开一次。 */
    private val attempts = MutableStateFlow(0)

    /** 打不开或中途出错之后重新打开。正在录音时调用没有效果。 */
    fun retry() {
        if (statusFlow.value is MicStatus.Failed) attempts.update { it + 1 }
    }

    /**
     * 打开、关闭麦克风用的线程：IO 池里限一条，阻塞调用（构造、`startRecording`、`stop` + 等读线程退出、`release`）
     * 在这里排队。会话的 `callbackFlow` 整个跑在这上面，所以 `awaitClose` 里的释放也在这里。
     */
    private val openCloseThread = Dispatchers.IO.limitedParallelism(1, "microphone-open-close")

    /**
     * 收帧、分给订阅者都在这一条上，一次一件；页面分析每一帧、拼界面状态也放在这里。
     *
     * 一秒 50 帧，每一帧从收下到界面状态要经过好几个协程。各走各的线程时，每一步都要再叫醒一条；都排在这一条上，
     * 一帧只叫醒一次，一口气算完。算的是 FFT 这类几百微秒到几毫秒的活，不和传感器线程共用，免得耽误传感器的读数。
     */
    val frameDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1, "microphone-frames")

    override val readings: SharedFlow<AudioFrame> =
        restartable(attempts) { session().flowOn(openCloseThread) }
            .shareWhileForeground(foreground, scope + frameDispatcher)

    /** 一次录音：打开 → 读 → 关闭。打不开或读出错时把原因写进 [status] 后结束，等 [retry]。 */
    private fun session() = callbackFlow {
        statusFlow.value = MicStatus.Opening
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "没有麦克风权限，不打开")
            statusFlow.value = MicStatus.Failed(MicFailure.OPEN_FAILED)
            close()
            return@callbackFlow
        }
        val opened = open()
        if (opened == null) {
            statusFlow.value = MicStatus.Failed(MicFailure.OPEN_FAILED)
            close()
            return@callbackFlow
        }
        val (record, source, rate) = opened
        currentInfo = currentInfo.copy(sampleRateHz = rate, audioSource = source, audioSourceName = sourceName(source))
        statusFlow.value = MicStatus.Running(source, rate, sourceName(source))

        val reader = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val frame = rate / FRAMES_PER_SECOND
            val buffer = ShortArray(frame)
            while (!Thread.currentThread().isInterrupted) {
                val n = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    // 我们自己 stop() 之后读出的错误码不算出错；还在录音状态下出错才是真的断了
                    val stoppedByUs = Thread.currentThread().isInterrupted ||
                        record.recordingState != AudioRecord.RECORDSTATE_RECORDING
                    if (!stoppedByUs) {
                        Log.w(TAG, "AudioRecord.read 出错：$n")
                        statusFlow.value = MicStatus.Failed(MicFailure.STREAM_ERROR)
                    }
                    break
                }
                if (n == 0) {
                    // stop() 之后 read 返回 0，结束
                    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) break
                    continue
                }
                val samples = FloatArray(n) { buffer[it] / 32768f }
                trySend(AudioFrame(samples, rate, SystemClock.elapsedRealtimeNanos(), source))
            }
            channel.close()
        }, "microphone")
        reader.start()
        Log.i(TAG, "open source=$source rate=$rate thread=${threadLabel()}")

        awaitClose {
            reader.interrupt()
            // stop() 让阻塞中的 read 返回，然后等线程退出再 release，避免读一个已释放的对象
            runCatching { record.stop() }
            runCatching { reader.join(READER_JOIN_MILLIS) }
            record.release()
            // 正常关闭（没人订阅、退到后台）回到 Idle；出错的原因留着给页面看
            statusFlow.update { if (it is MicStatus.Failed) it else MicStatus.Idle }
            Log.i(TAG, "release thread=${threadLabel()}")
        }
    }

    /** 当前线程名，日志用。万一在主线程上打开或释放，打一条警告：那会让页面转场卡顿。 */
    private fun threadLabel(): String {
        val name = Thread.currentThread().name
        if (Looper.myLooper() == Looper.getMainLooper()) Log.w(TAG, "在主线程上打开 / 释放麦克风")
        return name
    }

    /** 按优先级逐个尝试音源，返回第一个能开始录音的。 */
    @SuppressLint("MissingPermission")
    private fun open(): Triple<AudioRecord, MicAudioSource, Int>? {
        for (source in preferredSources()) {
            for (rate in SAMPLE_RATES) {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) continue
                // 至少 200 ms 的缓冲，读线程偶尔被耽误也不丢数据
                val bufferBytes = maxOf(min, rate / 5 * 2)
                val record = try {
                    AudioRecord(source.androidSource, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
                } catch (e: SecurityException) {
                    Log.w(TAG, "没有权限", e)
                    return null
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "参数不支持 source=$source rate=$rate", e)
                    continue
                } catch (e: UnsupportedOperationException) {
                    Log.w(TAG, "不支持 source=$source rate=$rate", e)
                    continue
                }
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    Log.w(TAG, "初始化失败 source=$source rate=$rate")
                    continue
                }
                try {
                    record.startRecording()
                } catch (e: IllegalStateException) {
                    record.release()
                    Log.w(TAG, "startRecording 失败 source=$source", e)
                    continue
                }
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    // 麦克风被别的 app 占用时常见
                    runCatching { record.stop() }
                    record.release()
                    Log.w(TAG, "没有进入录音状态 source=$source")
                    continue
                }
                return Triple(record, source, rate)
            }
        }
        Log.w(TAG, "所有音源都打不开")
        return null
    }

    private fun preferredSources(): List<MicAudioSource> =
        if (unprocessedSupported) {
            listOf(MicAudioSource.UNPROCESSED, MicAudioSource.VOICE_RECOGNITION)
        } else {
            listOf(MicAudioSource.VOICE_RECOGNITION)
        }

    private fun sourceName(source: MicAudioSource): String = context.getString(source.label)

    private fun builtInMicName(): String = runCatching {
        audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)
            ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?.productName?.toString()
    }.getOrNull().orEmpty()

    private companion object {
        const val TAG = "MicrophoneSource"
        const val PREFERRED_SAMPLE_RATE = 48_000

        /** 48 kHz 优先；极少数机型不支持时退到 44.1 kHz，实际值写进 [AudioFrame.sampleRateHz]。 */
        val SAMPLE_RATES = intArrayOf(48_000, 44_100)

        /** 每秒 50 帧，一帧 20 ms。 */
        const val FRAMES_PER_SECOND = 50
        const val READER_JOIN_MILLIS = 500L
    }
}
