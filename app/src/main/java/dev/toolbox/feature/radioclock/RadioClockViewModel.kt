package dev.toolbox.feature.radioclock

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.flag
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreenWhenChanged
import java.time.DateTimeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 电波钟对时。一个 [AudioOutput]，放 [TimeCodeGenerator]：满幅（`gain = 1`）的音按授时台的码开关。
 *
 * 时间对齐：
 * - 时间来源冻结成 [TimeReference]（开机时刻对应的 UTC），系统 / 网络来源在建立时和每次开始发送前取一次，发送中不动；
 *   卫星来源拿到后一直用到离开页面（不存盘）。
 * - 开始后另起协程，用 `frameToNanos(0)` 算第 0 帧出来的时刻，换成 UTC 写进生成器的锚点（差 2 ms 以上才写）。
 *   对上之前和对上后的头 2 秒每 50 ms 查一次，之后每秒一次：开头的时间戳不准、音频时钟的漂移都靠重查纠正。
 * - 发送中卫星校时成功：先按新时间重算码表、换进生成器，再按新时间写锚点，声音不停。
 * - 满 30 分钟自动停。
 *
 * 离开页面、退到后台由页面调用 [stop]（`AudioPageEffects`）。
 *
 * @param hasSpeaker 本机有声音输出；没有时页面只显示「本机不支持」。
 * @param gnssPresent 本机有卫星定位；没有时不出「校时」。
 */
class RadioClockViewModel(
    context: Context,
    private val location: LocationSource,
    private val hasSpeaker: Boolean,
    private val gnssPresent: Boolean,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val output = AudioOutput(context)
    private val audioManager: AudioManager? = context.applicationContext.getSystemService(AudioManager::class.java)

    /** 系统或网络来源，建立时和每次开始发送前重取。只在主线程上读写。 */
    private var baseReference: TimeReference = readBaseReference()

    /** 卫星来源，拿到并采用后一直用到离开页面。只在主线程上读写。 */
    private var satelliteReference: TimeReference? = null

    /** 对齐协程写锚点用的来源：换来源时先换码表、再换它。只在主线程上读写。 */
    private var sendReference: TimeReference = baseReference

    /** 这一次播放的生成器、对齐协程、卫星校时协程。只在主线程上读写。 */
    private var generator: TimeCodeGenerator? = null
    private var alignJob: Job? = null
    private var satelliteJob: Job? = null

    private data class Controls(
        val settings: RadioClockSettings = RadioClockSettings(),
        val session: SendSession = SendSession(),
        val satellite: SatelliteStatus = SatelliteStatus.Idle,
        val reference: TimeReference,
    )

    private val controls = MutableStateFlow(
        Controls(
            settings = RadioClockSettings(
                station = options.choice(OptionKey.STATION, TimeStation.BPC),
                alternateTone = options.flag(OptionKey.ALTERNATE_TONE, false),
                square = options.flag(OptionKey.WAVEFORM, false),
            ),
            reference = baseReference,
        ),
    )

    /** 只在拼界面状态的那个协程里用。 */
    private val minuteMasks = MinuteMasks()

    /** 媒体音量和它的最大值。按音量键、换耳机都会变，跟着每拍重读。 */
    private val volume = MutableStateFlow(readVolume())

    /** 每 [TICK_MILLIS] 一拍：台站时间、秒号、媒体音量。页面不订阅时停。 */
    private val ticks: Flow<Long> = flow {
        while (true) {
            volume.value = readVolume()
            emit(SystemClock.elapsedRealtimeNanos())
            delay(TICK_MILLIS)
        }
    }

    /** 每拍都要问系统音量、算一遍台站时间，放在后台；大多数拍的结果和上一拍一样，不用叫醒界面。 */
    val state: StateFlow<RadioClockUiState> = combine(
        controls,
        output.state,
        observeOutputRoute(context),
        ticks,
        volume,
    ) { c, out, predicted, elapsedNanos, level ->
        RadioClockUiState(
            supported = hasSpeaker,
            settings = c.settings,
            session = c.session,
            outputActive = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            reference = c.reference.kind,
            satellite = c.satellite,
            satelliteSupported = gnssPresent,
            clock = StationClock.of(c.settings.station, c.reference.utcMillisAt(elapsedNanos), minuteMasks::of),
            volume = level,
        )
    }.stateInScreenWhenChanged(
        viewModelScope,
        RadioClockUiState.opening(hasSpeaker, gnssPresent, baseReference.kind)
            .copy(settings = controls.value.settings, volume = volume.value),
        Dispatchers.Default,
    )

    init {
        // 输出状态不管页面订没订阅都要盯：发送中被系统停了要马上收掉对齐协程、记下原因
        viewModelScope.launch {
            output.state.collect { out ->
                val before = controls.value.session
                val after = before.onOutput(out)
                if (after != before) {
                    alignJob?.cancel()
                    alignJob = null
                    controls.update { it.copy(session = after) }
                }
            }
        }
    }

    /** 主按钮：没在发就开始，在发就停。 */
    fun toggle() {
        if (controls.value.session.active || output.state.value.active) stop() else start()
    }

    private fun start() {
        if (!hasSpeaker) return
        // 用户可能在这一页停了很久，中间系统对过时：开始前重取一次
        baseReference = readBaseReference()
        val reference = TimeReference.pick(satelliteReference, null, baseReference)
        val settings = controls.value.settings
        val gen = TimeCodeGenerator(output.sampleRate, settings.audioHz, settings.square, TimeCodeSchedule.EMPTY)
        generator = gen
        controls.update { it.copy(session = it.session.start(SystemClock.elapsedRealtimeNanos()), reference = reference) }
        output.gain = 1f
        output.start(gen)
        alignJob = viewModelScope.launch { align(gen, settings.station, reference) }
    }

    /**
     * 按 [reference] 算好码表换进 [gen]，之后一直对齐锚点，发满时间自动停。
     * 换时间来源时取消旧的、用新来源再调一次：码表换好之前旧的锚点和旧的码表仍是配套的。
     */
    private suspend fun align(gen: TimeCodeGenerator, station: TimeStation, reference: TimeReference) {
        val now = reference.utcMillisAt(SystemClock.elapsedRealtimeNanos())
        val firstMinute = Math.floorDiv(Math.floorDiv(now.toLong(), 1000L), 60L) * 60L
        gen.schedule = withContext(Dispatchers.Default) { TimeCode.schedule(station, firstMinute) }
        sendReference = reference
        var alignedAt: Long? = null
        while (true) {
            val elapsed = SystemClock.elapsedRealtimeNanos()
            if (controls.value.session.due(elapsed)) {
                autoStop()
                return
            }
            if (writeAnchor(gen) && alignedAt == null) {
                alignedAt = elapsed
                controls.update { it.copy(session = it.session.aligned()) }
            }
            delay(AnchorPolicy.intervalMillis(alignedAt, elapsed))
        }
    }

    /** 按扬声器此刻的时间戳重算锚点，差得多才写。还没有时间戳时返回 false。 */
    private fun writeAnchor(gen: TimeCodeGenerator): Boolean {
        val f0 = output.frameToNanos(0) ?: return false
        // 两种时钟紧挨着读，中间不夹别的
        val nowNano = System.nanoTime()
        val nowElapsed = SystemClock.elapsedRealtimeNanos()
        val anchor = sendReference.utcMillisAt(frameZeroElapsedNanos(f0, nowNano, nowElapsed))
        if (AnchorPolicy.shouldWrite(gen.anchorMillis, anchor)) gen.anchorMillis = anchor
        return true
    }

    private fun autoStop() {
        alignJob = null
        controls.update { it.copy(session = it.session.autoStopped()) }
        output.stop()
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用；没在发时什么也不做（上一次的停止原因留着）。 */
    fun stop() {
        if (!controls.value.session.active && !output.state.value.active) return
        alignJob?.cancel()
        alignJob = null
        controls.update { it.copy(session = it.session.stopped()) }
        output.stop()
    }

    /** 换台。发送中先停下，不自动重新开始（授时台的选项组没有禁用状态）。 */
    fun selectStation(station: TimeStation) {
        if (station == controls.value.settings.station) return
        stop()
        controls.update { it.copy(settings = it.settings.copy(station = station)) }
        options.put(OptionKey.STATION, station)
    }

    /** 换声音频率、波形。和换台一样，发送中先停下。 */
    fun selectSignal(alternateTone: Boolean, square: Boolean) {
        val now = controls.value.settings
        if (now.alternateTone == alternateTone && now.square == square) return
        stop()
        controls.update { it.copy(settings = it.settings.copy(alternateTone = alternateTone, square = square)) }
        options.put(OptionKey.ALTERNATE_TONE, alternateTone)
        options.put(OptionKey.WAVEFORM, square)
    }

    /** 调系统的媒体音量：发出去的信号有多强就看它。系统不让调时滑块留在原处。 */
    fun setVolume(level: Int) {
        val am = audioManager ?: return
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        } catch (_: SecurityException) {
            return
        }
        // 不等下一拍，滑块跟手
        volume.value = readVolume()
    }

    // ── 卫星校时 ──

    /**
     * 用卫星校时：订阅卫星定位，丢掉订阅前的旧定位，取前 [SATELLITE_SAMPLES] 次的中位数，最多等 [SATELLITE_TIMEOUT_MILLIS]。
     * 页面先确认精确位置权限和定位开关再调用。正在等时再调用一次就取消。
     */
    fun toggleSatellite() {
        if (satelliteJob?.isActive == true) {
            satelliteJob?.cancel()
            satelliteJob = null
            controls.update { it.copy(satellite = SatelliteStatus.Idle) }
            return
        }
        if (!gnssPresent) return
        controls.update { it.copy(satellite = SatelliteStatus.Waiting) }
        satelliteJob = viewModelScope.launch {
            val since = SystemClock.elapsedRealtimeNanos()
            val samples = withTimeoutOrNull(SATELLITE_TIMEOUT_MILLIS) {
                location.gnssLocations
                    .filter { it.timestampNanos >= since && it.timeMillis > 0L }
                    .take(SATELLITE_SAMPLES)
                    .toList()
            }
            val base = samples?.let { s -> TimeReference.satelliteBase(s.map { SatelliteSample(it.timeMillis, it.timestampNanos) }) }
            if (base == null) {
                controls.update { it.copy(satellite = SatelliteStatus.Failed(SatelliteError.TIMEOUT)) }
            } else {
                applySatellite(base)
            }
        }
    }

    private fun applySatellite(base: Double) {
        val verdict = TimeReference.accept(base, readNetworkReference()?.baseMillis, readSystemReference().baseMillis)
        if (verdict.accepted) {
            val reference = TimeReference(base, TimeKind.SATELLITE)
            satelliteReference = reference
            controls.update { it.copy(satellite = SatelliteStatus.Done(verdict), reference = reference) }
            retime(reference)
        } else {
            controls.update { it.copy(satellite = SatelliteStatus.Done(verdict)) }
        }
    }

    /** 发送中换了时间来源：用新来源重算码表、重新对齐，声音不停。 */
    private fun retime(reference: TimeReference) {
        val gen = generator ?: return
        if (!controls.value.session.active) return
        alignJob?.cancel()
        alignJob = viewModelScope.launch { align(gen, controls.value.settings.station, reference) }
    }

    /** 页面要精确位置权限没要到（或定位开关关着）。 */
    fun onSatelliteDeclined(permission: PermissionUiState) {
        controls.update { it.copy(satellite = SatelliteStatus.Failed(SatelliteError.declined(permission))) }
    }

    /**
     * 页面不在前台了（退到后台、锁屏、被别的页面盖住）：正在等卫星就取消，写「被打断」。
     * 退到后台时数据源已经关了定位，再等下去只会在回来后显示成超时。配置变化重建页面时不调用。
     */
    fun onPageHidden() {
        if (satelliteJob?.isActive != true) return
        satelliteJob?.cancel()
        satelliteJob = null
        controls.update { it.copy(satellite = SatelliteStatus.Failed(SatelliteError.INTERRUPTED)) }
    }

    // ── 读系统 ──

    private fun readBaseReference(): TimeReference = TimeReference.pick(null, readNetworkReference(), readSystemReference())

    private fun readSystemReference(): TimeReference {
        val utc = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        return TimeReference(TimeReference.base(utc, elapsed), TimeKind.SYSTEM)
    }

    /** 系统上次联网对到的时间（Android 13 起）；拿不到为 null。不做网络请求。 */
    private fun readNetworkReference(): TimeReference? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            val clock = SystemClock.currentNetworkTimeClock()
            val utc = clock.millis()
            val elapsed = SystemClock.elapsedRealtimeNanos()
            TimeReference(TimeReference.base(utc, elapsed), TimeKind.NETWORK)
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun readVolume(): Pair<Int, Int>? {
        val am = audioManager ?: return null
        return runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) to am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrNull()
    }

    override fun onCleared() {
        // viewModelScope 已经取消：对齐和卫星校时的协程都停了
        output.release()
    }

    companion object {
        const val TICK_MILLIS = 200L
        const val SATELLITE_TIMEOUT_MILLIS = 90_000L
        const val SATELLITE_SAMPLES = 3
    }
}
