package dev.toolbox.feature.gps

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * GPS 的界面状态（纯数据）。
 *
 * @property fix 最近一次定位；还没定位成功为 null。信号丢了以后仍保留最后一次（[lostSeconds] 不为 0，页面在精度一格写「信号丢失」）。
 * @property lostSeconds 多少秒没有新定位；不到 [GpsViewModel.STALE_SECONDS] 秒为 0。
 * @property usedSatellites 参与定位的卫星数（同一颗星的多个频点算一颗）；还没收到卫星状态为 null。
 * @property firstFixNanos 本次打开后首次定位用时：从开始请求定位到第一个定位结果的时刻。
 * @property copied 刚复制了坐标：按钮暂时显示「已复制」。
 */
data class GpsUiState(
    val gnssPresent: Boolean = true,
    val fix: GnssLocation? = null,
    val lostSeconds: Int = 0,
    val usedSatellites: Int? = null,
    val visibleSatellites: Int? = null,
    val firstFixNanos: Long? = null,
    val format: CoordinateFormat = CoordinateFormat.DECIMAL,
    val held: Boolean = false,
    val copied: Boolean = false,
) {
    val lost: Boolean get() = fix != null && lostSeconds > 0
}

/**
 * GPS。权限和定位开关都到位后（页面调用 [setActive]）才订阅卫星定位和卫星状态；离开页面或退到后台时由数据源注销，锁定时也先停下。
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

    /**
     * 定位和卫星颗数。锁定时读数停在那一刻，定位用不着，先关掉；解锁后重新打开，新的定位到之前写的还是锁定时的。
     */
    private val readings: Flow<GpsUiState> = flow {
        var before: GpsUiState? = null
        val phases = combine(active, controls.map { it.held }.distinctUntilChanged(), ::Pair)
        emitAll(
            phases.flatMapLatest { (on, held) ->
                val from = before
                before = held
                if (!on) flowOf(GpsUiState()) else if (held != null) flowOf(held.copy(lostSeconds = 0)) else measure(from)
            },
        )
    }

    /** 开着定位的一段：每次开始（进入页面、回到前台）都重新计首次定位用时。[from] 是锁定时的读数，解锁后从它接着来。 */
    private fun measure(from: GpsUiState?): Flow<GpsUiState> = flow {
        val start = SystemClock.elapsedRealtimeNanos()
        var clock = start
        var now = GpsUiState(
            fix = from?.fix,
            usedSatellites = from?.usedSatellites,
            visibleSatellites = from?.visibleSatellites,
            firstFixNanos = from?.firstFixNanos,
        )
        emit(now)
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
            // 解锁后还没等到新的定位时，从解锁算起
            emit(now.copy(lostSeconds = now.fix?.let { GpsLogic.lostSeconds(maxOf(it.timestampNanos, start), clock) } ?: 0))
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

        /** 超过这么多秒没有新定位就算信号丢了（GNSS 每秒一次）。 */
        const val STALE_SECONDS = 5
    }
}

/** GPS 页的小判断，纯函数，单元测试覆盖。 */
object GpsLogic {
    /** 多少秒没有新定位；不到 [GpsViewModel.STALE_SECONDS] 秒返回 0（还算新鲜）。 */
    fun lostSeconds(fixNanos: Long, nowNanos: Long): Int {
        val age = ((nowNanos - fixNanos) / 1_000_000_000L).toInt()
        return if (age >= GpsViewModel.STALE_SECONDS) age else 0
    }

    /**
     * 首次定位用时：从开始请求定位（[startNanos]）到这个结果的时刻。结果早于开始时刻（共享流重放的旧结果，
     * 比如刚离开另一个用卫星定位的页面）返回 null：它不是这次请求得到的，不算首次定位。
     */
    fun timeToFirstFix(fixNanos: Long, startNanos: Long): Long? = (fixNanos - startNanos).takeIf { it >= 0L }
}
