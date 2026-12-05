package dev.toolbox.feature.sky

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.integrity.IntegrityEvent
import dev.toolbox.feature.integrity.IntegrityMonitor
import dev.toolbox.feature.integrity.IntegrityUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 天空图的界面状态。
 *
 * @property received 收到过卫星快照（哪怕是空的）。没收到之前读数格显示「—」。
 * @property satellites 可见的卫星（同一颗星的多个频点已合并），图上画这些。
 * @property bars 按 C/N0 从高到低排好的同一批卫星，信噪比柱状图用。
 * @property legend 当前可见的星座和颗数，没有的星座不出现。
 * @property accuracyMeters 水平精度；还没定位成功或定位已过时为 null，这时不显示。
 * @property gnssPresent 本机有卫星定位硬件。没有时页面只说明这一点，不申请权限、不显示「正在搜索」。
 */
data class SkyViewUiState(
    val received: Boolean = false,
    val satellites: List<Satellite> = emptyList(),
    val bars: List<Satellite> = emptyList(),
    val legend: List<Pair<Constellation, Int>> = emptyList(),
    val usedCount: Int = 0,
    val accuracyMeters: Float? = null,
    val gnssPresent: Boolean = true,
) {
    val visibleCount: Int get() = satellites.size
    val searching: Boolean get() = gnssPresent && satellites.isEmpty()
    val strongestCn0: Float? get() = bars.firstOrNull()?.cn0DbHz
}

/** 由一次快照和最近一次定位算出界面状态。纯函数，有单元测试。 */
internal fun buildSkyState(
    snapshot: GnssSnapshot?,
    fix: LocationFix?,
    gnssPresent: Boolean = true,
): SkyViewUiState {
    if (!gnssPresent) return SkyViewUiState(gnssPresent = false)
    val visible = SkyMath.visibleSatellites(snapshot?.satellites.orEmpty())
    val fresh = fix != null && (snapshot == null || SkyMath.isFixFresh(fix.timestampNanos, snapshot.timestampNanos))
    return SkyViewUiState(
        received = snapshot != null,
        satellites = visible,
        bars = SkyMath.sortedByCn0(visible),
        legend = SkyMath.constellationCounts(visible),
        usedCount = SkyMath.usedCount(visible),
        accuracyMeters = if (fresh) fix.accuracyMeters else null,
    )
}

/**
 * 卫星天空图。权限和系统定位开关都到位后（页面调用 [setActive]）才订阅卫星状态和卫星定位，
 * 两者都在离开页面或退到后台时由数据源关闭。
 *
 * [measurements] 给「信号环境」卡读 AGC 和接收机钟；为 null（本机没有原始观测量数据源）时那张卡只看信噪比和定位。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SkyViewViewModel(
    private val gnss: GnssStatusSource?,
    private val location: LocationSource,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val measurements: GnssMeasurementSource? = null,
) : ViewModel() {
    private val active = MutableStateFlow(false)

    /** 本机有卫星定位硬件（数据源不为 null）。没有时页面不申请权限，也不打开定位。 */
    val gnssPresent: Boolean = gnss != null

    /**
     * 录制：每次卫星状态回调（约每秒一次）记一行摘要，断了每秒补一行空的，列见 [SkyRecording]。
     * 时间戳用快照自带的 `elapsedRealtimeNanos`，所以录制器的时钟也用它。
     * 离开页面（[onCleared]、页面的 `StopRecordingWhenHidden`）停止并保存。
     */
    val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 快照的那一行和补空行在不同的协程里，各用各的数组（录制器会复制）
    private val snapshotRow = DoubleArray(SkyRecording.COLUMNS.size)
    private val emptyRow = DoubleArray(SkyRecording.COLUMNS.size)

    @Volatile
    private var lastSnapshotNanos: Long? = null

    @Volatile
    private var lastFix: LocationFix? = null

    private var gapJob: Job? = null

    /**
     * 权限和定位开关都到位后由页面置 true，此时才打开 GNSS。本机没有卫星定位硬件时始终不打开。
     * 录制中变成 false（收回了权限、关了定位）：卫星状态没了，停止并保存已经录下的。
     */
    fun setActive(value: Boolean) {
        val on = value && gnssPresent
        if (!on && active.value) recorder.stop(StopCause.SOURCE_LOST)
        active.value = on
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
            return
        }
        recorder.start(ToolId.SKY_VIEW, toolName, SkyRecording.COLUMNS, sourceKey = SkyRecording.SOURCE_KEY)
        // 卫星状态停了（或者一直没来）：每秒补一行空的，录制一结束就退出
        gapJob?.cancel()
        gapJob = viewModelScope.launch(Dispatchers.Default) {
            while (recorder.state.value.isActive) {
                delay(GAP_CHECK_MILLIS)
                val now = SystemClock.elapsedRealtimeNanos()
                if (recorder.isRecording && SkyRecording.needsEmptyRow(lastSnapshotNanos, now)) {
                    SkyRecording.fill(null, null, emptyRow)
                    recorder.append(emptyRow, now)
                }
            }
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() {
        recorder.close()
    }

    private val snapshots: Flow<GnssSnapshot?> = active.flatMapLatest { on ->
        if (on && gnss != null) {
            gnss.readings
                .onEach { s ->
                    lastSnapshotNanos = s.timestampNanos
                    if (recorder.isRecording) {
                        SkyRecording.fill(s, lastFix, snapshotRow)
                        recorder.append(snapshotRow, s.timestampNanos)
                    }
                }
                .map<GnssSnapshot, GnssSnapshot?> { it }
                .onStart { emit(null) }
        } else {
            flowOf(null)
        }
    }

    private val fixes: Flow<LocationFix?> = active.flatMapLatest { on ->
        if (on) {
            location.gnssFixes
                .onEach { lastFix = it }
                .map<LocationFix, LocationFix?> { it }
                .onStart { emit(null) }
        } else {
            flowOf(null)
        }
    }

    val state: StateFlow<SkyViewUiState> =
        combine(snapshots, fixes) { s, f -> buildSkyState(s, f, gnssPresent) }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, SkyViewUiState(gnssPresent = gnssPresent))

    /** 点一次「重新记录正常值」加一：信号环境那一路重新开始。 */
    private val integrityReset = MutableStateFlow(0)

    /**
     * 「信号环境」卡（干扰和欺骗的提示）。和 [state]、录制完全分开：三路输入（卫星状态、完整的定位结果、
     * 原始观测量）合成一个事件流，逐条喂给 [IntegrityMonitor]。卫星状态和天空图共享同一次注册；定位结果
     * 要速度，订的是 `gnssLocations`（系统会和 `gnssFixes` 合并成一次请求）；原始观测量订的是不要完整跟踪的
     * `listReadings`，AGC 和接收机钟每个历元都有，芯片照常省电。
     */
    val integrity: StateFlow<IntegrityUiState> = combine(active, integrityReset) { on, _ -> on }
        .flatMapLatest { on ->
            if (!on || gnss == null) {
                flowOf(IntegrityUiState())
            } else {
                flow {
                    val monitor = IntegrityMonitor(startNanos = SystemClock.elapsedRealtimeNanos(), rawSupported = measurements != null)
                    emit(IntegrityUiState())
                    merge(
                        gnss.readings.map { IntegrityEvent.Status(it) },
                        (measurements?.listReadings ?: emptyFlow()).map { IntegrityEvent.Raw(it) },
                        location.gnssLocations.map { IntegrityEvent.Fix(it) },
                    ).collect { event ->
                        emit(monitor.accept(event, wallMillis = System.currentTimeMillis(), nowNanos = SystemClock.elapsedRealtimeNanos()))
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, IntegrityUiState())

    /** 「重新记录正常值」：清空正常值，重新记 30 秒。 */
    fun resetIntegrity() {
        integrityReset.value++
    }

    companion object {
        /** 多久检查一次卫星状态有没有断。 */
        const val GAP_CHECK_MILLIS = 1_000L
    }
}
