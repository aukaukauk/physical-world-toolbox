package dev.toolbox.feature.attitude

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update

/**
 * 姿态仪的文字状态，每秒最多刷新 60 次（地平线另走 [AttitudeViewModel.horizon] 的轨迹，按显示帧求值）。
 *
 * @property available 本机有旋转向量传感器。
 * @property attitude 显示用的姿态（平滑，最后一位带回差）；还没有读数时为 null。
 * @property held 锁定中：读数和地平线都停在锁定那一刻。
 */
data class AttitudeUiState(
    val available: Boolean = true,
    val attitude: Attitude? = null,
    val held: Boolean = false,
) {
    /** 手机接近竖直：横滚、航向显示「—」。 */
    val nearVertical: Boolean get() = attitude != null && AttitudeMath.isNearVertical(attitude.pitch)
}

class AttitudeViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.ROTATION_VECTOR)

    private class Controls(
        val heldState: AttitudeUiState? = null,
        val heldHorizon: Trajectory<Attitude?>? = null,
    )

    private val controls = MutableStateFlow(Controls())

    private val steadyPitch = DisplayHysteresis(TENTH_DEGREE)
    private val steadyRoll = DisplayHysteresis(TENTH_DEGREE)
    private val steadyHeading = DisplayHysteresis(ONE_DEGREE, period = 360f)

    // 一次订阅（60 Hz）、一个平滑器：地平线和文字共用同一份平滑结果
    private val samples = (source?.readings ?: emptyFlow())
        .smoothPerFrame({ AttitudeSmoother() })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 地平线的轨迹：界面在每个显示帧上求值，在绘制阶段读。 */
    val horizon: StateFlow<Trajectory<Attitude?>> =
        combine(samples, controls) { s, c -> c.heldHorizon ?: s.state }
            .stateInScreen(viewModelScope, Trajectory.constant(null))

    val state: StateFlow<AttitudeUiState> =
        combine(
            samples.map<SmoothedFrame<AttitudeSmoothed>, SmoothedFrame<AttitudeSmoothed>?> { it }.onStart { emit(null) },
            controls,
        ) { s, c -> c.heldState ?: textOf(s?.let { it.state.at(it.nanos) }) }
            .stateInScreen(viewModelScope, AttitudeUiState(available = source != null))

    /** 锁定 / 继续。锁定时读数和地平线都停在这一刻。 */
    fun toggleHold() {
        controls.update { c ->
            if (c.heldState != null) {
                Controls()
            } else {
                val current = state.value
                if (current.attitude == null) return@update c
                val frozen = Trajectory.constant(horizon.value.at(System.nanoTime()))
                Controls(heldState = current.copy(held = true), heldHorizon = frozen)
            }
        }
    }

    private fun textOf(a: Attitude?): AttitudeUiState {
        if (a == null) return AttitudeUiState(available = source != null)
        val pitch = steadyPitch.apply(a.pitch)
        val vertical = AttitudeMath.isNearVertical(a.pitch)
        val roll = steadyRoll.apply(a.roll)
        val heading = a.heading?.takeUnless { vertical }?.let(steadyHeading::apply)
        return AttitudeUiState(available = source != null, attitude = Attitude(pitch, roll, heading))
    }

    private companion object {
        const val TENTH_DEGREE = 0.1f
        const val ONE_DEGREE = 1f
    }
}
