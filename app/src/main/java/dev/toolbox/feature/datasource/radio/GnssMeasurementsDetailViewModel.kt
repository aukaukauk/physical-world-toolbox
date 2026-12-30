package dev.toolbox.feature.datasource.radio

import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.RinexObsWriter
import dev.toolbox.core.source.gnss.RinexStats
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** 表格每秒最多换两次：GNSS 多数是每秒一个历元，个别芯片更快，再快也看不清。 */
private const val TABLE_MAX_HZ = 2

/** 多久检查一次历元有没有断。 */
private const val GAP_CHECK_MILLIS = 1_000L

/**
 * GNSS 原始观测量页。精确位置权限到位、系统定位打开（页面调 [setActive]）才注册观测量回调；
 * 页面不收集（离开一秒后）或 app 退到后台时注销。表格每秒最多换 [TABLE_MAX_HZ] 次。
 *
 * 录制：每个历元一行摘要（[GnssMeasurementsRecording]），在合并成表格之前追加，每个历元都录。
 * 时间戳用快照自带的时间：历元的 `GnssClock.elapsedRealtimeNanos`（系统没给时是收到回调的时刻），
 * 录制器的时钟也用 `elapsedRealtimeNanos`；自带的时间对不上时用收到的时刻（[GnssMeasurementsRecording.epochTimestamp]）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GnssMeasurementsDetailViewModel(
    private val source: GnssMeasurementSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val appVersion: String = "",
) : ViewModel(), RecordingPage {

    private val base = GnssMeasurementsDetailUiState(
        present = source != null,
        tool = toolChips(listOf(catalog[ToolId.SKY_VIEW])) { hardware.supports(it) }.first(),
    )

    /** 权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)

    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 历元的那一行和补空行在不同的协程里，各用各的数组（录制器会复制）
    private val epochRow = DoubleArray(GnssMeasurementsRecording.COLUMNS.size)
    private val emptyRow = DoubleArray(GnssMeasurementsRecording.COLUMNS.size)

    @Volatile
    private var lastEpochNanos: Long? = null

    private var gapJob: Job? = null

    /** 录制中权限被收回、定位被关（页面置 false）：观测量没了，停止并保存已经录下的。 */
    fun setActive(value: Boolean) {
        if (!value && active.value) recorder.stop(StopCause.SOURCE_LOST)
        active.value = value
    }

    /**
     * 录制按钮：没在录就开始（要正在收到观测量），在录就停止并保存。[title] 是页面标题，拼进记录的默认标题。
     */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
            return
        }
        if (!active.value || state.value.status != GnssRawStatus.RUNNING) return
        // 每次录制一个新的 RINEX 写出器，只在附件的写盘协程上用。
        rinexWriter = RinexObsWriter(
            GnssMeasurementsRinex.info(
                appVersion = appVersion,
                hardwareModel = source?.info?.name.orEmpty(),
                androidRelease = Build.VERSION.RELEASE.orEmpty(),
                nowMillis = System.currentTimeMillis(),
            ),
        )
        rinex.value = RinexStats()
        recorder.start(
            tool = null,
            toolName = title,
            columns = GnssMeasurementsRecording.COLUMNS,
            sourceKey = GnssMeasurementsRecording.SOURCE_KEY,
            attachment = GnssMeasurementsRinex.ATTACHMENT,
        )
        // 历元停了：每秒补一行空的，录制一结束就退出
        gapJob?.cancel()
        gapJob = viewModelScope.launch(Dispatchers.Default) {
            while (recorder.state.value.isActive) {
                delay(GAP_CHECK_MILLIS)
                val now = SystemClock.elapsedRealtimeNanos()
                if (recorder.isRecording && GnssMeasurementsRecording.needsEmptyRow(lastEpochNanos, now)) {
                    GnssMeasurementsRecording.fill(null, emptyRow)
                    recorder.append(emptyRow, now)
                }
            }
        }
    }

    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() = recorder.close()

    /** 每个历元都经过这里（在按帧合并之前）：录一行，或者因为不支持、定位关了、没权限停止录制。 */
    private fun record(snapshot: GnssMeasurementSnapshot) {
        val time = GnssMeasurementsRecording.epochTimestamp(snapshot.timestampNanos, SystemClock.elapsedRealtimeNanos())
        if (snapshot.status == GnssRawStatus.RUNNING) lastEpochNanos = time
        // 建文件期间还不能追加，但必须接住中断。录制器会在文件就绪时按这个原因收尾。
        if (snapshot.status != GnssRawStatus.RUNNING) {
            recorder.stop(StopCause.SOURCE_LOST)
            return
        }
        if (!recorder.isRecording) return
        GnssMeasurementsRecording.fill(snapshot, epochRow)
        // 快照不可变，RINEX 换算和格式化都在写盘协程执行。迟到的旧历元不能只出现在附件里。
        val writer = rinexWriter ?: return recorder.append(epochRow, time)
        recorder.appendWithAttachment(epochRow, time) { sink ->
            writer.write(snapshot, AttachmentRinexOutput(sink))
            if (rinexWriter === writer) rinex.value = writer.stats
        }
    }

    @Volatile
    private var rinexWriter: RinexObsWriter? = null

    private val rinex = MutableStateFlow<RinexStats?>(null)

    /** RINEX 附件写到现在的统计（历元数、跳过的历元）；还没录过为 null。录完以后保留最后一次的。 */
    val rinexStats: StateFlow<RinexStats?> = rinex.asStateFlow()

    val state: StateFlow<GnssMeasurementsDetailUiState> = if (source == null) {
        flowOf(base)
    } else {
        active.flatMapLatest { on ->
            if (!on) {
                flowOf(null)
            } else {
                source.readings
                    .onEach { record(it) }
                    .perFrame(maxHz = TABLE_MAX_HZ)
                    .onStart<GnssMeasurementSnapshot?> { emit(null) }
            }
        }.map { s -> gnssMeasurementsDetailState(base, s) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)
}
