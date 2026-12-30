package dev.toolbox.feature.sky

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.KeptFreshness
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.startingWithLast
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.feature.gps.GlobePlace
import dev.toolbox.feature.integrity.IntegrityEvent
import dev.toolbox.feature.integrity.IntegrityUiState
import dev.toolbox.feature.integrity.integrityStates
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
 * @property groups 同一批卫星按星座分组，每组从强到弱。没有的星座不出现。
 * @property accuracyMeters 水平精度；还没定位成功或定位已过时为 null，这时不显示。
 * @property place 自己在哪，地球上标的位置：最近一次定位，过时了也留着；还没定位时先用系统记得的大致位置，也没有就是 null。
 * @property gnssPresent 本机有卫星定位硬件。没有时页面只说明这一点，不申请权限、不显示「正在搜索」。
 */
data class SkyViewUiState(
    val received: Boolean = false,
    val satellites: List<Satellite> = emptyList(),
    val groups: Map<Constellation, List<Satellite>> = emptyMap(),
    val usedCount: Int = 0,
    val accuracyMeters: Float? = null,
    val place: GlobePlace? = null,
    val gnssPresent: Boolean = true,
) {
    val visibleCount: Int get() = satellites.size

    /** 只看 [only] 时剩下的卫星；为 null 时是全部。 */
    fun shown(only: Constellation?): List<Satellite> = if (only == null) satellites else groups[only].orEmpty()
}

/** 由一次快照和最近一次定位算出界面状态。纯函数，有单元测试。 */
internal fun buildSkyState(
    snapshot: GnssSnapshot?,
    fix: LocationFix?,
    gnssPresent: Boolean = true,
    approximate: LocationFix? = null,
    isFresh: (fixNanos: Long, snapshotNanos: Long) -> Boolean = { fixAt, now -> SkyMath.isFixFresh(fixAt, now) },
): SkyViewUiState {
    if (!gnssPresent) return SkyViewUiState(gnssPresent = false)
    val visible = SkyMath.visibleSatellites(snapshot?.satellites.orEmpty())
    val fresh = fix != null && (snapshot == null || isFresh(fix.timestampNanos, snapshot.timestampNanos))
    return SkyViewUiState(
        received = snapshot != null,
        satellites = visible,
        groups = SkyMath.byConstellation(visible),
        usedCount = SkyMath.usedCount(visible),
        accuracyMeters = if (fresh) fix.accuracyMeters else null,
        place = (fix ?: approximate)?.let { GlobePlace(it.latitude, it.longitude) },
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
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel(), RecordingPage {

    /** 上次用的看法（天空图或地球），打开页面时用。 */
    val initialPerspective: SkyPerspective = options.choice(OptionKey.VIEW, SkyPerspective.SKY)

    fun savePerspective(perspective: SkyPerspective) = options.put(OptionKey.VIEW, perspective)

    private val active = MutableStateFlow(false)

    /** 本机有卫星定位硬件（数据源不为 null）。没有时页面不申请权限，也不打开定位。 */
    val gnssPresent: Boolean = gnss != null

    /**
     * 录制：每次卫星状态回调（约每秒一次）记一行摘要，断了每秒补一行空的，列见 [SkyRecording]。
     * 时间戳用快照自带的 `elapsedRealtimeNanos`，所以录制器的时钟也用它。
     * 离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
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

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    /** 离开一会儿再回来，卫星状态先到、定位还没轮到时，精度接着写原来的。 */
    private val freshness = KeptFreshness { at, now -> SkyMath.isFixFresh(at, now) }

    private val snapshots: Flow<GnssSnapshot?> = active.flatMapLatest { on ->
        if (on && gnss != null) {
            gnss.readings
                .onStart { freshness.resume(SystemClock.elapsedRealtimeNanos()) }
                .onEach { s ->
                    lastSnapshotNanos = s.timestampNanos
                    if (recorder.isRecording) {
                        SkyRecording.fill(s, lastFix, snapshotRow)
                        recorder.append(snapshotRow, s.timestampNanos)
                    }
                }
        } else {
            flowOf(null)
        }
    }.startingWithLast()

    private val fixes: Flow<LocationFix?> = active.flatMapLatest { on ->
        if (on) {
            location.gnssFixes
                .onEach { lastFix = it }
        } else {
            flowOf(null)
        }
    }.startingWithLast()

    /** 卫星定位可能要等几分钟：地球先转到系统记得的大致位置。 */
    private val approximate: Flow<LocationFix?> = active.flatMapLatest { on ->
        flow { emit(if (on) location.currentApproximate() else null) }
    }.startingWithLast()

    val state: StateFlow<SkyViewUiState> =
        combine(snapshots, fixes, approximate) { s, f, a -> buildSkyState(s, f, gnssPresent, a, freshness::check) }
            .stateInScreenWhenChanged(viewModelScope, SkyViewUiState(gnssPresent = gnssPresent), Dispatchers.Default)

    /** 点一次「重新记录正常值」加一：信号环境那一路重新开始。 */
    private val integrityReset = MutableStateFlow(0)

    /**
     * 「信号环境」卡（干扰和欺骗的提示）。和 [state]、录制完全分开：三路输入（卫星状态、完整的定位结果、
     * 原始观测量）合成一个事件流，由 [integrityStates] 逐条喂给监视器。卫星状态和天空图共享同一次注册；定位结果
     * 要速度，订的是 `gnssLocations`（系统会和 `gnssFixes` 合并成一次请求）；原始观测量订的是不要完整跟踪的
     * `listReadings`，AGC 和接收机钟每个历元都有，芯片照常省电。
     */
    val integrity: StateFlow<IntegrityUiState> = integrityFlow()
        .stateInScreenWhenChanged(viewModelScope, IntegrityUiState(), Dispatchers.Default)

    private fun integrityFlow(): Flow<IntegrityUiState> {
        val statusSource = gnss ?: return flowOf(IntegrityUiState())
        return integrityStates(
            active = active,
            reset = integrityReset,
            rawSupported = measurements != null,
            nanos = SystemClock::elapsedRealtimeNanos,
            wallMillis = System::currentTimeMillis,
        ) {
            merge(
                statusSource.readings.map { IntegrityEvent.Status(it) },
                (measurements?.listReadings ?: emptyFlow()).map { IntegrityEvent.Raw(it) },
                location.gnssLocations.map { IntegrityEvent.Fix(it) },
            )
        }
    }

    /** 「重新记录正常值」：清空正常值，重新记 30 秒。 */
    fun resetIntegrity() {
        integrityReset.value++
    }

    companion object {
        /** 多久检查一次卫星状态有没有断。 */
        const val GAP_CHECK_MILLIS = 1_000L
    }
}
