package dev.toolbox.feature.sky

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
 * @property recordHint 刚点了「记录 RINEX」：按钮暂时显示「后续版本提供」。
 * @property gnssPresent 本机有卫星定位硬件。没有时页面只说明这一点，不申请权限、不显示「正在搜索」。
 */
data class SkyViewUiState(
    val received: Boolean = false,
    val satellites: List<Satellite> = emptyList(),
    val bars: List<Satellite> = emptyList(),
    val legend: List<Pair<Constellation, Int>> = emptyList(),
    val usedCount: Int = 0,
    val accuracyMeters: Float? = null,
    val recordHint: Boolean = false,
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
    recordHint: Boolean,
    gnssPresent: Boolean = true,
): SkyViewUiState {
    if (!gnssPresent) return SkyViewUiState(recordHint = recordHint, gnssPresent = false)
    val visible = SkyMath.visibleSatellites(snapshot?.satellites.orEmpty())
    val fresh = fix != null && (snapshot == null || SkyMath.isFixFresh(fix.timestampNanos, snapshot.timestampNanos))
    return SkyViewUiState(
        received = snapshot != null,
        satellites = visible,
        bars = SkyMath.sortedByCn0(visible),
        legend = SkyMath.constellationCounts(visible),
        usedCount = SkyMath.usedCount(visible),
        accuracyMeters = if (fresh) fix.accuracyMeters else null,
        recordHint = recordHint,
    )
}

/**
 * 卫星天空图。权限和系统定位开关都到位后（页面调用 [setActive]）才订阅卫星状态和卫星定位，
 * 两者都在离开页面或退到后台时由数据源关闭。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SkyViewViewModel(
    private val gnss: GnssStatusSource?,
    private val location: LocationSource,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    /** 本机有卫星定位硬件（数据源不为 null）。没有时页面不申请权限，也不打开定位。 */
    val gnssPresent: Boolean = gnss != null

    /** 权限和定位开关都到位后由页面置 true，此时才打开 GNSS。本机没有卫星定位硬件时始终不打开。 */
    fun setActive(value: Boolean) {
        active.value = value && gnssPresent
    }

    /** RINEX 记录这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onRecord() {
        hintJob?.cancel()
        recordHint.value = true
        hintJob = viewModelScope.launch {
            delay(RECORD_HINT_MILLIS)
            recordHint.value = false
        }
    }

    private val snapshots: Flow<GnssSnapshot?> = active.flatMapLatest { on ->
        if (on && gnss != null) gnss.readings.map<GnssSnapshot, GnssSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
    }

    private val fixes: Flow<LocationFix?> = active.flatMapLatest { on ->
        if (on) location.gnssFixes.map<LocationFix, LocationFix?> { it }.onStart { emit(null) } else flowOf(null)
    }

    val state: StateFlow<SkyViewUiState> =
        combine(snapshots, fixes, recordHint) { s, f, hint -> buildSkyState(s, f, hint, gnssPresent) }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, SkyViewUiState(gnssPresent = gnssPresent))

    companion object {
        const val RECORD_HINT_MILLIS = 2_000L
    }
}
