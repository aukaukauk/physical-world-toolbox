package dev.toolbox.feature.gyroangle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.Pose
import dev.toolbox.core.measure.PoseFusion
import dev.toolbox.core.measure.Rotation
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.MotionSource
import dev.toolbox.core.source.PoseSmoother
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.startingWithLast
import dev.toolbox.core.stateInScreenWhenChanged
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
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
 * 转角仪：手机在水平面里转过的角度，从零点算起。中途拿起来、歪一下再放平都不影响（[Rotation.turnDegrees]）。
 * 进页面的第一条读数就是零点，点「置零」换成当时的朝向。读数断过（切到后台超过一秒、数据源中断）以后从头算，
 * 零点也跟着回到那一刻。姿态见 [PoseFusion]。
 */
class GyroAngleViewModel(sources: DataSources) : ViewModel() {

    private val motion = MotionSource.of(sources)?.takeIf { it.hasGyroscope }

    /** 零点：只在同一段连续读数（[generation] 相同）里有效。 */
    private class Reference(val generation: Int, val rotation: Rotation)

    private data class Controls(val reference: Reference? = null, val held: HeldAngle? = null)

    private val controls = MutableStateFlow(Controls())

    // 离开页面再回来接着用同一个：朝向是一条条累加出来的
    private val smoother = PoseSmoother(hasGyroscope = true)

    /** 最新的姿态：置零用它。 */
    @Volatile
    private var latest: Pose? = null

    /** 文字最后一位（0.1°）的回差，和它对着的零点（换了零点要从头来）。只在拼状态那一路里用。 */
    private val steadyText = DisplayHysteresis(TENTH_DEGREE)
    private var steadyFrom: Reference? = null

    private val poses = (motion?.samples() ?: emptyFlow())
        .smoothPerFrame({ smoother })
        .map { it.state }
        .onEach { latest = it }

    val state: StateFlow<GyroAngleUiState> =
        combine(poses.startingWithLast(), controls) { pose, c -> read(pose, c) }
            .stateInScreenWhenChanged(viewModelScope, GyroAngleUiState(available = motion != null))

    private fun read(pose: Pose?, c: Controls): GyroAngleUiState {
        if (pose == null) return GyroAngleUiState(available = motion != null, held = c.held)
        if (c.held != null) return GyroAngleUiState(liveAngle = c.held.degrees, liveClockwise = c.held.clockwise, held = c.held)
        if (c.reference !== steadyFrom) {
            steadyText.reset()
            steadyFrom = c.reference
        }
        val from = c.reference?.takeIf { it.generation == pose.generation }?.rotation ?: Rotation.IDENTITY
        val turn = Rotation.turnDegrees(from, pose.rotation)
        val degrees = steadyText.apply(abs(turn))
        // 写着 0.0° 时两条线重合，画在哪边都一样：这时的正负全是噪声，会来回翻
        return GyroAngleUiState(liveAngle = degrees, liveClockwise = turn < 0 && degrees != 0f)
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
