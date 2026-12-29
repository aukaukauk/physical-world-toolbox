package dev.toolbox.feature.light

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.source.visibleMotion
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.feature.colortemp.CctMethod
import dev.toolbox.feature.colortemp.ColorTempUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/**
 * 照度计的文字状态，每秒最多刷新 60 次。刻度条游标另走 [LightMeterViewModel.lux] 的轨迹。
 *
 * @property lux 平滑后的照度；还没有读数时为 null。[min]、[average]、[max] 按原始读数算。
 * @property maxRangeLux 系统报告的量程；没有传感器或系统没报告时为 null。
 * @property side 用的是哪一面的传感器。[hasBack] 为假时只有正面，页面不出切换。
 * @property trouble 当前这一面读不到数的原因；能读时为 null。
 */
data class LightMeterUiState(
    val available: Boolean = true,
    val lux: Float? = null,
    val min: Float? = null,
    val average: Float? = null,
    val max: Float? = null,
    val maxRangeLux: Float? = null,
    val dimmed: Boolean = false,
    val side: LightSide = LightSide.FRONT,
    val hasBack: Boolean = false,
    val trouble: SensorUnavailable? = null,
) {
    /** 和 [other] 写出来一个字都不差。平滑后的照度、按时间加权的平均时时刻刻都在变，写出来的字隔一阵才变一次。 */
    internal fun looksLike(other: LightMeterUiState): Boolean =
        available == other.available && maxRangeLux == other.maxRangeLux && dimmed == other.dimmed &&
            side == other.side && hasBack == other.hasBack && trouble == other.trouble &&
            sameText(lux, other.lux, LightMath::formatLux) &&
            sameText(min, other.min, LightMath::formatLux) &&
            sameText(average, other.average, LightMath::formatLux) &&
            sameText(max, other.max, LightMath::formatLux)

    private fun sameText(a: Float?, b: Float?, text: (Float) -> Any): Boolean = when {
        a == b -> true
        a == null || b == null -> false
        else -> text(a) == text(b)
    }
}

/** 一面的光线传感器：照度计用到的那几样。 */
class LightInput(
    val key: String,
    val maxRangeLux: Float?,
    val readings: Flow<SensorReading>,
    val status: Flow<SensorStatus>,
) {
    constructor(source: SensorSource) : this(
        key = source.key.encode(),
        maxRangeLux = source.info.maximumRange.takeIf { it > 0f },
        readings = source.readings,
        status = source.status,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class LightMeterViewModel(
    private val front: LightInput?,
    private val back: LightInput?,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val options: ToolOptions = ToolOptions.None,
    cct: Flow<ColorTempUiState>? = null,
) : ViewModel(), RecordingPage {

    // 统计和最近一条读数。读数在传感器线程上来，文字也在那条线程上拼，主线程只在字变了时才醒；
    // 换面、开始录制在主线程上，所以碰它都要先锁住它
    private val tracker = LightTracker()

    private data class Controls(
        val dimmed: Boolean = false,
        val side: LightSide = LightSide.FRONT,
        val trouble: SensorUnavailable? = null,
    )

    private val controls = MutableStateFlow(
        Controls(side = options.choice(OptionKey.SIDE, LightSide.FRONT).takeIf { input(it) != null } ?: LightSide.FRONT),
    )
    private val side = controls.map { it.side }.distinctUntilChanged()

    private fun now() = SystemClock.elapsedRealtimeNanos()

    /**
     * 录制：每条传感器读数一行（见 [LightRecording]）。时间按读数到达时的
     * `elapsedRealtimeNanos` 算（和统计同一个时钟，理由同下）。光线传感器「变了才报」，读数不变时没有新行；
     * 开始录制时先补一行当前的读数，免得光线一直不变时整条记录是空的。离开页面、锁屏也接着录。
     */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 读数在传感器线程上记，补行在主线程上：都锁着 tracker，复用一个数组（录制器会复制）
    private val row = DoubleArray(LightRecording.COLUMNS.size)

    /** 上一条录下的读数的传感器时间戳：精度变化时系统会把同一条读数再发一次，不重复记。 */
    private var lastRecordedStamp = Long.MIN_VALUE

    init {
        tracker.select(controls.value.side, now())
        viewModelScope.launch {
            side.flatMapLatest { input(it)?.status ?: flowOf(SensorStatus.Idle) }.collect { status ->
                val trouble = (status as? SensorStatus.Unavailable)?.reason
                controls.update { it.copy(trouble = trouble) }
                // 传感器读不到数了（系统拒绝注册等）：停止并保存已经录下的
                if (trouble != null) recorder.stop(StopCause.SOURCE_LOST)
            }
        }
        viewModelScope.launch {
            // 每次真正开始录（新的一条记录）时补一行当前读数
            recorder.state
                .map { (it as? RecorderState.Recording)?.recordId }
                .distinctUntilChanged()
                .collect { id ->
                    if (id != null) synchronized(tracker) { tracker.latestLux?.let { record(it, now()) } }
                }
        }
    }

    // 统计按读数到达时的时钟算，不用传感器时间戳：不同机型的时间戳基准不一定一致。
    // 光线传感器「变了才报」，最多也就约 60 Hz，逐条进统计不占什么。最小、平均、最大按原始读数算，不平滑。
    // 没人看以后再留一会儿的是最下面的 lux、state；它们停了，这里和 smoothed 马上跟着停，不一层层再等一遍
    private val readings = side
        .flatMapLatest(::measure)
        .shareIn(viewModelScope + SensorThread.dispatcher, SharingStarted.WhileSubscribed(), replay = 1)

    /** 一面的读数；换面时上一面的传感器随之注销。 */
    private fun measure(from: LightSide): Flow<Float> = (input(from)?.readings ?: emptyFlow())
        .mapNotNull { r -> if (take(from, r)) r.x else null }
        .onStart { synchronized(tracker) { tracker.pause(now()) } }
        .onCompletion { synchronized(tracker) { tracker.pause(now()) } }

    /** 一条读数进统计，在录时记下来；不是当前这一面的不要，返回 false。 */
    private fun take(from: LightSide, r: SensorReading): Boolean = synchronized(tracker) {
        val t = now()
        val mine = tracker.accept(from, r.x, t)
        if (mine && recorder.isRecording && r.timestampNanos != lastRecordedStamp) {
            lastRecordedStamp = r.timestampNanos
            record(r.x, t)
        }
        mine
    }

    /** 记一行，锁着 [tracker] 时调。 */
    private fun record(lux: Float, timestampNanos: Long) {
        LightRecording.fill(row, lux)
        recorder.append(row, timestampNanos)
    }

    // 大数字和游标用平滑后的照度：在 ln(1 + lx) 上过 One Euro（Smoothing.LUX），每条读数都进滤波器。
    // 读数停下来（「变了才报」）后照样每帧发，直到走到最后一条读数为止。换面不重置滤波器，数字和游标滑到新的一面。
    private val smoothed = readings
        .smoothPerFrame(oneEuro<Float>(Smoothing.LUX) { it })
        .shareIn(viewModelScope + SensorThread.dispatcher, SharingStarted.WhileSubscribed(), replay = 1)

    /**
     * 平滑后照度的轨迹，每秒最多换 60 次；刻度条游标在每个显示帧上求值、在绘制阶段读。
     * 游标看不出动时不再发（[visibleMotion]），刻度条也就不重画。
     */
    val lux: StateFlow<Trajectory<Float>?> =
        smoothed.visibleMotion<Float>(LightMath::pixelsBetween)
            .stateInScreenWhenChanged<Trajectory<Float>?>(viewModelScope, null)

    /**
     * 该重拼一次文字了：平滑后的读数走了一步（每秒最多 60 次），换了一面，或者没有新读数、但有个数自己走到了该换字的时候。
     * 最后一种先算好是什么时候（[nanosToNextChange]）再睡过去，读数不变时不用每一帧都醒。
     */
    private val beats: Flow<Unit> = merge(smoothed.map { }, side.map { }).transformLatest {
        while (true) {
            // 先记下时刻再发：拼的那一刻只会更晚，中间变了的到时候再拼一次，不会漏
            val statsNow = now()
            val smoothNow = System.nanoTime()
            emit(Unit)
            // 读数还在动的话，等不到这么久下一步就来了，这里被打断，后面不用白算
            delay(SETTLE_MILLIS)
            val wait = nanosToNextChange(statsNow, smoothNow) ?: break
            delay((wait - (now() - statsNow)) / 1_000_000 + 1)
            // 只在后台录着时没人看，回到前台再接着走
            DisplayFrameClock.awaitForeground()
        }
    }

    /**
     * 从拼字的那一刻起再过多少纳秒，页面上有字会变；没有新读数就不会再变时为 null。
     * 那一刻按两个时钟各给一个：统计用 [now]，平滑器用 `System.nanoTime()`，两边不能互相减。
     */
    private fun nanosToNextChange(statsNow: Long, smoothNow: Long): Long? {
        val stats = synchronized(tracker) {
            if (tracker.silent(statsNow)) return null
            tracker.nanosToNextChange(statsNow, LightMath::formatLux)
        }
        val lux = smoothed.replayCache.lastOrNull()?.state
            ?.let { s -> LightMath.nanosToNewText(s.input, LightMath::formatLux) { s.at(smoothNow + it) } }
        return if (stats == null || lux == null) stats ?: lux else minOf(stats, lux)
    }

    val state: StateFlow<LightMeterUiState> =
        combine(beats, controls) { _, c -> build(c) }
            .distinctUntilChanged(LightMeterUiState::looksLike)
            .stateInScreenWhenChanged(viewModelScope, build(controls.value))

    /** 背面色温传感器的读数，本机没有时为 null。只给页面看，不录；压暗以后看不见，传感器先停掉，数字留着。 */
    val cct: StateFlow<ColorTempUiState>? = cct?.let { readings ->
        controls.map { it.dimmed }.distinctUntilChanged()
            .flatMapLatest { dimmed -> if (dimmed) emptyFlow() else readings }
            .flowOn(SensorThread.dispatcher)
            .stateInScreenWhenChanged(viewModelScope, ColorTempUiState(method = CctMethod.SENSOR))
    }

    /** 压暗只改屏幕亮度，不影响测量和录制。 */
    fun setDimmed(dimmed: Boolean) = controls.update { it.copy(dimmed = dimmed) }

    /** 换一面的传感器。录制中不换：两面的照度混进一条记录就没法用了。 */
    fun selectSide(next: LightSide) {
        if (input(next) == null || recorder.state.value.isActive) return
        synchronized(tracker) { tracker.select(next, now()) }
        controls.update { it.copy(side = next) }
        options.put(OptionKey.SIDE, next)
    }

    private fun input(side: LightSide): LightInput? = when (side) {
        LightSide.FRONT -> front
        LightSide.BACK -> back
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            val side = controls.value.side
            recorder.start(ToolId.LIGHT_METER, toolName, LightRecording.columns(side), sourceKey = input(side)?.key)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    private fun build(c: Controls): LightMeterUiState = synchronized(tracker) {
        val t = now()
        LightMeterUiState(
            available = front != null,
            // 平滑器的时间用 System.nanoTime()（和帧时间同一个基准），不是统计用的 elapsedRealtime
            lux = if (tracker.silent(t)) null else smoothed.replayCache.lastOrNull()?.state?.at(System.nanoTime()),
            min = tracker.min(t),
            average = tracker.average(t),
            max = tracker.max(t),
            maxRangeLux = input(c.side)?.maxRangeLux,
            dimmed = c.dimmed,
            side = c.side,
            hasBack = back != null,
            trouble = c.trouble,
        )
    }

    private companion object {
        /** 比平滑读数的一步（1/60 秒）长一点。 */
        const val SETTLE_MILLIS = 20L
    }
}

/** 照度计录什么：每条读数一行。 */
internal object LightRecording {
    /** 传感器给的原始照度（不平滑，和最小 / 平均 / 最大同一个口径）。 */
    val COLUMNS = listOf(
        RecordColumn("lux", "照度（传感器原始读数）", "lx"),
    )

    /** 后置传感器的记录在列名里写明，和正面的分得开；标识和单位不变。 */
    fun columns(side: LightSide): List<RecordColumn> = when (side) {
        LightSide.FRONT -> COLUMNS
        LightSide.BACK -> listOf(COLUMNS.single().copy(label = "照度（后置传感器原始读数）"))
    }

    /** 把一条读数填进 [row]（长度 = [COLUMNS]）。非有限的照度留空。 */
    fun fill(row: DoubleArray, lux: Float) {
        row[0] = if (lux.isFinite()) lux.toDouble() else Double.NaN
    }
}
