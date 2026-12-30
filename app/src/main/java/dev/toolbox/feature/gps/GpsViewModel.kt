package dev.toolbox.feature.gps

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.KeptFreshness
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.feature.sky.SkyMath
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
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * GPS 的界面状态（纯数据）。
 *
 * @property fix 最近一次定位；还没定位成功为 null。信号丢了以后仍保留最后一次。
 * @property lost 定位过，但 [GpsViewModel.STALE_NANOS] 没有新定位了：页面在精度一格写「信号丢失」。
 * @property usedSatellites 参与定位的卫星数（同一颗星的多个频点算一颗）；还没收到卫星状态为 null。
 * @property firstFixNanos 打开这一页后首次定位用时：从开始请求定位到第一个定位结果的时刻。
 * @property copied 刚复制了坐标：按钮暂时显示「已复制」。
 */
data class GpsUiState(
    val gnssPresent: Boolean = true,
    val fix: GnssLocation? = null,
    val lost: Boolean = false,
    val usedSatellites: Int? = null,
    val visibleSatellites: Int? = null,
    val firstFixNanos: Long? = null,
    val format: CoordinateFormat = CoordinateFormat.DECIMAL,
    val held: Boolean = false,
    val copied: Boolean = false,
)

/**
 * GPS。权限和定位开关都到位后（页面调用 [setActive]）才订阅卫星定位和卫星状态；离开页面或退到后台时由数据源注销。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GpsViewModel(
    private val gnss: GnssStatusSource?,
    private val location: LocationSource,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    val gnssPresent: Boolean = gnss != null

    private val active = MutableStateFlow(false)

    private data class Controls(
        val format: CoordinateFormat = CoordinateFormat.DECIMAL,
        val held: GpsUiState? = null,
        val copied: Boolean = false,
    )

    private val controls = MutableStateFlow(Controls(format = options.choice(OptionKey.FORMAT, CoordinateFormat.DECIMAL)))
    private var copiedJob: Job? = null

    /** 权限和定位开关都到位后由页面置 true。本机没有卫星定位硬件时始终不打开。 */
    fun setActive(value: Boolean) {
        active.value = value && gnssPresent
    }

    /** 定位和卫星颗数。锁定时照样收：点「继续」马上就是现在的位置，不用重新等卫星。 */
    private val readings: Flow<GpsUiState> = active.flatMapLatest { on ->
        if (!on) now = GpsUiState()
        if (on) measure() else flowOf(now)
    }

    /** 手里的读数。离开一会儿再回来先接着写它，不清空闪一下。只在 [readings] 里读写。 */
    private var now = GpsUiState()

    /** 回来时还没轮到新的定位，不算信号断了。 */
    private val freshness = KeptFreshness { at, now -> !GpsLogic.isLost(at, now) }

    private fun current(clock: Long) = now.copy(lost = now.fix?.let { !freshness.check(it.timestampNanos, clock) } == true)

    /** 开着定位的一段。 */
    private fun measure(): Flow<GpsUiState> = flow {
        val start = SystemClock.elapsedRealtimeNanos()
        freshness.resume(start)
        var clock = start
        emit(current(start))
        merge(location.gnssLocations, gnss?.readings ?: emptyFlow(), ticks).collect { event ->
            when (event) {
                is GnssLocation -> {
                    // 共享流可能先重放别的页面刚拿到的结果（早于开始时刻）：不算首次定位，等下一个
                    val sinceStart = GpsLogic.timeToFirstFix(event.timestampNanos, start) ?: return@collect
                    now = now.copy(fix = event, firstFixNanos = now.firstFixNanos ?: sinceStart)
                }
                is GnssSnapshot -> {
                    val visible = SkyMath.visibleSatellites(event.satellites)
                    now = now.copy(usedSatellites = SkyMath.usedCount(visible), visibleSatellites = visible.size)
                }
                is Long -> clock = event
            }
            emit(current(clock))
        }
    }

    /** 每秒一次：算「多久没有新定位」。 */
    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(SystemClock.elapsedRealtimeNanos())
            delay(TICK_MILLIS)
        }
    }

    val state: StateFlow<GpsUiState> =
        combine(readings, controls) { r, c ->
            (c.held ?: r).copy(gnssPresent = gnssPresent, format = c.format, held = c.held != null, copied = c.copied)
        }
            .stateInScreenWhenChanged(viewModelScope, GpsUiState(gnssPresent = gnssPresent, format = controls.value.format))

    fun selectFormat(format: CoordinateFormat) {
        controls.update { it.copy(format = format) }
        options.put(OptionKey.FORMAT, format)
    }

    /** 锁定 / 继续。还没有定位时不锁。 */
    fun toggleHold() {
        controls.update { c ->
            when {
                c.held != null -> c.copy(held = null)
                state.value.fix != null -> c.copy(held = state.value.copy(held = true))
                else -> c
            }
        }
    }

    /** 页面把坐标放进剪贴板以后调用：按钮暂时显示「已复制」。 */
    fun onCopied() {
        copiedJob?.cancel()
        controls.update { it.copy(copied = true) }
        copiedJob = viewModelScope.launch {
            delay(HINT_MILLIS)
            controls.update { it.copy(copied = false) }
        }
    }

    companion object {
        const val TICK_MILLIS = 1_000L
        const val HINT_MILLIS = 2_000L

        /** 这么久没有新定位就算信号丢了（GNSS 每秒一次）。 */
        const val STALE_NANOS = 5_000_000_000L
    }
}

/** GPS 页的小判断，纯函数，单元测试覆盖。 */
object GpsLogic {
    /** 信号丢了：最近一次定位离现在有 [GpsViewModel.STALE_NANOS] 了。 */
    fun isLost(fixNanos: Long, nowNanos: Long): Boolean = nowNanos - fixNanos >= GpsViewModel.STALE_NANOS

    /**
     * 首次定位用时：从开始请求定位（[startNanos]）到这个结果的时刻。结果早于开始时刻（共享流重放的旧结果，
     * 比如刚离开另一个用卫星定位的页面）返回 null：它不是这次请求得到的，不算首次定位。
     */
    fun timeToFirstFix(fixNanos: Long, startNanos: Long): Long? = (fixNanos - startNanos).takeIf { it >= 0L }
}
