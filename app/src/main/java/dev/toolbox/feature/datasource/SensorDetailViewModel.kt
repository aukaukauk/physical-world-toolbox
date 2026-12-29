package dev.toolbox.feature.datasource

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.core.stateInScreenWhenChanged
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 注册后这么久还没有任何读数，就说明「已注册，等待读数变化」，不让读数区一直空着。 */
internal const val WAITING_AFTER_MILLIS = 1_500L

/**
 * 一个系统传感器的数据源页（除麦克风以外全部传感器，含厂商私有）。按键构造，一个页面一份。
 *
 * - 只取这一个传感器（`DataSources.sensor(key)`），只在页面收集时订阅（[stateInScreen]），
 *   离开页面一秒后、或者退到后台时注销。
 * - 图表的历史在这里（[history]），离开页面即释放。
 * - 读数文字每秒最多刷新 60 次（`smoothPerFrame`：每条读数都进平滑器，页面状态每帧最多拼一次），画出来没有变化的
 *   不交给界面（[SensorPicture]）。主读数区的大数字和三轴数值是平滑后的（[smoothingFor]），图表是原始读数；
 *   离开页面再回来时，先显示上一次看到的读数，新读数到了再换。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SensorDetailViewModel(
    key: SourceKey,
    sources: DataSources,
    catalog: ToolCatalog,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val source: SensorSource? = sources.sensor(key)

    /** 数据源登记的正式键：已知类型的默认实例，不管从哪个键打开都是 Builtin，按稿子的版式显示。 */
    private val canonical: SourceKey = source?.key ?: key

    private val type: Int = source?.info?.type ?: when (canonical) {
        is SourceKey.Sensor -> canonical.type
        is SourceKey.Builtin -> SensorTypes.typeOf(canonical.id) ?: -1
    }

    private val typeInfo: SensorTypeInfo? = if (source != null) source.typeInfo else SensorTypes[type]

    val static: SensorStatic = run {
        val layout = SensorLayouts.of(canonical, type, typeInfo, source?.info?.maximumRange)
        SensorStatic(
            title = titleOf(canonical, typeInfo, source?.info?.stringType.orEmpty()),
            layout = layout,
            info = source?.info,
            type = type,
            kind = sensorKindOf(type, typeInfo),
            basedOn = typeInfo?.takeIf { it.composite }?.basedOn?.mapNotNull { SensorTypes[it]?.title }.orEmpty(),
            permission = typeInfo?.permission,
            tools = if (layout.showTools) {
                val users = canonical.builtinId?.let(catalog::usingSource) ?: typeInfo?.tools?.map { catalog[it] }.orEmpty()
                toolChips(users) { sources.hardware.supports(it) }
            } else {
                emptyList()
            },
            showIdentity = canonical !is SourceKey.Builtin,
        )
    }

    private val layout = static.layout

    /**
     * 本应用会为这个传感器申请的权限（计步器、步伐检测的「身体活动」，见 [requestablePermission]）；不需要时为 null。
     * 页面用权限闸门申请，拿到之前不订阅（[setActive]），和计步工具一样。
     */
    val permission: AppPermission? = requestablePermission(typeInfo?.permission).takeIf { source != null }

    /** 用哪个分类的颜色；不认识的和列表里一样归到设备本体。 */
    val category: Category = typeInfo?.category ?: Category.DEVICE

    /** 能不能订阅：不需要申请权限的一直是 true；需要的等页面的权限闸门说可以。 */
    private val active = MutableStateFlow(permission == null)

    /**
     * 页面的权限闸门变了：拿到权限才订阅。没拿到时一次也不订阅：数据源没有权限时打开一次就停在「需要权限」，
     * 同一采样间隔的订阅还在的话，拿到权限后也不会重开。
     */
    fun setActive(ready: Boolean) {
        if (permission == null) return
        active.value = ready
        // 权限被收回：数据源不再给读数
        if (!ready) recorder.stop(StopCause.SOURCE_LOST)
    }

    /** 这一页用的读数：[active] 为 false 时什么也不订阅。 */
    private val readings: Flow<SensorReading> = if (source == null) {
        emptyFlow()
    } else {
        active.flatMapLatest { if (it) source.readings else emptyFlow() }
    }

    private val _chartSpan = MutableStateFlow(HistorySpan.TEN_SECONDS)

    /** 图表看多长。 */
    val chartSpan: StateFlow<HistorySpan> = _chartSpan.asStateFlow()

    fun selectSpan(value: HistorySpan) {
        _chartSpan.value = value
    }

    // ── 录制和导出 ──

    /** 录制器。读数的时间戳是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」。 */
    val exporter = SourceCsvExporter(viewModelScope)

    /** 每秒最多约 100 行（硬件比 60 Hz 快时）。录制和导出用同一份节流。 */
    private val throttle = RowThrottle(FAST_ROW_INTERVAL_NANOS)

    /** 导出用的最近 10 秒：列按最近一条读数的数组长度定，长度变了从头积累。 */
    private class ExportBuffer(val spec: SensorRowSpec) {
        val rows = RecentRows(spec.width)
        val row = DoubleArray(spec.width)
    }

    @Volatile
    private var exportBuffer: ExportBuffer? = null

    /** 这次录制的列（开始那一刻定下）和复用的一行。 */
    private class RecordPlan(val spec: SensorRowSpec) {
        val row = DoubleArray(spec.width)
    }

    @Volatile
    private var recordPlan: RecordPlan? = null

    /** 最近一条读数的数组长度；还没有读数时为 null（这时不能开始录制）。 */
    @Volatile
    private var latestLength: Int? = null

    /** 最近一条读数（节流之后的）。 */
    @Volatile
    private var latestReading: SensorReading? = null

    /**
     * 不是持续上报的传感器（光线、接近、计步这类「变了才报」的）：读数不变时开始录制后可能很久都没有新读数，
     * 所以录制器一开始先记一行手里最新的读数，时间是开始的那一刻（和照度计、蜂窝信号工具一样）。
     */
    private val seedsFirstRow = source != null && source.info.reportingMode != ReportingMode.CONTINUOUS

    /** 刚点了开始、还没记过一行。 */
    private val seedPending = AtomicBoolean(false)

    /**
     * 每一条读数都经过这里（状态流里、合并到每帧之前，传感器线程上一条接一条）：
     * 节流后填成一行，放进导出的缓冲；在录时追加到记录里。曲线为了滚动补出来的点（[recordHeld]）不经过这里。
     */
    private fun take(r: SensorReading) {
        if (!throttle.tryPass(r.timestampNanos)) return
        latestLength = r.values.size
        latestReading = r
        val spec = SensorRecording.spec(layout, r.values.size)
        val buffer = exportBuffer?.takeIf { it.spec == spec } ?: ExportBuffer(spec).also { exportBuffer = it }
        SensorRecording.fill(spec, r.values, r.accuracy, buffer.row)
        buffer.rows.add(r.timestampNanos, buffer.row)
        val plan = recordPlan ?: return
        if (!recorder.isRecording) return
        seedPending.set(false)
        if (plan.spec == spec) {
            recorder.append(buffer.row, r.timestampNanos)
        } else {
            SensorRecording.fill(plan.spec, r.values, r.accuracy, plan.row)
            recorder.append(plan.row, r.timestampNanos)
        }
    }

    /**
     * 开始 / 停止录制。列按最近一条读数定（[SensorRecording.spec]）；还没有读数时什么也不做（按钮这时是禁用的）。
     *
     * @param title 页面标题（传感器名），做记录的默认标题和列名的开头。
     * @param text 取字符串资源（分量含义、单位）。
     */
    fun toggleRecording(title: String, text: (Int) -> String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
            return
        }
        val length = latestLength ?: return
        val spec = SensorRecording.spec(layout, length)
        recordPlan = RecordPlan(spec)
        seedPending.set(seedsFirstRow)
        recorder.start(
            tool = null,
            toolName = title,
            columns = SensorRecording.columns(spec, typeInfo, title, text),
            sourceKey = canonical.encode(),
        )
    }

    fun dismissRecording() = recorder.dismiss()

    /** 「导出 CSV」：最近 10 秒的读数，列和录制的一样。 */
    fun export(context: Context, title: String, text: (Int) -> String) {
        val buffer = exportBuffer
        val columns = buffer?.let { SensorRecording.columns(it.spec, typeInfo, title, text) }.orEmpty()
        exporter.export(context, title, columns, buffer?.rows?.snapshot().orEmpty())
    }

    fun dismissExport() = exporter.dismiss()

    /** 一次刷新：原始读数和主读数区平滑后的分量（不平滑时为 null）。 */
    private class LiveFrame(val reading: SensorReading, val panel: List<Float>?)

    /** 上一次看到的读数（按帧取的），重新订阅时先拿它垫着。只在状态流的那一个协程里读写。 */
    @Volatile
    private var lastSeen: LiveFrame? = null

    val state: StateFlow<SensorDetailUiState> = if (source == null) {
        flowOf(static.reduce(null, null, false))
    } else {
        // 每条读数都进主读数区的平滑器（参数按传感器类型，见 smoothingFor），每秒最多发 60 次；
        // 光线这类「变了才报」的读数停下来后照样每帧发，直到大数字走到最后一条读数
        val smoother = panelSmoother(
            smoothingFor(layout, type, source.info.reportingMode), panelComponents(layout), panelHoldNanos(layout),
        ) { panelInput(layout, it) }
        val live: Flow<LiveFrame?> = readings
            .onEach(::take)
            .smoothPerFrame(smoother)
            .map { f -> LiveFrame(f.state.raw, f.state.at(f.nanos)) }
            .onEach { lastSeen = it }
            .map<LiveFrame, LiveFrame?> { it }
            .onStart { emit(lastSeen) }
        val memo = InfoFieldsMemo()
        combine(source.status, live, waitedLong(source)) { status, frame, waited ->
            SensorPicture(static.reduce(status, frame?.reading, waited, frame?.panel, memo))
        }
            .distinctUntilChanged { old, new -> old.looksLike(new) }
            .map { it.state }
    }
        .stateInScreenWhenChanged(viewModelScope, static.reduce(source?.status?.value, null, false))

    /** 图表的三段历史。页面在后台时留着，回来接着记，中间断开。 */
    private val spans = SpanHistory(layout.chartAxes.coerceAtLeast(1))

    /**
     * 图表的历史快照：[chartSpan] 选的那一段，三段一直同时在记，切换时立刻有数据。
     * 读数停下来超过 0.1 秒后每帧补一个点，曲线照样滚动（[recordHeld]）。
     *
     * 一个分量一行的版式只看最近 10 秒，存全部分量（最多 [SensorLayouts.MAX_LANES] 个）；数组长度变了从头积累，
     * 分量多时每秒少出几份快照。
     */
    val history: StateFlow<HistorySnapshot> = when {
        source == null -> MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
        // 换线程写在里面：快照是主线程取的，外面再套一层 flowOn，每一份都要去传感器线程转一圈
        layout.chart == ChartKind.LANES -> readings
            .map { laneCount(it.values.size) }
            .distinctUntilChanged()
            .flowOn(SensorThread.dispatcher)
            .flatMapLatest { n ->
                readings.recordHeld(SpanHistory(n), chartSpan, maxHz = if (n > 6) 15 else 30).flowOn(SensorThread.dispatcher)
            }
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
        else -> readings
            .map { r ->
                val v = historyValues(layout, r.values)
                if (v === r.values) r else SensorReading(v, r.timestampNanos, r.accuracy, r.sampleRateHz)
            }
            .recordHeld(spans, chartSpan)
            .flowOn(SensorThread.dispatcher)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(spans.axes))
    }

    init {
        // 传感器出错、被系统拒绝注册：数据源断了，停止并保存
        source?.let { s ->
            viewModelScope.launch {
                s.status.collect { if (it is SensorStatus.Unavailable) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
        // 每次真正开始录（新的一条记录）时，「变了才报」的传感器先记一行当前读数；自己用一个数组，不碰读数线程上复用的那些
        viewModelScope.launch {
            recorder.state
                .map { (it as? RecorderState.Recording)?.recordId }
                .distinctUntilChanged()
                .collect { id ->
                    if (id == null || !seedPending.compareAndSet(true, false)) return@collect
                    val plan = recordPlan ?: return@collect
                    val r = latestReading ?: return@collect
                    val seed = DoubleArray(plan.spec.width)
                    SensorRecording.fill(plan.spec, r.values, r.accuracy, seed)
                    recorder.append(seed, SystemClock.elapsedRealtimeNanos())
                }
        }
    }

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    /**
     * 注册上以后 [WAITING_AFTER_MILLIS] 内一条读数都没有 → true；之后来了读数 → false。
     * 「变化时」的传感器在读数不变时可能一直不报，页面据此写「已注册，等待读数变化」，而不是空着。
     */
    private fun waitedLong(source: SensorSource): Flow<Boolean> = source.status.flatMapLatest { status ->
        if (status !is SensorStatus.Listening) {
            flowOf(false)
        } else {
            flow {
                emit(false)
                if (withTimeoutOrNull(WAITING_AFTER_MILLIS) { readings.first() } == null) {
                    emit(true)
                    readings.first()
                    emit(false)
                }
            }
        }
    }
}
