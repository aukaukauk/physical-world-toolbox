package dev.toolbox.core.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import dev.toolbox.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 声音为什么停了。 */
enum class StopReason {
    /** 页面要停：点了「停止」、离开页面、退到后台。 */
    REQUESTED,

    /** 别的 app 拿走了音频焦点（来电、别的播放器开始放）。只在 [AudioFocusMode.TRANSIENT] 时会有。 */
    FOCUS_LOST,

    /** 耳机拔了、蓝牙断了：声音马上要改从扬声器出来，先停下，免得突然外放。 */
    BECOMING_NOISY,

    /** 打不开：`AudioTrack` 建不起来，或系统不给音频焦点（例如正在通话）。 */
    OPEN_FAILED,

    /** 放到一半出错（音频服务重启、生成器抛了异常）。 */
    STREAM_ERROR,
}

/** 页面上要说明的停止原因（`strings_audio.xml`）；用户自己停的为 null。 */
@get:StringRes
val StopReason.message: Int?
    get() = when (this) {
        StopReason.REQUESTED -> null
        StopReason.FOCUS_LOST -> R.string.audio_stopped_focus
        StopReason.BECOMING_NOISY -> R.string.audio_stopped_noisy
        StopReason.OPEN_FAILED -> R.string.audio_open_failed
        StopReason.STREAM_ERROR -> R.string.audio_stream_error
    }

/** [AudioOutput] 的状态。 */
sealed interface AudioOutputState {
    /** 没在放。[lastStop] 是上一次为什么停（没放过为 null）；页面据此说明「耳机拔出，已停止」之类。 */
    data class Idle(val lastStop: StopReason? = null) : AudioOutputState

    /** 正在打开（建 `AudioTrack`、要音频焦点），一般几十毫秒。 */
    data object Starting : AudioOutputState

    /** 正在出声。[route] 是 `AudioTrack` 实际走的设备，插拔耳机时更新。 */
    data class Playing(val route: OutputRoute) : AudioOutputState
}

/** 正在打开或正在出声：页面上的「播放」按钮这时显示「停止」。 */
val AudioOutputState.active: Boolean get() = this !is AudioOutputState.Idle

/** 要不要音频焦点。 */
enum class AudioFocusMode {
    /**
     * 要临时焦点（`AUDIOFOCUS_GAIN_TRANSIENT`）：别的 app 的音乐暂停；来电、别的播放器抢走焦点时这边停止（[StopReason.FOCUS_LOST]）。
     * 音调、噪声用它：测量时不该混着音乐。
     */
    TRANSIENT,

    /** 不要焦点，和别的声音混在一起放。节拍器用它：可以跟着伴奏练。 */
    NONE,
}

/**
 * @property sampleRate 采样率。所有生成器都按 48 kHz 写，系统需要时自己重采样。
 * @property channels 1 = 单声道，2 = 立体声（交错）。
 * @property fadeInMillis 开始时的淡入（升余弦），防止「啪」一声。
 * @property fadeOutMillis 停止时的淡出。
 * @property gainGlideMillis 总音量 [AudioOutput.gain] 从 0 变到 1 要多久（线性滑过去）。
 */
data class AudioOutputConfig(
    val sampleRate: Int = 48_000,
    val channels: Int = 1,
    val focus: AudioFocusMode = AudioFocusMode.TRANSIENT,
    val contentType: Int = AudioAttributes.CONTENT_TYPE_MUSIC,
    val fadeInMillis: Int = 10,
    val fadeOutMillis: Int = 25,
    val gainGlideMillis: Int = 40,
) {
    init {
        require(channels == 1 || channels == 2) { "只支持单声道或立体声：$channels" }
        require(sampleRate in 8_000..192_000)
    }
}

/**
 * 共用的声音输出：一个 `AudioTrack`（float PCM，默认 48 kHz 单声道，低延迟模式），由 [AudioGenerator] 在音频线程上写数据。
 * 声音发生器、节拍器都用它。
 *
 * ```
 * class ToneViewModel(context: Context) : ViewModel() {
 *     private val output = AudioOutput(context)                 // 一个页面一个，放在 ViewModel 里
 *     private val tone = ToneGenerator(output.sampleRate)       // 自己的 AudioGenerator，参数用 @Volatile 字段
 *     val playing = output.state.map { it.active }               // 「播放 / 停止」按钮
 *     fun play() { output.gain = AudioLevel.dbToGain(-12.0); output.start(tone) }
 *     fun stop() = output.stop()
 *     override fun onCleared() = output.release()
 * }
 * // 页面里：AudioPageEffects(playing, onStop = vm::stop)  —— 退到后台、离开页面立即停止，播放中保持亮屏
 * ```
 *
 * - **开始 / 停止无爆音**：[start] 后先淡入 [AudioOutputConfig.fadeInMillis]；[stop] 后淡出 [AudioOutputConfig.fadeOutMillis]，
 *   再补一段静音、等它放完才 `stop` + `release`。[gain] 的变化也是平滑滑过去的。
 * - **线程**：每次播放一条专用的音频线程（`THREAD_PRIORITY_URGENT_AUDIO`）：建 `AudioTrack`、要音频焦点、循环调用生成器写数据、
 *   淡出、释放，都在这条线程上，主线程不会被阻塞。上一次的淡出没做完时，下一次等它释放完再打开。
 * - **低延迟**：`PERFORMANCE_MODE_LOW_LATENCY`；缓冲先按系统的 burst（`PROPERTY_OUTPUT_FRAMES_PER_BUFFER`）的 3 倍设，
 *   出现欠载（`underrunCount` 增加）就加一个 burst，最多到容量。参数改动大约一个缓冲（十几到几十毫秒）后听到。
 * - **时间**：生成器拿到的 `startFrame` 是采样位置。[presentedFrame] 告诉你此刻扬声器里放的是第几帧，
 *   [frameToNanos] 告诉你某一帧什么时候放出来（都按 `AudioTrack.getTimestamp`，`System.nanoTime()` 时基，
 *   和 Choreographer 的帧时间同一个基准），节拍器的指示灯、振动、扫频的当前频率用它和声音对齐。
 * - **安全**：拔耳机 / 蓝牙断开（`ACTION_AUDIO_BECOMING_NOISY`，或者路由从外接设备变回扬声器）时立即停止；
 *   [AudioFocusMode.TRANSIENT] 时被抢走焦点也停止。原因在 [state] 的 [AudioOutputState.Idle.lastStop] 里。
 * - 页面离开、退到后台时一定要调 [stop]（用 [AudioPageEffects]），ViewModel 清掉时调 [release]。
 *
 * 日志标签 `AudioOutput` 打印每次打开（采样率、burst、缓冲、路由）、缓冲调整和停止原因。
 */
class AudioOutput(context: Context, val config: AudioOutputConfig = AudioOutputConfig()) {

    private val appContext: Context = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 生成器按这个采样率写。 */
    val sampleRate: Int get() = config.sampleRate

    private val stateFlow = MutableStateFlow<AudioOutputState>(AudioOutputState.Idle())

    /** 没在放 / 正在打开 / 正在出声。 */
    val state: StateFlow<AudioOutputState> = stateFlow.asStateFlow()

    /**
     * 总音量（线性，0..1），乘在生成器的输出上，变化时平滑地滑过去。任何线程都可以改，下一个缓冲生效。
     * 用 [AudioLevel.dbToGain] 从分贝换算。
     */
    @Volatile
    var gain: Float = 1f
        set(value) {
            field = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        }

    private val lock = Any()
    private val playback = PlaybackGate()

    @Volatile
    private var session: Session? = null
    private var released = false

    /**
     * 开始播放：在音频线程上打开 `AudioTrack`，淡入，之后不停调用 [generator]。
     * 已经在播放时什么也不做（返回 true）：换参数请在生成器里做。[release] 之后返回 false。
     */
    fun start(generator: AudioGenerator): Boolean = synchronized(lock) {
        if (released) return false
        val current = session
        if (current != null && !current.stopRequested) return true
        val next = Session(generator)
        session = next
        stateFlow.value = AudioOutputState.Starting
        next.thread.start()
        true
    }

    /** 淡出后停止并释放 `AudioTrack`。状态立即变成 [AudioOutputState.Idle]（[StopReason.REQUESTED]）。没在放时什么也不做。 */
    fun stop() {
        synchronized(lock) { session }?.requestStop(StopReason.REQUESTED)
    }

    /** 停止，并且以后不能再 [start]。ViewModel 的 `onCleared` 里调用。淡出仍会做完。 */
    fun release() {
        val current = synchronized(lock) {
            released = true
            session
        }
        current?.requestStop(StopReason.REQUESTED)
    }

    /**
     * 此刻（[nanoTime]，`System.nanoTime()` 时基）扬声器里放的是第几帧；没在放或还没开始出声时为 null。
     * 按 `AudioTrack.getTimestamp` 外推，误差约 1 ms；刚开始的几十毫秒里时间戳还没有时按播放头位置估。
     */
    fun presentedFrame(nanoTime: Long = System.nanoTime()): Long? = session?.clock?.frameAt(nanoTime)

    /** 第 [frame] 帧（生成器的 `startFrame` 计数）大约在什么时候从扬声器出来，`System.nanoTime()` 时基；没在放时为 null。 */
    fun frameToNanos(frame: Long): Long? = session?.clock?.nanosOf(frame)

    private fun publish(owner: Session, state: AudioOutputState) {
        synchronized(lock) {
            if (session === owner && !owner.stopRequested) stateFlow.value = state
        }
    }

    /** 一次播放从打开到释放。等候中的会话不引用上一个会话，连续启停也不会串成链。 */
    private inner class Session(private val generator: AudioGenerator) {

        val thread = Thread(::run, "audio-output")

        @Volatile
        var stopRequested = false
            private set

        @Volatile
        var clock: FrameClock? = null
            private set

        @Volatile
        private var stopReason: StopReason? = null

        /** 路由来自 `AudioTrack` 的实际设备（不是猜的）：只有这时「外接设备 → 扬声器」才算拔了耳机。 */
        @Volatile
        private var route: OutputRoute? = null

        fun requestStop(reason: StopReason) {
            synchronized(lock) {
                if (stopRequested) return
                stopReason = reason
                stopRequested = true
                if (session === this) stateFlow.value = AudioOutputState.Idle(reason)
            }
            if (reason != StopReason.REQUESTED) Log.i(TAG, "stop reason=$reason")
        }

        private fun run() {
            if (stopRequested) return
            if (!playback.play(PREVIOUS_WAIT_MILLIS, ::play)) requestStop(StopReason.OPEN_FAILED)
        }

        private fun play() {
            if (stopRequested) return
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(config.contentType)
                .build()
            val focus = requestFocus(attributes)
            if (!focus.granted) {
                Log.w(TAG, "音频焦点被拒绝")
                requestStop(StopReason.OPEN_FAILED)
                return
            }
            val noisy = registerNoisyReceiver()
            val burst = framesPerBurst()
            val track = buildTrack(attributes, burst)
            if (track == null) {
                unregister(noisy)
                abandon(focus)
                requestStop(StopReason.OPEN_FAILED)
                return
            }
            val routing = AudioRouting.OnRoutingChangedListener { router -> onRouted(router.routedDevice?.type) }
            var started = false
            try {
                track.addOnRoutingChangedListener(routing, mainHandler)
                if (stopRequested) return
                track.play()
                started = true
                val initialRoute = track.routedDevice?.type?.let(OutputRoute::fromDeviceType)
                route = initialRoute
                publish(this, AudioOutputState.Playing(initialRoute ?: guessRoute()))
                Log.i(
                    TAG,
                    "open rate=${config.sampleRate} ch=${config.channels} burst=$burst " +
                        "buffer=${track.bufferSizeInFrames}/${track.bufferCapacityInFrames} route=$initialRoute",
                )
                loop(track, burst)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "播放设备不可用", e)
                requestStop(if (started) StopReason.STREAM_ERROR else StopReason.OPEN_FAILED)
            } finally {
                cleanup(track, routing, noisy, focus)
            }
            Log.i(TAG, "release reason=$stopReason")
        }

        /** 写数据直到淡出做完；出错时提前结束。 */
        private fun loop(track: AudioTrack, burst: Int) {
            val channels = config.channels
            val rate = config.sampleRate
            val buffer = FloatArray(burst * channels)
            val fade = GainRamp(0f).apply { fadeTo(1f, rate * config.fadeInMillis / 1000) }
            val master = GainRamp(gain)
            val glide = 1f / (rate * config.gainGlideMillis / 1000f).coerceAtLeast(1f)
            val timestamp = AudioTimestamp()
            var frame = 0L
            var fadingOut = false
            var nextClockCheck = 0L
            var underruns = track.underrunCount
            while (true) {
                if (!fadingOut && stopRequested) {
                    fadingOut = true
                    fade.fadeTo(0f, rate * config.fadeOutMillis / 1000)
                }
                try {
                    generator.render(buffer, burst, frame)
                } catch (t: Throwable) {
                    Log.e(TAG, "生成器出错", t)
                    requestStop(StopReason.STREAM_ERROR)
                    buffer.fill(0f)
                }
                master.glideTo(gain, glide)
                var k = 0
                for (i in 0 until burst) {
                    val g = fade.next() * master.next()
                    for (c in 0 until channels) {
                        val v = buffer[k] * g
                        buffer[k] = if (v.isNaN()) 0f else v.coerceIn(-1f, 1f)
                        k++
                    }
                }
                val written = writePcm(buffer.size, channels) { offset, size ->
                    track.write(buffer, offset, size, AudioTrack.WRITE_BLOCKING)
                }
                if (written != buffer.size) {
                    Log.w(TAG, "write 出错：$written")
                    requestStop(StopReason.STREAM_ERROR)
                    return
                }
                frame += burst
                if (frame >= nextClockCheck) {
                    nextClockCheck = frame + CLOCK_CHECK_FRAMES
                    updateClock(track, timestamp, frame)
                    val now = track.underrunCount
                    if (now > underruns) {
                        underruns = now
                        val size = track.bufferSizeInFrames
                        if (size + burst <= track.bufferCapacityInFrames) {
                            val actual = track.setBufferSizeInFrames(size + burst)
                            Log.i(TAG, "欠载 $now 次，缓冲加到 $actual 帧")
                        }
                    }
                }
                if (fadingOut && !fade.moving) break
            }
            // 再写一段静音：淡出的尾巴被推进系统的缓冲后才停，stop / release 截掉的只是静音
            buffer.fill(0f)
            var silence = track.bufferSizeInFrames + burst
            while (silence > 0) {
                val written = writePcm(buffer.size, channels) { offset, size ->
                    track.write(buffer, offset, size, AudioTrack.WRITE_BLOCKING)
                }
                if (written != buffer.size) break
                silence -= burst
            }
        }

        /** 每二十来毫秒对一次表：时间戳有效时用它，否则先用播放头位置。 */
        private fun updateClock(track: AudioTrack, timestamp: AudioTimestamp, written: Long) {
            val ok = runCatching { track.getTimestamp(timestamp) }.getOrDefault(false)
            clock = if (ok && timestamp.framePosition > 0) {
                FrameClock(timestamp.framePosition, timestamp.nanoTime, config.sampleRate, written)
            } else {
                val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                FrameClock(head, System.nanoTime(), config.sampleRate, written)
            }
        }

        private fun onRouted(deviceType: Int?) {
            val next = deviceType?.let(OutputRoute::fromDeviceType) ?: return
            val before = route
            route = next
            if (before != null && before.external && !next.external) {
                // 声音从耳机 / 蓝牙掉回了手机：和拔耳机一样处理
                requestStop(StopReason.BECOMING_NOISY)
                return
            }
            publish(this, AudioOutputState.Playing(next))
        }

        private fun registerNoisyReceiver(): BroadcastReceiver? {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) requestStop(StopReason.BECOMING_NOISY)
                }
            }
            return runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                receiver
            }.getOrNull()
        }

        private fun unregister(receiver: BroadcastReceiver?) {
            if (receiver != null) runCatching { appContext.unregisterReceiver(receiver) }
        }

        /** 要焦点。不要焦点的模式直接算拿到了（没有请求要归还）。 */
        private fun requestFocus(attributes: AudioAttributes): Focus {
            if (config.focus == AudioFocusMode.NONE || audioManager == null) return Focus(null, granted = true)
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(
                    { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            requestStop(StopReason.FOCUS_LOST)
                        }
                    },
                    mainHandler,
                )
                .build()
            val result = runCatching { audioManager.requestAudioFocus(request) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            return Focus(request, granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        }

        private fun abandon(focus: Focus) {
            val request = focus.request
            if (request != null && focus.granted) runCatching { audioManager?.abandonAudioFocusRequest(request) }
        }

        private fun cleanup(
            track: AudioTrack,
            routing: AudioRouting.OnRoutingChangedListener,
            noisy: BroadcastReceiver?,
            focus: Focus,
        ) {
            clock = null
            runCatching { track.removeOnRoutingChangedListener(routing) }
            runCatching { track.stop() }
            runCatching { track.release() }
            unregister(noisy)
            abandon(focus)
        }

        private fun buildTrack(attributes: AudioAttributes, burst: Int): AudioTrack? {
            val mask = if (config.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(config.sampleRate)
                .setChannelMask(mask)
                .build()
            val bytesPerFrame = 4 * config.channels
            val min = AudioTrack.getMinBufferSize(config.sampleRate, mask, AudioFormat.ENCODING_PCM_FLOAT)
            // 容量留大一点（约 100 ms）给欠载时加缓冲；实际用的大小由 setBufferSizeInFrames 定
            val capacityBytes = maxOf(min, config.sampleRate / 10 * bytesPerFrame, burst * 8 * bytesPerFrame)
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(capacityBytes)
                    .build()
            } catch (e: UnsupportedOperationException) {
                Log.w(TAG, "AudioTrack 建不起来", e)
                return null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "AudioTrack 参数不支持", e)
                return null
            }
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "AudioTrack 初始化失败")
                track.release()
                return null
            }
            track.setBufferSizeInFrames(minOf(burst * INITIAL_BURSTS, track.bufferCapacityInFrames))
            return track
        }

        private fun framesPerBurst(): Int =
            audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
                ?.coerceIn(MIN_BURST, MAX_BURST) ?: DEFAULT_BURST

        private fun guessRoute(): OutputRoute {
            val outputs = runCatching { audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
            return OutputRoute.guess(outputs.map { it.type })
        }
    }

    private companion object {
        const val TAG = "AudioOutput"
        const val DEFAULT_BURST = 240
        const val MIN_BURST = 64
        const val MAX_BURST = 1024
        const val INITIAL_BURSTS = 3
        const val CLOCK_CHECK_FRAMES = 1024L
        const val PREVIOUS_WAIT_MILLIS = 1_000L
    }

    /** 要焦点的结果：[request] 拿到了要在结束时归还；不要焦点的模式为 null。 */
    private class Focus(val request: AudioFocusRequest?, val granted: Boolean)
}

/**
 * 帧号和时间的对应：第 [frame] 帧在 [nanos]（`System.nanoTime()` 时基）放出来，按 [sampleRate] 外推。
 * [written] 是已经写进去的帧数：外推不会超过它（欠载、淡出时播放头不会跑到数据前面）。纯数据，单元测试覆盖。
 */
class FrameClock(val frame: Long, val nanos: Long, val sampleRate: Int, val written: Long) {
    /** 此刻（[nanoTime]）放到第几帧，夹在 0..[written]。 */
    fun frameAt(nanoTime: Long): Long {
        val f = frame + ((nanoTime - nanos) * sampleRate.toDouble() / 1e9).toLong()
        return f.coerceIn(0L, written)
    }

    /** 第 [f] 帧什么时候放出来。 */
    fun nanosOf(f: Long): Long = nanos + ((f - frame) * 1e9 / sampleRate).toLong()
}
