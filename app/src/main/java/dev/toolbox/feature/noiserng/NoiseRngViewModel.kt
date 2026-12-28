package dev.toolbox.feature.noiserng

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.flag
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 麦克风：读数、状态、打不开后重试。 */
class MicInput(val readings: Flow<AudioFrame>, val status: StateFlow<MicStatus>, val retry: () -> Unit)

/** 一个计入熵的运动传感器：读数、系统报的分辨率。 */
class SensorInput(val readings: Flow<SensorReading>, val resolution: Float)

/** 页面上的选择。数字总是合法的：改一头越过另一头时，另一头跟着走。 */
data class NoiseSettings(
    val mode: NoiseMode = NoiseMode.INTEGER,
    val min: Int = 1,
    val max: Int = 100,
    val count: Int = 1,
    val passwordLength: Int = 16,
    val charset: PasswordCharset = PasswordCharset.LETTERS_DIGITS,
    /** 下标对应 [HEX_SIZES]；默认 16 字节。 */
    val hexSize: Int = 1,
) {
    fun withMin(value: Int): NoiseSettings {
        val v = value.coerceIn(-NoiseParams.INT_LIMIT, NoiseParams.INT_LIMIT)
        return copy(min = v, max = maxOf(max, v))
    }

    fun withMax(value: Int): NoiseSettings {
        val v = value.coerceIn(-NoiseParams.INT_LIMIT, NoiseParams.INT_LIMIT)
        return copy(max = v, min = minOf(min, v))
    }

    /** 真正抽几个：范围小的时候不够 [count] 个。 */
    val effectiveCount: Int get() = count.coerceIn(1, DrawRequest.Integer.maxCount(min, max))

    /** 按现在的设置要抽什么。 */
    val request: DrawRequest
        get() = when (mode) {
            NoiseMode.INTEGER -> DrawRequest.Integer(min, max, effectiveCount)
            NoiseMode.PASSWORD -> DrawRequest.Password(passwordLength, charset)
            NoiseMode.HEX -> DrawRequest.Hex(HEX_SIZES[hexSize])
            NoiseMode.COIN -> DrawRequest.Coin
        }
}

/** 相机、麦克风的开关：[wanted] 是页面上的开关，[permitted] 是系统权限，[failed] 是打不开。 */
data class SwitchControl(val present: Boolean, val wanted: Boolean, val permitted: Boolean, val failed: Boolean = false) {
    /** 正在用（或者想用但打不开）。 */
    val on: Boolean get() = present && wanted && permitted
}

/**
 * 页面上一个源的样子。
 *
 * @property active 收到过数据；没有的（本机没有、没开、还没来数据）画成淡的。
 * @property filling 正在攒数据，格子往里流。
 */
data class SourceView(val source: NoiseSource, val active: Boolean, val filling: Boolean)

/** 页面的全部状态。 */
data class NoiseRngUiState(
    val settings: NoiseSettings,
    val sources: List<SourceView>,
    /** 当前用法最近一次的结果。 */
    val result: DrawResult?,
    /** 一共出过几次结果；变大了就是刚出了一个新的。 */
    val drawCount: Int,
    val pending: Boolean,
    val history: List<DrawResult>,
    val camera: SwitchControl,
    val mic: SwitchControl,
    val copied: Boolean,
)

/** 界面状态归约：纯函数，单元测试覆盖。 */
object NoiseRngReducer {
    fun reduce(
        snapshot: NoiseSnapshot,
        settings: NoiseSettings,
        draws: DrawState,
        camera: SwitchControl,
        mic: SwitchControl,
        copied: Boolean,
    ): NoiseRngUiState = NoiseRngUiState(
        settings = settings,
        sources = NoiseSource.entries.map { source ->
            val allowed = when (source) {
                NoiseSource.CAMERA -> camera.on && !camera.failed
                NoiseSource.MIC -> mic.on && !mic.failed
                else -> true
            }
            SourceView(source, allowed && source in snapshot.running, allowed && source in snapshot.filling)
        },
        result = draws.history.firstOrNull { it.mode == settings.mode },
        drawCount = draws.history.firstOrNull()?.number ?: 0,
        pending = draws.pending != null,
        history = draws.history,
        camera = camera,
        mic = mic,
        copied = copied,
    )

    /** 要写进剪贴板的文字；整数用 ASCII 负号，密钥小写不带空格。硬币没什么可复制的。 */
    fun copyText(result: DrawResult): String? = when (val r = result.request) {
        is DrawRequest.Integer -> result.values.joinToString(", ")
        is DrawRequest.Password -> NoiseFormat.password(r.charset, result.values)
        is DrawRequest.Hex -> NoiseFormat.hex(result.values)
        DrawRequest.Coin -> null
    }
}

/**
 * 随机数。页面可见时订阅本机有的全部数据源（相机、麦克风要有权限），在一个单线程调度器上逐条交给 [NoiseEngine]；
 * 噪声格每秒最多刷新 [TRACE_HZ] 次，其余状态每秒最多 10 次。采到的东西和历史只在内存里，离开时清零。
 *
 * @param extras 只掺入的数据源，每条读数是几个数。
 * @param seed 公开种子，第一次抽取时在后台读。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoiseRngViewModel(
    private val hasCamera: Boolean,
    private val mic: MicInput?,
    private val sensors: Map<NoiseSource, SensorInput>,
    extras: Map<NoiseSource, Flow<IntArray>>,
    seed: () -> ByteArray,
    secureRandom: SecureRandom = SecureRandom(),
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    /** 引擎只在这上面碰：引擎的方法都不挂起，同一个单线程调度器上的调用天然串行，不用锁。 */
    private val engineContext = Dispatchers.Default.limitedParallelism(1, "noiserng-engine")

    private val draws = MutableStateFlow(DrawState.EMPTY)

    private val present: Map<NoiseSource, Float> = buildMap {
        if (hasCamera) put(NoiseSource.CAMERA, 0f)
        if (mic != null) put(NoiseSource.MIC, 0f)
        sensors.forEach { (s, input) -> put(s, input.resolution) }
        extras.keys.forEach { put(it, 0f) }
        put(NoiseSource.TOUCH, 0f)
        put(NoiseSource.CLOCK, 0f)
    }

    private val engine = NoiseEngine(
        sources = present,
        hash = { ToeplitzHash(seed()) },
        secureBytes = secureRandom::nextBytes,
        onDraw = { draws.value = it },
    )

    private val settings = MutableStateFlow(
        NoiseSettings().let {
            it.copy(
                mode = options.choice(OptionKey.MODE, it.mode),
                charset = options.choice(OptionKey.KIND, it.charset),
                hexSize = options.int(OptionKey.HEX_SIZE, it.hexSize, HEX_SIZES.indices),
            )
        },
    )

    // 有权限就默认开着：源越多，要全部截获越难。在页面上关掉过的记住
    private val camera =
        MutableStateFlow(SwitchControl(hasCamera, wanted = options.flag(OptionKey.CAMERA, true), permitted = false))
    private val micSwitch =
        MutableStateFlow(SwitchControl(mic != null, wanted = options.flag(OptionKey.MICROPHONE, true), permitted = false))
    private val copied = MutableStateFlow(false)
    private var copiedJob: Job? = null

    private val _traces = MutableStateFlow(NoiseTraces.EMPTY)

    /** 噪声格，只在绘制阶段读。 */
    val traces: StateFlow<NoiseTraces> = _traces.asStateFlow()

    private val cameraFrames = MutableSharedFlow<NoiseInput>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 在相机的分析线程上调用：取 64 × 64 个点就放手。到达时刻当时间戳，和别的源同一个时钟。 */
    val analyzer = FrameAnalyzer { frame -> cameraFrames.tryEmit(NoiseInput.Camera(CameraGrid.read(frame.y), clock())) }

    private val micInputs: Flow<NoiseInput> = micSwitch.map { it.on }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (on && mic != null) mic.readings.map { NoiseInput.Mic(it.samples, it.timestampNanos) } else emptyFlow()
        }

    private val sensorInputs: List<Flow<NoiseInput>> = sensors.map { (s, input) ->
        input.readings.map { NoiseInput.Sensor(s, it.values, it.timestampNanos) }
    }

    private val extraInputs: List<Flow<NoiseInput>> = extras.map { (s, readings) -> readings.map { NoiseInput.Extra(s, it) } }

    private val timer: Flow<NoiseInput> = flow {
        while (true) {
            emit(NoiseInput.Tick)
            delay(SNAPSHOT_MILLIS)
        }
    }

    private val snapshots: Flow<NoiseSnapshot> =
        merge(cameraFrames, micInputs, timer, *sensorInputs.toTypedArray(), *extraInputs.toTypedArray())
            .map { engine.accept(it, clock()) }
            .onStart {
                engine.restart(clock())
                emit(Unit)
            }
            .flowOn(engineContext)
            .perFrame(maxHz = TRACE_HZ)
            .let { ticks ->
                var last = Long.MIN_VALUE
                ticks.transform {
                    _traces.value = withContext(engineContext) { engine.traces() }
                    val now = clock()
                    if (last == Long.MIN_VALUE || now - last >= SNAPSHOT_MILLIS * 1_000_000) {
                        last = now
                        emit(withContext(engineContext) { engine.snapshot() })
                    }
                }
            }

    private val switches: Flow<Pair<SwitchControl, SwitchControl>> =
        combine(camera, micSwitch, mic?.status ?: flowOf(MicStatus.Idle)) { c, m, status ->
            c to m.copy(failed = status is MicStatus.Failed)
        }

    val state: StateFlow<NoiseRngUiState> = combine(snapshots, settings, draws, switches, copied) { snapshot, set, d, (cam, m), c ->
        NoiseRngReducer.reduce(snapshot, set, d, cam, m, c)
    }.stateInScreen(
        viewModelScope,
        NoiseRngReducer.reduce(
            NoiseSnapshot(present.keys, emptySet(), emptySet()),
            settings.value,
            DrawState.EMPTY,
            camera.value,
            micSwitch.value,
            copied = false,
        ),
    )

    fun setMode(index: Int) {
        val mode = NoiseMode.entries.getOrNull(index) ?: return
        settings.update { it.copy(mode = mode) }
        options.put(OptionKey.MODE, mode)
    }

    fun setMin(value: Int) = settings.update { it.withMin(value) }

    fun setMax(value: Int) = settings.update { it.withMax(value) }

    fun setCount(count: Int) = settings.update { it.copy(count = count.coerceIn(1, DrawRequest.Integer.maxCount(it.min, it.max))) }

    fun setPasswordLength(length: Int) = settings.update {
        it.copy(passwordLength = length.coerceIn(NoiseParams.PASSWORD_MIN, NoiseParams.PASSWORD_MAX))
    }

    fun setCharset(index: Int) {
        val charset = PasswordCharset.entries.getOrNull(index) ?: return
        settings.update { it.copy(charset = charset) }
        options.put(OptionKey.KIND, charset)
    }

    fun setHexSize(index: Int) {
        if (index !in HEX_SIZES.indices) return
        settings.update { it.copy(hexSize = index) }
        options.put(OptionKey.HEX_SIZE, index)
    }

    fun setCamera(wanted: Boolean) {
        change(NoiseSource.CAMERA, camera) { it.copy(wanted = wanted) }
        options.put(OptionKey.CAMERA, wanted)
    }

    fun setCameraPermitted(permitted: Boolean) = change(NoiseSource.CAMERA, camera) { it.copy(permitted = permitted) }

    fun setCameraFailed(failed: Boolean) = camera.update { it.copy(failed = failed) }

    fun setMic(wanted: Boolean) {
        // 上次没打开的，重新拨一下开关就再试一次
        if (wanted) mic?.let { if (it.status.value is MicStatus.Failed) it.retry() }
        change(NoiseSource.MIC, micSwitch) { it.copy(wanted = wanted) }
        options.put(OptionKey.MICROPHONE, wanted)
    }

    fun setMicPermitted(permitted: Boolean) = change(NoiseSource.MIC, micSwitch) { it.copy(permitted = permitted) }

    /** 开关变了：那条流水线从头来（旧的块作废，重放的旧帧不算）。 */
    private fun change(source: NoiseSource, switch: MutableStateFlow<SwitchControl>, to: (SwitchControl) -> SwitchControl) {
        val before = switch.value
        val after = to(before)
        if (before.on != after.on) viewModelScope.launch(engineContext) { engine.resetSource(source, clock()) }
        switch.value = after
    }

    /** 手指碰到方格的位置。时刻由引擎记进「时钟」。 */
    fun onTouch(x: Float, y: Float) = touch(x.toRawBits(), y.toRawBits())

    private fun touch(vararg values: Int) {
        val now = clock()
        viewModelScope.launch(engineContext) { engine.accept(NoiseInput.Extra(NoiseSource.TOUCH, values), now) }
    }

    /** 按现在的设置生成一次；按下的时刻也算一次触摸。 */
    fun generate() {
        val request = settings.value.request
        val pressed = clock()
        touch(pressed.toInt())
        viewModelScope.launch(engineContext) { engine.draw(request, pressed) }
    }

    /** 复制后按钮显示「已复制」两秒。 */
    fun onCopied() {
        copiedJob?.cancel()
        copied.value = true
        copiedJob = viewModelScope.launch {
            delay(COPIED_MILLIS)
            copied.value = false
        }
    }

    override fun onCleared() {
        // viewModelScope 已经取消；另起一次，在引擎线程上清零（排在所有还没跑完的调用后面）
        CoroutineScope(engineContext).launch { engine.wipe() }
    }

    companion object {
        const val COPIED_MILLIS = 2_000L
        private const val SNAPSHOT_MILLIS = 100L
        private const val TRACE_HZ = 30
    }
}
