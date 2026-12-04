package dev.toolbox.feature.light

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.frameTicks
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 测光表的文字状态，每秒最多刷新 60 次。刻度条游标另走 [LightMeterViewModel.lux] 的轨迹。
 *
 * @property lux 平滑后的照度；还没有读数时为 null。[min]、[average]、[max] 按原始读数算。
 * @property maxRangeLux 系统报告的量程；没有传感器或系统没报告时为 null。
 */
data class LightMeterUiState(
    val available: Boolean = true,
    val lux: Float? = null,
    val min: Float? = null,
    val average: Float? = null,
    val max: Float? = null,
    val maxRangeLux: Float? = null,
    val dimmed: Boolean = false,
)

class LightMeterViewModel(
    sources: DataSources,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel() {

    private val source = sources.sensor(DataSourceId.LIGHT)
    private val stats = LightStats()

    private data class Controls(val dimmed: Boolean = false)

    private val controls = MutableStateFlow(Controls())

    private fun now() = SystemClock.elapsedRealtimeNanos()

    /**
     * 录制：每条传感器读数一行（照度和 ISO 100 的 EV，见 [LightRecording]）。时间按读数到达时的
     * `elapsedRealtimeNanos` 算（和统计同一个时钟，理由同下）。光线传感器「变了才报」，读数不变时没有新行；
     * 开始录制时先补一行当前的读数，免得光线一直不变时整条记录是空的。离开页面停止并保存。
     */
    val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 读数和补行都在主线程上（viewModelScope），复用一个数组（录制器会复制）
    private val row = DoubleArray(LightRecording.COLUMNS.size)

    /** 这次注册以来最近一条读数；传感器停下（页面不在前台）时清空，不拿旧读数补行。只在主线程上读写。 */
    private var latestLux: Float? = null

    /** 上一条录下的读数的传感器时间戳：精度变化时系统会把同一条读数再发一次，不重复记。 */
    private var lastRecordedStamp = Long.MIN_VALUE

    init {
        source?.let { s ->
            viewModelScope.launch {
                // 传感器读不到数了（系统拒绝注册等）：停止并保存已经录下的
                s.status.collect { if (it is SensorStatus.Unavailable) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
        viewModelScope.launch {
            // 每次真正开始录（新的一条记录）时补一行当前读数
            recorder.state
                .map { (it as? RecorderState.Recording)?.recordId }
                .distinctUntilChanged()
                .collect { id -> if (id != null) latestLux?.let { record(it, now()) } }
        }
    }

    // 统计按读数到达时的时钟算，不用传感器时间戳：不同机型的时间戳基准不一定一致。
    // 统计（LightStats）不是线程安全的：写（这里）和读（build）都在 viewModelScope 的主线程上。
    // 光线传感器「变了才报」，最多也就约 60 Hz，逐条进统计不占什么。最小、平均、最大按原始读数算，不平滑。
    private val readings = (source?.readings ?: emptyFlow())
        .map { r ->
            val t = now()
            stats.add(r.x, t)
            latestLux = r.x
            if (recorder.isRecording && r.timestampNanos != lastRecordedStamp) {
                lastRecordedStamp = r.timestampNanos
                record(r.x, t)
            }
            r.x
        }
        .onStart {
            stats.pause(now())
            latestLux = null
        }
        .onCompletion {
            stats.pause(now())
            latestLux = null
        }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    private fun record(lux: Float, timestampNanos: Long) {
        LightRecording.fill(row, lux)
        recorder.append(row, timestampNanos)
    }

    // 大数字和游标用平滑后的照度：在 ln(1 + lx) 上过 One Euro（Smoothing.LUX），每条读数都进滤波器（在 Default 上）。
    // 读数停下来（「变了才报」）后照样每帧发，直到走到最后一条读数为止。
    private val smoothed = readings
        .smoothPerFrame(oneEuro<Float>(Smoothing.LUX) { it })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 平滑后照度的轨迹，每秒最多换 60 次；刻度条游标在每个显示帧上求值、在绘制阶段读。 */
    val lux: StateFlow<Trajectory<Float>?> =
        smoothed.map<SmoothedFrame<OneEuroState>, Trajectory<Float>?> { it.state }.stateInScreen(viewModelScope, null)

    /**
     * 文字每秒最多刷新 60 次：平滑后的读数在变时，以及读数不变时的每一帧（平均值按时间加权，读数不变也在变）。
     * 两者合起来每帧最多拼一次状态。
     */
    val state: StateFlow<LightMeterUiState> =
        combine(merge(smoothed.map { }, frameTicks().map { }).perFrame(), controls) { _, c -> build(c) }
            .stateInScreen(viewModelScope, build(Controls()))

    /** 压暗只改屏幕亮度，不影响测量和录制。 */
    fun setDimmed(dimmed: Boolean) = controls.update { it.copy(dimmed = dimmed) }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.LIGHT_METER, toolName, LightRecording.COLUMNS, sourceKey = LightRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() {
        recorder.close()
    }

    private fun build(c: Controls): LightMeterUiState {
        val t = now()
        return LightMeterUiState(
            available = source != null,
            // 平滑器的时间用 System.nanoTime()（和帧时间同一个基准），不是统计用的 elapsedRealtime
            lux = smoothed.replayCache.lastOrNull()?.state?.at(System.nanoTime()),
            min = stats.min,
            average = stats.average(t),
            max = stats.max,
            maxRangeLux = source?.info?.maximumRange?.takeIf { it > 0f },
            dimmed = c.dimmed,
        )
    }
}

/** 测光表录什么：每条读数一行。 */
internal object LightRecording {
    /** 数据源：光线传感器。 */
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.LIGHT).encode()

    /**
     * 两列：传感器给的原始照度（不平滑，和最小 / 平均 / 最大同一个口径），和按页面同样的换算得到的 EV
     * （ISO、校准常数是固定的，写在列名里；照度 ≤ 0 时没有定义，留空）。
     */
    val COLUMNS = listOf(
        RecordColumn("lux", "照度（传感器原始读数）", "lx"),
        RecordColumn("ev_iso100", "曝光值 EV（ISO 100，入射测光 C = 250）", "EV"),
    )

    /** 把一条读数填进 [row]（长度 = [COLUMNS]）。非有限的照度两格都留空。 */
    fun fill(row: DoubleArray, lux: Float) {
        row[0] = if (lux.isFinite()) lux.toDouble() else Double.NaN
        row[1] = LightMath.ev(lux) ?: Double.NaN
    }
}
