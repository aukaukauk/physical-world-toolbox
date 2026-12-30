package dev.toolbox.feature.gyroangle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/** 锁定下来的读数：角度和当时示意图画在哪一边。 */
data class HeldAngle(val degrees: Float, val clockwise: Boolean)

/**
 * 转角仪页面的状态，每秒最多刷新 60 次。
 *
 * @property available 本机有没有陀螺仪。
 * @property liveAngle 从零点转过了多少度（0–180，最后一位带回差）；还没有读数时为 null。锁定期间没人看，停在锁定的那个数。
 * @property liveClockwise 从屏幕这一面看是不是顺时针转过去的，只给示意图用；写着 0.0° 时为 false。
 * @property held 锁定的读数；锁定期间积分照常进行，解除以后接着显示实时的。
 */
data class GyroAngleUiState(
    val available: Boolean = true,
    val liveAngle: Float? = null,
    val liveClockwise: Boolean = false,
    val held: HeldAngle? = null,
) {
    /** 显示的角度：锁定的，或者实时的。 */
    val angle: Float? get() = held?.degrees ?: liveAngle

    val clockwise: Boolean get() = held?.clockwise ?: liveClockwise

    val supplement: Float? get() = angle?.let(GyroAngleMath::supplement)

    val half: Float? get() = angle?.let(GyroAngleMath::half)

    /** 有读数才能置零、锁定。 */
    val ready: Boolean get() = available && liveAngle != null
}

/**
 * 转角仪：把陀螺仪的转速积分成朝向，显示从零点到现在转过的角度。
 * 积分要吃每一条读数，放在按帧取样之前、传感器线程上；进页面的第一条读数就是零点，点「置零」换成当时的朝向。
 * 读数断过（切到后台超过一秒、数据源中断）以后朝向从头算，零点也跟着回到那一刻。
 * 积分出来的角度本身就是平滑的，不再另加平滑，只给文字的最后一位加回差。
 */
class GyroAngleViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.GYROSCOPE)

    /** 零点：只在同一段连续读数（[generation] 相同）里有效。 */
    private class Reference(val generation: Int, val rotation: Rotation)

    private data class Controls(val reference: Reference? = null, val held: HeldAngle? = null)

    private val controls = MutableStateFlow(Controls())

    /** 只在读数那一路的协程里用。 */
    private val integrator = GyroIntegrator()

    /** 最新一条读数积分出的朝向（不是按帧取样后的）：置零用它。 */
    @Volatile
    private var latest: GyroPose? = null

    /** 文字最后一位（0.1°）的回差，和它对着的零点（换了零点要从头来）。只在拼状态那一路里用。 */
    private val steadyText = DisplayHysteresis(TENTH_DEGREE)
    private var steadyFrom: Reference? = null

    private val poses = (source?.readings ?: emptyFlow())
        .map { integrator.step(it.x, it.y, it.z, it.timestampNanos) }
        .onEach { latest = it }

    // 每条读数都在传感器线程上算出页面要写的数；写出来不一样了才去等下一帧、叫醒主线程，放着不动时一次都不叫
    val state: StateFlow<GyroAngleUiState> =
        combine(poses.map<GyroPose, GyroPose?> { it }.onStart { emit(null) }, controls) { pose, c -> read(pose, c) }
            .distinctUntilChanged()
            .perFrame()
            .stateInScreenWhenChanged(viewModelScope, GyroAngleUiState(available = source != null))

    private fun read(pose: GyroPose?, c: Controls): GyroAngleUiState {
        if (pose == null) return GyroAngleUiState(available = source != null, held = c.held)
        if (c.held != null) return GyroAngleUiState(liveAngle = c.held.degrees, liveClockwise = c.held.clockwise, held = c.held)
        if (c.reference !== steadyFrom) {
            steadyText.reset()
            steadyFrom = c.reference
        }
        val from = c.reference?.takeIf { it.generation == pose.generation }?.rotation ?: Rotation.IDENTITY
        return GyroAngleMath.reading(from, pose.rotation) { angle, clockwise ->
            val degrees = steadyText.apply(angle)
            GyroAngleUiState(liveAngle = degrees, liveClockwise = degrees != 0f && clockwise)
        }
    }

    /** 把现在的朝向当零点，同时解除锁定。 */
    fun zero() {
        val pose = latest ?: return
        controls.value = Controls(reference = Reference(pose.generation, pose.rotation))
    }

    /** 锁定现在显示的读数 / 解除锁定。 */
    fun toggleHold() {
        val shown = state.value
        controls.update { c ->
            when {
                c.held != null -> c.copy(held = null)
                shown.liveAngle != null -> c.copy(held = HeldAngle(shown.liveAngle, shown.liveClockwise))
                else -> c
            }
        }
    }

    private companion object {
        const val TENTH_DEGREE = 0.1f
    }
}
