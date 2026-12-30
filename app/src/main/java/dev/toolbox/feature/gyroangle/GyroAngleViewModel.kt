package dev.toolbox.feature.gyroangle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.Pose
import dev.toolbox.core.measure.PoseFusion
import dev.toolbox.core.measure.Rotation
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.TurnAxis
import dev.toolbox.core.measure.map
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.shareInScreen
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.MOTION_PX_PER_DP
import dev.toolbox.core.source.MotionSource
import dev.toolbox.core.source.PoseSmoother
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.source.visibleMotion
import dev.toolbox.core.stateInScreenWhenChanged
import kotlin.math.PI
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** 锁定下来的读数：角度和当时示意图画在哪一边。 */
data class HeldAngle(val degrees: Float, val clockwise: Boolean) {
    /** 图上画的角度，见 [GyroAngleViewModel.dial]。 */
    val sweep: Float get() = if (clockwise) -degrees else degrees
}

/**
 * 转角仪页面的状态，每秒最多刷新 60 次。
 *
 * @property available 本机有没有陀螺仪。
 * @property axis 只算绕这根轴的转动。
 * @property liveAngle 从零点转过了多少度（0–180，最后一位带回差）；还没有读数时为 null。锁定期间没人看，停在锁定的那个数。
 * @property liveClockwise 轴朝着自己看是不是顺时针转过去的，只给示意图用；写着 0.0° 时为 false。
 * @property held 锁定的读数；锁定期间积分照常进行，解除以后接着显示实时的。
 */
data class GyroAngleUiState(
    val available: Boolean = true,
    val axis: TurnAxis = TurnAxis.X,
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
 * 转角仪：手机绕选中的那根轴转过的角度，从零点算起。中途拿起来、歪一下再放回来都不影响（[Rotation.turnDegrees]）。
 * 进页面的第一条读数就是零点，点「置零」、换一根轴都换成当时的朝向；选的轴下次打开还在。读数断过（切到后台超过一秒、数据源中断）以后从头算，
 * 零点也跟着回到那一刻。姿态见 [PoseFusion]。
 */
class GyroAngleViewModel(sources: DataSources, private val options: ToolOptions = ToolOptions.None) : ViewModel() {

    private val motion = MotionSource.of(sources)?.takeIf { it.hasGyroscope }

    /** 零点：只在同一段连续读数（[generation] 相同）里有效。 */
    private class Reference(val generation: Int, val rotation: Rotation)

    private data class Controls(val axis: TurnAxis, val reference: Reference? = null, val held: HeldAngle? = null)

    private val controls = MutableStateFlow(Controls(options.choice(OptionKey.AXIS, TurnAxis.X)))

    // 离开页面再回来接着用同一个：朝向是一条条累加出来的
    private val smoother = PoseSmoother(hasGyroscope = true)

    /** 这一段连续读数里的第一条，还没置过零时用。只在 [samples] 的上游里读写。 */
    private var first: Reference? = null

    /** 文字最后一位（0.1°）的回差，和它对着的零点（换了零点要从头来）。只在 [samples] 的上游里用。 */
    private val steadyText = DisplayHysteresis(TENTH_DEGREE)
    private var steadyFrom: Reference? = null

    /** 上一次画的角度，同样只在 [samples] 的上游里读写。 */
    private var sweep = 0f

    /** 一次刷新：姿态、它对着的零点、这一刻画的角度和写的角度。 */
    private class Sample(
        val frame: SmoothedFrame<Pose>,
        val axis: TurnAxis,
        val from: Rotation,
        val sweep: Float,
        val degrees: Float,
        val held: HeldAngle?,
    )

    // 图和文字共用同一次订阅。锁定期间照常累加，解除以后接着算
    private val samples = combine((motion?.samples() ?: emptyFlow()).smoothPerFrame({ smoother }), controls) { frame, c ->
        val pose = frame.state.at(frame.nanos)
        val generation = frame.state.generation
        val from = c.reference?.takeIf { it.generation == generation }
            ?: first?.takeIf { it.generation == generation }
            ?: Reference(generation, pose).also { first = it }
        if (from !== steadyFrom) {
            steadyText.reset()
            steadyFrom = from
        }
        sweep = GyroAngleMath.follow(sweep, Rotation.turnDegrees(from.rotation, pose, c.axis))
        Sample(frame, c.axis, from.rotation, sweep, steadyText.apply(GyroAngleMath.shown(sweep)), c.held)
    }.shareInScreen(viewModelScope)

    /**
     * 图上画的角度的轨迹：每秒最多换 60 次，界面在每个显示帧上求值，在绘制阶段读。放着不动时不再发（[visibleMotion]）。
     * 轴朝着自己看，逆时针转过去为正。
     */
    val dial: StateFlow<Trajectory<Float>> = samples
        .map { s ->
            val path = s.held?.let { Trajectory.constant(it.sweep) }
                ?: s.frame.state.map { GyroAngleMath.near(s.sweep, Rotation.turnDegrees(s.from, it, s.axis)) }
            SmoothedFrame(path, s.frame.nanos)
        }
        .visibleMotion { a, b -> abs(a - b) * PIXELS_PER_DEGREE }
        .stateInScreenWhenChanged(viewModelScope, Trajectory.constant(0f))

    val state: StateFlow<GyroAngleUiState> = samples
        .map { s ->
            val angle = s.held?.degrees ?: s.degrees
            // 写着 0.0° 时正负全是噪声，会来回翻
            GyroAngleUiState(axis = s.axis, liveAngle = angle, liveClockwise = s.held?.clockwise ?: (s.sweep < 0 && angle != 0f), held = s.held)
        }
        .stateInScreenWhenChanged(viewModelScope, GyroAngleUiState(available = motion != null, axis = controls.value.axis))

    /** 把现在的朝向当零点，同时解除锁定。 */
    fun zero() {
        val now = now() ?: return
        controls.update { Controls(it.axis, now) }
    }

    /** 换一根轴，从现在的朝向重新算起，同时解除锁定。 */
    fun selectAxis(axis: TurnAxis) {
        if (axis == controls.value.axis) return
        options.put(OptionKey.AXIS, axis)
        controls.value = Controls(axis, now())
    }

    private fun now(): Reference? =
        samples.replayCache.lastOrNull()?.frame?.state?.let { Reference(it.generation, it.at(System.nanoTime())) }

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

    private object OptionKey {
        const val AXIS = "axis"
    }

    private companion object {
        const val TENTH_DEGREE = 0.1f

        /** 转 1° 时圆环上的球走多少像素：圆环的半径约 135 dp。 */
        const val PIXELS_PER_DEGREE = 135f * PI.toFloat() / 180f * MOTION_PX_PER_DP
    }
}
