package dev.toolbox.feature.laserdistance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroParams
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn

/**
 * 激光测距页面的状态，每秒最多刷新 60 次。刻度上的游标另走 [LaserDistanceViewModel.distance] 的轨迹。
 *
 * @property available 本机有没有激光测距传感器。
 * @property liveMm 平滑后的距离；测不到时为 null。
 * @property heldMm 锁定的距离。
 * @property shortestMm 测到过的最短距离，按原始读数算。
 */
data class LaserDistanceUiState(
    val available: Boolean = true,
    val signal: LaserSignal = LaserSignal.WAITING,
    val liveMm: Float? = null,
    val heldMm: Float? = null,
    val shortestMm: Float? = null,
) {
    /** 显示的距离：锁定的，或者实时的。 */
    val distanceMm: Float? get() = heldMm ?: liveMm

    val spotMm: Float? get() = distanceMm?.let(TofMath::spotDiameterMm)

    val held: Boolean get() = heldMm != null
}

/** @param readings 传感器的原始数组；本机没有这颗传感器时为 null。 */
class LaserDistanceViewModel(readings: Flow<FloatArray>?) : ViewModel() {

    private val available = readings != null
    private val tracker = LaserTracker()
    private val held = MutableStateFlow<Float?>(null)

    // 文字最后一位的回差，只在拼状态那一路里用
    private val steadyMillimeters = DisplayHysteresis(1f)
    private val steadyCentimeters = DisplayHysteresis(10f)

    /** 每条读数都过一遍 [tracker]；不可信的是 null。 */
    private val samples = (readings ?: emptyFlow())
        .map { tracker.accept(TofMath.parse(it), System.nanoTime()) }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    private val smoothed = samples
        .smoothPerFrame(oneEuro<Float?>(SMOOTHING) { it })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 平滑后距离（mm）的轨迹；游标在每个显示帧上求值、在绘制阶段读。 */
    val distance: StateFlow<Trajectory<Float>?> =
        smoothed.map<SmoothedFrame<OneEuroState>, Trajectory<Float>?> { it.state }.stateInScreen(viewModelScope, null)

    val state: StateFlow<LaserDistanceUiState> =
        combine(merge(samples.map { }, smoothed.map { }).perFrame(), held) { _, h -> build(h) }
            .stateInScreen(viewModelScope, LaserDistanceUiState(available = available))

    /** 锁定现在显示的距离 / 继续测量。 */
    fun toggleHold() {
        val next = if (held.value != null) null else state.value.liveMm ?: return
        tracker.paused = next != null
        held.value = next
    }

    fun resetShortest() = tracker.resetShortest()

    private fun build(heldMm: Float?): LaserDistanceUiState {
        val now = System.nanoTime()
        val signal = tracker.signal(now)
        val mm = smoothed.replayCache.lastOrNull()?.state?.at(now)?.takeIf { signal == LaserSignal.OK }
        return LaserDistanceUiState(
            available = available,
            signal = signal,
            liveMm = mm?.let { (if (TofMath.usesCentimeters(it)) steadyMillimeters else steadyCentimeters).apply(it) },
            heldMm = heldMm,
            shortestMm = tracker.shortestMm,
        )
    }

    private companion object {
        /**
         * 距离（mm）的平滑。对着不动的东西噪声约 1–6 mm，手持时每秒晃几十毫米，截止频率只抬零点几赫兹；
         * 以 0.5 m/s 走动时升到约 5 Hz，换一个目标（一下差一两米）时几乎立即到位。
         */
        val SMOOTHING = OneEuroParams(minCutoffHz = 1.2f, beta = 0.008f, settleTolerance = 0.1f)
    }
}
