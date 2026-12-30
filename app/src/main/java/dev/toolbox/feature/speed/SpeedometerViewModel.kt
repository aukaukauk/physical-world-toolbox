package dev.toolbox.feature.speed

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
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
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.TimerFrameClock
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * 速度表的界面状态（纯数据，速度都是 m/s，界面按 [unit] 换算）。
 *
 * @property speedMps 最近一次定位的水平速度；没有新鲜定位（还在搜索、信号丢了）或定位没给速度时为 null。
 * @property hasFix 收到过定位（区分「还在搜索」和「定位了但没给速度」）。
 * @property lostSeconds 多少秒没有新定位；还新鲜时为 0。
 * @property verticalMps 气压计算出的垂直速度（向上为正），写出来的那一位小数变了才换新的；没有气压计或还没算出来时为 null。
 */
data class SpeedometerUiState(
    val gnssPresent: Boolean = true,
    val barometerPresent: Boolean = true,
    val speedMps: Double? = null,
    val speedAccuracyMps: Double? = null,
    val hasFix: Boolean = false,
    val lostSeconds: Int = 0,
    val maxMps: Double? = null,
    val avgMps: Double? = null,
    val verticalMps: Double? = null,
    val unit: SpeedUnit = SpeedUnit.KMH,
) {
    /** 满刻度（按 [unit]）：放得下当前速度和最高速度的最小档。 */
    val fullScale: Int
        get() = SpeedMath.fullScale(unit.fromMetersPerSecond(maxOf(speedMps ?: 0.0, maxMps ?: 0.0)))
}

/**
 * 速度表。水平速度要精确位置权限，页面在权限和定位开关到位后调用 [setActive] 才订阅卫星定位；
 * 垂直速度只要气压计，不需要权限，打开页面就订阅。两者都在离开页面或退到后台时由数据源注销。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeedometerViewModel(
    private val location: LocationSource,
    private val pressure: SensorSource?,
    gnssPresent: Boolean,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel(), RecordingPage {

    private val baseState = SpeedometerUiState(
        gnssPresent = gnssPresent,
        barometerPresent = pressure != null,
        unit = options.choice(OptionKey.UNIT, SpeedUnit.KMH),
    )
    private val active = MutableStateFlow(false)

    private data class Controls(val unit: SpeedUnit = SpeedUnit.KMH, val resets: Int = 0)

    private val controls = MutableStateFlow(Controls(unit = baseState.unit))

    /** 最高、平均：每次定位在收定位的协程里更新一次；「清零」在主线程上，所以加锁。 */
    private val stats = SpeedStats()

    /**
     * 录制：每次定位一行，信号断了每秒补一行空的定位，列见 [SpeedRecording]。时间戳用定位自带的
     * `elapsedRealtimeNanos`，所以录制器的时钟也用它。离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 定位和每秒的空行在 combine 的两个上游协程里：各用各的数组（录制器会复制）
    private val fixRow = DoubleArray(SpeedRecording.COLUMNS.size)
    private val emptyRow = DoubleArray(SpeedRecording.COLUMNS.size)

    @Volatile
    private var lastFixNanos: Long? = null

    /** 只有气压计仍工作、且和这一行相隔不远的斜率才可使用。 */
    @Volatile
    private var pressureSpeed: PressureSpeed? = null

    private fun verticalAt(nanos: Long) =
        if (pressure?.status?.value == SensorStatus.Listening) pressureSpeed?.at(nanos) else null

    /**
     * 权限和定位开关到位后由页面置 true，此时才订阅卫星定位。录制中变成 false（收回了权限、关了定位）：
     * 定位没了，停止并保存已经录下的。
     */
    fun setActive(value: Boolean) {
        val on = value && baseState.gnssPresent
        if (!on && active.value) recorder.stop(StopCause.SOURCE_LOST)
        active.value = on
    }

    private val fixes: Flow<GnssLocation?> = active.flatMapLatest { on ->
        if (!on) {
            flowOf(null)
        } else {
            location.gnssLocations
                .onEach { f ->
                    f.speedMetersPerSecond?.let { synchronized(stats) { stats.add(f.timestampNanos, it.toDouble()) } }
                    lastFixNanos = f.timestampNanos
                    if (recorder.isRecording) {
                        SpeedRecording.fill(f, verticalAt(f.timestampNanos), fixRow)
                        recorder.append(fixRow, f.timestampNanos)
                    }
                }
                .map<GnssLocation, GnssLocation?> { it }
                .onStart { emit(null) }
        }
    }

    // 气压 → 高度 → 最近 4 秒的斜率。每条读数都进估计器（在传感器线程上，窗口里只有两百来条），录制用的是算出来的原数。
    // 往页面传的只看写出来的那一位小数：写出来的没变就不传，变了每秒最多传 10 次。原数的后几位一直在动，照着传的话
    // 手机放着不动，页面也要跟着一秒更新十次
    private val vertical: Flow<Double?> = pressure?.let { source ->
        flow {
            val fit = PressureSpeed()
            pressureSpeed = fit
            try {
                source.readings.collect { r -> emit(fit.update(r)) }
            } finally {
                pressureSpeed = null
            }
        }
            .distinctUntilChanged(SpeedMath::sameVerticalText)
            .perFrame(TimerFrameClock, maxHz = LIST_REFRESH_HZ)
            .combine(source.status) { v, status -> v.takeIf { status == SensorStatus.Listening } }
            .onStart { emit(null) }
    } ?: flowOf(null)

    private val ticks: Flow<Long> = flow {
        while (true) {
            val now = SystemClock.elapsedRealtimeNanos()
            // 信号断了（或者还没定位）：这一秒补一行定位留空的
            if (recorder.isRecording && SpeedRecording.needsEmptyRow(lastFixNanos, now)) {
                SpeedRecording.fill(null, verticalAt(now), emptyRow)
                recorder.append(emptyRow, now)
            }
            emit(now)
            delay(TICK_MILLIS)
        }
    }

    val state: StateFlow<SpeedometerUiState> =
        combine(fixes, vertical, ticks, controls) { fix, v, now, c ->
            val lost = fix?.let { SpeedLogic.lostSeconds(it.timestampNanos, now) } ?: 0
            val fresh = fix != null && lost == 0
            val (max, avg) = synchronized(stats) { stats.maxMetersPerSecond to stats.averageMetersPerSecond }
            baseState.copy(
                speedMps = fix?.speedMetersPerSecond?.toDouble()?.takeIf { fresh },
                speedAccuracyMps = fix?.speedAccuracyMetersPerSecond?.toDouble()?.takeIf { fresh },
                hasFix = fix != null,
                lostSeconds = lost,
                maxMps = max,
                avgMps = avg,
                verticalMps = v?.takeIf { verticalAt(now) != null },
                unit = c.unit,
            )
        }
            .stateInScreenWhenChanged(viewModelScope, baseState)

    fun selectUnit(unit: SpeedUnit) {
        controls.update { it.copy(unit = unit) }
        options.put(OptionKey.UNIT, unit)
    }

    /** 最高、平均从现在重新算；满刻度跟着回到最小档。录下的每一行不受影响。 */
    fun reset() {
        synchronized(stats) { stats.reset() }
        controls.update { it.copy(resets = it.resets + 1) }
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.SPEEDOMETER, toolName, SpeedRecording.COLUMNS, sourceKey = SpeedRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    /** 垂直速度那一列来自气压计。 */
    override val extraSources = setOf(DataSourceId.PRESSURE.key)

    override fun onCleared() {
        recorder.close()
    }

    companion object {
        const val TICK_MILLIS = 1_000L

        /** 超过这么多秒没有新定位就不再显示速度（GNSS 每秒一次）。 */
        const val STALE_SECONDS = 3
    }
}

/** 速度表的小判断，纯函数，单元测试覆盖。 */
object SpeedLogic {
    /** 多少秒没有新定位；不到 [SpeedometerViewModel.STALE_SECONDS] 秒返回 0（还算新鲜）。 */
    fun lostSeconds(fixNanos: Long, nowNanos: Long): Int {
        val age = ((nowNanos - fixNanos) / 1_000_000_000L).toInt()
        return if (age >= SpeedometerViewModel.STALE_SECONDS) age else 0
    }
}
