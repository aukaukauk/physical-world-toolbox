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
import dev.toolbox.core.stateInScreen
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
 */
data class SourceView(val source: NoiseSource, val active: Boolean)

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
            SourceView(source, allowed && source in snapshot.running)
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
 * 随机数。页面可见时订阅本机有的全部数据源（相机、麦克风要有权限），在一个单线程调度器上逐条交给 [NoiseEngine]。
 * 哪个源攒满了就停掉哪个，全满以后什么都不开、什么都不算；生成一次把攒的用掉，又全部打开。
 * 采到的东西和历史只在内存里，离开时清零。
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

    private val _traces = MutableStateFlow(NoiseTraces.EMPTY)

    /** 噪声格，只在绘制阶段读。 */
    val traces: StateFlow<NoiseTraces> = _traces.asStateFlow()

    /** [traces] 要一直换新到什么时候、上次是什么时候换的、那时有几个源有位可画。只在 [engineContext] 上碰。 */
    private var tracesUntil = 0L
    private var tracedAt = 0L
    private var tracedSources = 0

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
        onDraw = {
            draws.value = it
            tracesUntil = if (it.pending != null) Long.MAX_VALUE else clock() + FusionPlayer.FLOW_NANOS
        },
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

    private val cameraFrames = MutableSharedFlow<TimedInput>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 在相机的分析线程上调用：取 64 × 64 个点就放手。到达时刻当时间戳，和别的源同一个时钟。 */
    val analyzer = FrameAnalyzer { frame ->
        val grid = CameraGrid.read(frame.y)
        val now = clock()
        cameraFrames.tryEmit(TimedInput(NoiseInput.Camera(grid, now), now))
    }

    /** 引擎还要不要相机的画面。不要时页面让相机歇着，开关和来源的样子都不变。 */
    val cameraWanted: Flow<Boolean> = engine.demand.map { NoiseSource.CAMERA in it.sources }.distinctUntilChanged()

    /** 开关开着、引擎也还要的时候才录。按下「生成」以后那一块只收新录的，打开以前的重放不要。 */
    private val micFrames: Flow<TimedInput> = combine(micSwitch, engine.demand) { s, d -> s.on && NoiseSource.MIC in d.sources }
        .distinctUntilChanged()
        .flatMapLatest { listening ->
            if (!listening || mic == null) return@flatMapLatest emptyFlow()
            val since = clock()
            mic.readings
                .filter { it.timestampNanos >= since }
                .map { TimedInput(NoiseInput.Mic(it.samples, it.timestampNanos), clock()) }
        }

    /** 除了相机和麦克风，别的源的读数。 */
    private val readings: Map<NoiseSource, Flow<NoiseInput>> = buildMap {
        sensors.forEach { (s, input) -> put(s, input.readings.map { NoiseInput.Sensor(s, it.values, it.timestampNanos) }) }
        extras.forEach { (s, values) -> put(s, values.map { NoiseInput.Extra(s, it) }) }
    }

    /** 收各个源的数据交给引擎，一直收到取消。在 [engineContext] 上调用。相机和麦克风一秒才几十帧，不用攒。 */
    private suspend fun collectNoise() = coroutineScope {
        launch { cameraFrames.collect { feed(listOf(it)) } }
        launch { micFrames.collect { feed(listOf(it)) } }
        noiseIntake(readings, engine.demand, clock).collect { feed(it) }
    }

    /** 只在 [engineContext] 上调用。 */
    private fun feed(batch: List<TimedInput>) {
        for (x in batch) engine.accept(x.input, x.atNanos)
        publishTraces(batch.last().atNanos)
    }

    /**
     * 噪声格只在流动的时候（采集，和出结果后一行行停住的那一会儿）接连换新的，每次隔 [TRACE_NANOS]。
     * 别的时候画面停着，哪个源刚有位可画、或者刚从头来过，才换一次。只在 [engineContext] 上调用。
     */
    private fun publishTraces(nowNanos: Long) {
        val sources = engine.shownSources
        val flowing = nowNanos < tracesUntil && nowNanos - tracedAt >= TRACE_NANOS
        if (sources == tracedSources && !flowing) return
        tracedSources = sources
        tracedAt = nowNanos
        _traces.value = engine.traces()
    }

    private val snapshots: Flow<NoiseSnapshot> = channelFlow {
        withContext(engineContext) {
            engine.restart(clock())
            publishTraces(clock())
        }
        launch(engineContext) { collectNoise() }
        // 刚打开时各个源前后脚来数据：每隔 [SNAPSHOT_MILLIS] 才换一次，不为每一个都重组一遍页面
        engine.snapshots.collect {
            send(it)
            delay(SNAPSHOT_MILLIS)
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
            NoiseSnapshot(present.keys, emptySet()),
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
        if (before.on != after.on) {
            viewModelScope.launch(engineContext) {
                engine.resetSource(source, clock())
                publishTraces(clock())
            }
        }
        switch.value = after
    }

    /** 手指碰到方格的位置。时刻由引擎记进「时钟」。 */
    fun onTouch(x: Float, y: Float) = touch(x.toRawBits(), y.toRawBits())

    private fun touch(vararg values: Int) {
        val now = clock()
        viewModelScope.launch(engineContext) { feed(listOf(TimedInput(NoiseInput.Extra(NoiseSource.TOUCH, values), now))) }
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

        /** 比格子流进来的速度快就行，别比读数一批的间隔长。 */
        private const val TRACE_NANOS = 25_000_000L
    }
}
