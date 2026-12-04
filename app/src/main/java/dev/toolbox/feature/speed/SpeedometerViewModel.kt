package dev.toolbox.feature.speed

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.altitude.VerticalSpeedEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 速度表的界面状态（纯数据，速度都是 m/s，界面按 [unit] 换算）。
 *
 * @property speedMps 最近一次定位的水平速度；没有新鲜定位（还在搜索、信号丢了）或定位没给速度时为 null。
 * @property hasFix 收到过定位（区分「还在搜索」和「定位了但没给速度」）。
 * @property lostSeconds 多少秒没有新定位；还新鲜时为 0。
 * @property verticalMps 气压计算出的垂直速度（向上为正）；没有气压计或还没算出来时为 null。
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
    val recordHint: Boolean = false,
) {
    /** 满刻度（km/h）：放得下当前速度和最高速度的最小档。 */
    val fullScaleKmh: Double
        get() = SpeedMath.fullScaleKmh(maxOf(speedMps ?: 0.0, maxMps ?: 0.0) * SpeedUnit.KMH.perMeterPerSecond)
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
) : ViewModel() {

    private val baseState = SpeedometerUiState(gnssPresent = gnssPresent, barometerPresent = pressure != null)
    private val active = MutableStateFlow(false)

    private data class Controls(val unit: SpeedUnit = SpeedUnit.KMH, val recordHint: Boolean = false, val resets: Int = 0)

    private val controls = MutableStateFlow(Controls())
    private var hintJob: Job? = null

    /** 最高、平均：每次定位在收定位的协程里更新一次；「清零」在主线程上，所以加锁。 */
    private val stats = SpeedStats()

    fun setActive(value: Boolean) {
        active.value = value && baseState.gnssPresent
    }

    private val fixes: Flow<GnssLocation?> = active.flatMapLatest { on ->
        if (!on) {
            flowOf(null)
        } else {
            location.gnssLocations
                .onEach { f -> f.speedMetersPerSecond?.let { synchronized(stats) { stats.add(f.timestampNanos, it.toDouble()) } } }
                .map<GnssLocation, GnssLocation?> { it }
                .onStart { emit(null) }
        }
    }

    // 气压 → 高度 → 最近 4 秒的斜率。每条读数都进估计器（在 Default 上），界面每秒最多刷新 10 次
    private val vertical: Flow<Double?> = pressure?.let { source ->
        flow {
            val estimator = VerticalSpeedEstimator()
            source.readings.collect { r ->
                val altitude = BaroMath.altitude(r.x.toDouble())
                emit(if (altitude != null) estimator.update(r.timestampNanos, altitude) else estimator.value)
            }
        }
            .flowOn(Dispatchers.Default)
            .perFrame(maxHz = LIST_REFRESH_HZ)
            .onStart { emit(null) }
    } ?: flowOf(null)

    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(SystemClock.elapsedRealtimeNanos())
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
                verticalMps = v,
                unit = c.unit,
                recordHint = c.recordHint,
            )
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, baseState)

    fun selectUnit(unit: SpeedUnit) = controls.update { it.copy(unit = unit) }

    /** 最高、平均从现在重新算；满刻度跟着回到最小档。 */
    fun reset() {
        synchronized(stats) { stats.reset() }
        controls.update { it.copy(resets = it.resets + 1) }
    }

    /** 记录这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onRecord() {
        hintJob?.cancel()
        controls.update { it.copy(recordHint = true) }
        hintJob = viewModelScope.launch {
            delay(HINT_MILLIS)
            controls.update { it.copy(recordHint = false) }
        }
    }

    companion object {
        const val TICK_MILLIS = 1_000L
        const val HINT_MILLIS = 2_000L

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
