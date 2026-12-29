package dev.toolbox.feature.datasource

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.recordInto
import dev.toolbox.core.stateInScreen
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch

/**
 * 麦克风数据源页。和 v0.0.1 一样：权限到位（页面调 [setActive]）才订阅，打不开或中途断了说明原因、给「重试」，
 * 「音频源」写实际打开的那个。电平每个音频帧（20 ms）算一次，文字和曲线也跟着每个音频帧刷新；
 * 曲线是最近 10 秒的电平。这些都在麦克风收帧的那一条上做（[MicrophoneSource.frameDispatcher]），不占主线程。
 *
 * 录制、导出见 [MicRecording]：每个音频帧一行（约 50 行 / 秒），在吃每一帧的地方追加。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MicDetailViewModel(
    private val microphone: MicrophoneSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val base = MicDetailUiState(
        present = microphone != null,
        tools = toolChips(catalog.usingSource(DataSourceId.MICROPHONE)) { hardware.supports(it) },
    )

    /** 权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)

    /** 录制器。音频帧的时间戳是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」：最近 10 秒的电平，每帧一行，列和录制的一样（[MicRecording]）。 */
    val exporter = SourceCsvExporter(viewModelScope)
    private val recent = RecentRows(MicRecording.COLUMNS.size)
    private val row = DoubleArray(MicRecording.COLUMNS.size)

    fun setActive(value: Boolean) {
        active.value = value
        // 权限被收回：麦克风不再给数据
        if (!value) recorder.stop(StopCause.SOURCE_LOST)
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 每个音频帧都经过这里（收帧的那一条上一帧接一帧）：放进导出的缓冲，在录时追加一行。 */
    private fun take(frame: AudioFrame) {
        MicRecording.fill(frame.samples, frame.audioSource, row)
        recent.add(frame.timestampNanos, row)
        if (recorder.isRecording) recorder.append(row, frame.timestampNanos)
    }

    /** 开始 / 停止录制。[title] 是页面标题（「麦克风」）。 */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(
                tool = null,
                toolName = title,
                columns = MicRecording.COLUMNS,
                sourceKey = DataSourceId.MICROPHONE.key.encode(),
            )
        }
    }

    fun dismissRecording() = recorder.dismiss()

    fun export(context: Context, title: String) = exporter.export(context, title, MicRecording.COLUMNS, recent.snapshot())

    fun dismissExport() = exporter.dismiss()

    init {
        // 麦克风打不开、中途断了（被别的应用占用）：停止并保存
        microphone?.let { mic ->
            viewModelScope.launch {
                mic.status.collect { if (it is MicStatus.Failed) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
    }

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    val state: StateFlow<MicDetailUiState> = if (microphone == null) {
        flowOf(base)
    } else {
        val live = active.flatMapLatest { on ->
            if (!on) {
                flowOf(null)
            } else {
                microphone.readings
                    .onEach(::take)
                    // 一开始先发一个 null：还没收到第一帧时，下面也拼得出「在等数据」的状态
                    .scan<AudioFrame, MicLive?>(null) { prev, frame -> micLiveStep(prev, frame.samples, frame.timestampNanos) }
                    // 锁屏、切到别的应用以后，这些帧只有录制还要（上面的 take），不用更新没人看的界面状态
                    .filter { it == null || DisplayFrameClock.foreground?.value != false }
            }
        }
        // 和曲线（recordInto）用同一种节拍：音频 20 ms 一帧，来得比拍子慢时两边都一到就发，来得比拍子快（90 Hz 屏隔一帧
        // 刷新）时都等同一拍，数字和曲线总是画进同一帧
        combine(active, live, microphone.status) { on, l, status -> micDetailState(base, on, l, status) }.perFrame()
    }
        .stateInScreenWhenChanged(viewModelScope, base, microphone?.frameDispatcher ?: Dispatchers.Default)

    private val _chartSpan = MutableStateFlow(HistorySpan.TEN_SECONDS)

    /** 图表看多长。 */
    val chartSpan: StateFlow<HistorySpan> = _chartSpan.asStateFlow()

    fun selectSpan(value: HistorySpan) {
        _chartSpan.value = value
    }

    /** 图表的三段历史。页面在后台时留着，回来接着记，中间断开。 */
    private val spans = SpanHistory(axes = 1)

    /** 电平（dBFS）的历史。出了问题时断开，不把断流前后连成一条线。 */
    val history: StateFlow<HistorySnapshot> = if (microphone == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        combine(active, microphone.status) { on, status -> on && status !is MicStatus.Failed }
            .distinctUntilChanged()
            .flatMapLatest { on ->
                if (!on) {
                    emptyFlow()
                } else {
                    microphone.readings
                        .map { f ->
                            SensorReading(
                                floatArrayOf(AudioLevelMath.levelDbfs(f.samples)),
                                f.timestampNanos,
                                SensorAccuracy.HIGH,
                                null,
                            )
                        }
                        .recordInto(spans, chartSpan)
                }
            }
            .flowOn(microphone.frameDispatcher)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
