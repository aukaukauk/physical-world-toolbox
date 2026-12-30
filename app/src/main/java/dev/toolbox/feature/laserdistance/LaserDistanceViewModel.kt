package dev.toolbox.feature.laserdistance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.TofValues
import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.shareInScreen
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.Smoother
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.source.visibleMotion
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/**
 * 激光测距页面的状态，每秒最多刷新 60 次。刻度上的游标另走 [LaserDistanceViewModel.distance] 的轨迹。
 *
 * @property available 本机有没有激光测距传感器。
 * @property liveMm 平滑后的距离；测不到时为 null。锁定期间没有新读数，停在锁定的那个数。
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

/** 平滑后的距离（mm）；可信的读数一条都还没有时为 null。 */
internal class LaserSmoothed(val distance: OneEuroState?) : Trajectory<Float?> {
    override fun at(nanos: Long): Float? = distance?.at(nanos)

    override fun isSettled(nanos: Long): Boolean = distance?.isSettled(nanos) != false
}

/**
 * 原始数组一条条吃：先过 [tracker]，可信的再进 One Euro（[Smoothing.DISTANCE]）。
 * 不可信的也给一份状态，页面才知道该写「测不到」了。
 */
internal class LaserSmoother(private val tracker: LaserTracker) : Smoother<FloatArray, LaserSmoothed> {
    private val filter = OneEuroFilter(Smoothing.DISTANCE)

    override fun update(value: FloatArray, nanos: Long): LaserSmoothed {
        tracker.accept(TofValues.parse(value), nanos)?.let { filter.update(it, nanos) }
        return LaserSmoothed(filter.state)
    }
}

/** @param readings 传感器的原始数组；本机没有这颗传感器时为 null。 */
class LaserDistanceViewModel(readings: Flow<FloatArray>?) : ViewModel() {

    /** 锁定的距离。解除以后（[releasedAt] 是解除的时刻，锁定着时为 null）还留着，等新读数的那一小会儿接着写它。 */
    private class Hold(val mm: Float, val releasedAt: Long? = null)

    private val available = readings != null
    private val tracker = LaserTracker()
    private val hold = MutableStateFlow<Hold?>(null)

    // 写数字用的回差，只在拼状态那一路里用
    private val steady = SteadyDistance()
    private val reset = MutableStateFlow(0)

    /** 每条读数都进 [LaserSmoother]，每秒最多发 60 次。锁定期间画面停着，用不到读数，传感器先关掉，解除时再打开。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val frames = hold.map { it != null && it.releasedAt == null }
        .distinctUntilChanged()
        .flatMapLatest { held ->
            if (held) emptyFlow() else (readings ?: emptyFlow()).smoothPerFrame({ LaserSmoother(tracker) })
        }
        .shareInScreen(viewModelScope)

    /** 平滑后距离（mm）的轨迹；游标在每个显示帧上求值、在绘制阶段读。距离不变时不再发（[visibleMotion]），界面也就不重画。 */
    val distance: StateFlow<Trajectory<Float>?> =
        frames.mapNotNull { f -> f.state.distance?.let { SmoothedFrame<Trajectory<Float>>(it, f.nanos) } }
            .visibleMotion(TofMath::pixelsBetween)
            .stateInScreenWhenChanged<Trajectory<Float>?>(viewModelScope, null)

    val state: StateFlow<LaserDistanceUiState> =
        combine(frames, hold.droppedAfterRelease { it.releasedAt }, tracker.expiry(), reset) { f, h, _, _ ->
            build(f.state, h)
        }
            .stateInScreenWhenChanged(viewModelScope, LaserDistanceUiState(available = available))

    /** 锁定现在显示的距离 / 继续测量。 */
    fun toggleHold() {
        val now = hold.value
        val next = if (now != null && now.releasedAt == null) {
            Hold(now.mm, releasedAt = System.nanoTime())
        } else {
            val at = System.nanoTime()
            val reopening = now?.releasedAt?.let { tracker.awaitingAfter(it, at) } == true
            if (!reopening && tracker.signal(at) != LaserSignal.OK) return
            Hold(state.value.liveMm ?: return)
        }
        tracker.paused = next.releasedAt == null
        hold.value = next
    }

    fun resetShortest() {
        tracker.resetShortest()
        reset.value++
    }

    private fun build(smoothed: LaserSmoothed, hold: Hold?): LaserDistanceUiState {
        val now = System.nanoTime()
        if (hold != null) {
            val released = hold.releasedAt
            if (released == null) return shown(LaserSignal.OK, hold.mm, heldMm = hold.mm)
            if (tracker.awaitingAfter(released, now)) return shown(LaserSignal.OK, hold.mm, heldMm = null)
        }
        val signal = tracker.signal(now)
        val mm = smoothed.at(now)?.takeIf { signal == LaserSignal.OK }
        return shown(signal, mm?.let(steady::apply), heldMm = null)
    }

    private fun shown(signal: LaserSignal, liveMm: Float?, heldMm: Float?) = LaserDistanceUiState(
        available = available,
        signal = signal,
        liveMm = liveMm,
        heldMm = heldMm,
        shortestMm = tracker.shortestMm,
    )
}
