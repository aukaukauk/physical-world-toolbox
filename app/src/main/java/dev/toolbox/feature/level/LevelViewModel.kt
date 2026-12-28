package dev.toolbox.feature.level

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.map
import dev.toolbox.core.shareInScreen
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.MOTION_PX_PER_DP
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuroVector
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.source.visibleMotion
import dev.toolbox.core.stateInScreenWhenChanged
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/** 水平仪读的是哪个传感器。 */
enum class LevelSensor { GRAVITY, ACCELEROMETER, NONE }

/**
 * 水平仪的文字状态，每秒最多刷新 60 次（气泡另走 [LevelBubble] 的轨迹，按显示帧求值，只重画不重组）。
 *
 * @property mode 手机现在怎么放，决定看 [tilt] 还是 [upright]。两个一直都算着，换的时候退场的那一份还有数。
 * @property tilt 平放时的倾角（平滑、已按置零校正，最后一位带回差）；还没有读数时为 null。
 * @property upright 立着时的读数，同样平滑、校正过；还没有读数时为 null。
 * @property zeroed 现在这种放法置过零没有（平放和立着各置各的）。
 */
data class LevelUiState(
    val sensor: LevelSensor = LevelSensor.GRAVITY,
    val mode: LevelMode = LevelMode.FLAT,
    val tilt: Tilt? = null,
    val upright: UprightTilt? = null,
    val held: Boolean = false,
    val zeroed: Boolean = false,
) {
    /** 离水平差多少度；没有读数、屏幕朝下时为 null。 */
    val off: Float?
        get() = when (mode) {
            LevelMode.FLAT -> tilt?.total
            LevelMode.UPRIGHT -> upright?.let { abs(it.roll) }
            LevelMode.FACE_DOWN -> null
        }

    val isLevel: Boolean get() = off?.let(LevelMath::isLevel) == true

    /**
     * 离水平够远了（[LevelMath.LEAVE_LEVEL_DEGREES] 以外，或屏幕朝下）：调平的触感这时才重新上膛。
     * 和 [isLevel] 之间留一段回差，在 0.5° 附近抖动不会连振。还没有读数时为 false。
     */
    val farFromLevel: Boolean
        get() = mode == LevelMode.FACE_DOWN || off?.let { !LevelMath.isLevel(it) && it >= LevelMath.LEAVE_LEVEL_DEGREES } == true

    /** 置零要求有读数、没锁定。 */
    val canZero: Boolean get() = off != null && !held
}

/**
 * 气泡指在哪。平放时 [x]、[y] 是两个方向的倾角（度，右边高、顶边高为正）；
 * 立着时 [angle] 是「上」在屏幕里的方向（度，见 [UprightMath.angle]），[x]、[y] 不用。
 * [visible] 为 false：没有读数或屏幕朝下。
 */
data class LevelBubble(val x: Float, val y: Float, val visible: Boolean, val angle: Float = Float.NaN) {
    val isUpright: Boolean get() = !angle.isNaN()

    /** 气泡中心相对仪表中心的位置，350 边长的仪表区，y 向下为正。 */
    internal fun offset(): Pair<Float, Float> =
        if (isUpright) UprightMath.railOffset(angle) else LevelMath.bubbleOffset(x, y)

    companion object {
        val Hidden = LevelBubble(0f, 0f, false)

        fun upright(angle: Float) = LevelBubble(0f, 0f, true, angle)

        /** 两个气泡画出来差多少像素。仪表区边长 350 份，比屏幕窄一点，一份约 1 dp。 */
        internal fun pixelsBetween(a: LevelBubble, b: LevelBubble): Float {
            if (a.visible != b.visible) return Float.POSITIVE_INFINITY
            if (!a.visible) return 0f
            val (ax, ay) = a.offset()
            val (bx, by) = b.offset()
            return hypot(ax - bx, ay - by) * MOTION_PX_PER_DP
        }
    }
}

class LevelViewModel(sources: DataSources) : ViewModel() {

    private val sensorKind: LevelSensor = when {
        sources.sensor(DataSourceId.GRAVITY) != null -> LevelSensor.GRAVITY
        sources.sensor(DataSourceId.ACCELEROMETER) != null -> LevelSensor.ACCELEROMETER
        else -> LevelSensor.NONE
    }
    private val source = when (sensorKind) {
        LevelSensor.GRAVITY -> sources.sensor(DataSourceId.GRAVITY)
        LevelSensor.ACCELEROMETER -> sources.sensor(DataSourceId.ACCELEROMETER)
        LevelSensor.NONE -> null
    }

    /** 立着时的零点：那一刻下面那条边的坡度和屏幕的前后倾斜。四条边共用，转 90° 还是对着同一个基准。 */
    private class UprightZero(val roll: Float, val lean: Float)

    private class Controls(
        val reference: FloatArray? = null,
        val uprightZero: UprightZero? = null,
        val heldState: LevelUiState? = null,
        val heldBubble: Trajectory<LevelBubble>? = null,
    )

    private val controls = MutableStateFlow(Controls())

    /** 文字最后一位（0.1°）的回差：平滑后的值落在两个数中间时不来回跳。只在文字那一路（单个收集者）里用。 */
    private val steadyX = DisplayHysteresis(TENTH_DEGREE)
    private val steadyY = DisplayHysteresis(TENTH_DEGREE)
    private val steadyTotal = DisplayHysteresis(TENTH_DEGREE)

    private val steadyRoll = DisplayHysteresis(TENTH_DEGREE)
    private val steadyLean = DisplayHysteresis(TENTH_DEGREE)

    /** 立着时上一次是哪条边在上面（换边带回差）。同样只在文字那一路里读写。 */
    private var edge: Int? = null

    /** 上一次的放法（带回差）。只在 [samples] 的上游里读写，气泡和文字拿到的是同一个判定。 */
    private var mode = LevelMode.FLAT

    private class Sample(val frame: SmoothedFrame<OneEuroVectorState>, val mode: LevelMode)

    // 一个上游、一个平滑器：气泡和文字共用同一次订阅。重力向量的三个分量各自过 One Euro（Smoothing.GRAVITY），
    // 每条读数都进滤波器（在 Default 上，不占主线程）；之后每秒最多发 60 次。气泡和文字都从同一份平滑结果算，
    // 不会一个快一个慢。
    private val samples = (source?.readings ?: emptyFlow())
        .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.GRAVITY, maxSize = 3) { it.values })
        .map { frame ->
            val total = TiltMath.fromGravity(frame.state.at(frame.nanos))?.total ?: Float.NaN
            mode = UprightMath.mode(total, mode)
            Sample(frame, mode)
        }
        .shareInScreen(viewModelScope)

    /**
     * 气泡的轨迹：每秒最多换 60 次，界面在每个显示帧上求值（120 Hz 屏幕上也每帧动），在绘制阶段读。
     * 放着不动时不再发（[visibleMotion]），界面也就不重画。
     */
    val bubble: StateFlow<Trajectory<LevelBubble>> =
        combine(samples, controls) { s, c ->
            SmoothedFrame(c.heldBubble ?: s.frame.state.map { g -> bubbleOf(g, s.mode, c) }, s.frame.nanos)
        }
            .visibleMotion(LevelBubble::pixelsBetween)
            .stateInScreenWhenChanged(viewModelScope, Trajectory.constant(LevelBubble.Hidden))

    /** 文字：和气泡同一份平滑结果，每秒最多刷新 60 次。 */
    val state: StateFlow<LevelUiState> =
        combine(
            samples.map<Sample, Sample?> { it }
                .onStart { emit(null) },
            controls,
        ) { s, c -> c.heldState ?: textOf(s?.let { it.frame.state.at(it.frame.nanos) }, s?.mode ?: LevelMode.FLAT, c) }
            .stateInScreenWhenChanged(viewModelScope, LevelUiState(sensor = sensorKind))

    fun toggleHold() {
        controls.update { c ->
            if (c.heldState != null) {
                Controls(c.reference, c.uprightZero)
            } else {
                val frozen = Trajectory.constant(bubble.value.at(System.nanoTime()))
                Controls(c.reference, c.uprightZero, heldState = state.value.copy(held = true), heldBubble = frozen)
            }
        }
    }

    /** 把当前姿态（平滑后的重力方向）记为零点，平放和立着各记各的。只在本次打开期间有效：ViewModel 随页面销毁。 */
    fun zero() {
        val now = state.value
        if (!now.canZero) return
        val g = samples.replayCache.lastOrNull()?.frame?.state?.at(System.nanoTime()) ?: return
        val top = now.upright?.edge ?: 0
        controls.update { c ->
            if (now.mode == LevelMode.UPRIGHT) {
                Controls(c.reference, UprightZero(UprightMath.wrap(UprightMath.angle(g) - top * 90f), UprightMath.lean(g)))
            } else {
                Controls(g, c.uprightZero)
            }
        }
    }

    private fun flatTilt(g: FloatArray, raw: Tilt, c: Controls): Tilt? =
        if (c.reference != null) TiltMath.fromGravity(LevelMath.relativeTo(c.reference, g)) else raw

    private fun uprightAngle(g: FloatArray, c: Controls): Float =
        UprightMath.wrap(UprightMath.angle(g) - (c.uprightZero?.roll ?: 0f))

    private fun bubbleOf(g: FloatArray, mode: LevelMode, c: Controls): LevelBubble {
        val raw = TiltMath.fromGravity(g) ?: return LevelBubble.Hidden
        return when (mode) {
            LevelMode.FLAT -> flatTilt(g, raw, c)?.let { LevelBubble(it.x, it.y, true) } ?: LevelBubble.Hidden
            LevelMode.UPRIGHT -> LevelBubble.upright(uprightAngle(g, c))
            LevelMode.FACE_DOWN -> LevelBubble.Hidden
        }
    }

    private fun textOf(g: FloatArray?, mode: LevelMode, c: Controls): LevelUiState {
        val zeroed = if (mode == LevelMode.UPRIGHT) c.uprightZero != null else c.reference != null
        val raw = g?.let { TiltMath.fromGravity(it) } ?: return LevelUiState(sensorKind, mode, zeroed = zeroed)
        val flat = flatTilt(g, raw, c)?.let { Tilt(steadyX.apply(it.x), steadyY.apply(it.y), steadyTotal.apply(it.total)) }
        val angle = uprightAngle(g, c)
        val top = UprightMath.edge(angle, edge).also { edge = it }
        val upright = UprightTilt(
            roll = steadyRoll.apply(UprightMath.wrap(angle - top * 90f)),
            lean = steadyLean.apply(UprightMath.lean(g) - (c.uprightZero?.lean ?: 0f)),
            edge = top,
        )
        return LevelUiState(sensorKind, mode, tilt = flat, upright = upright, zeroed = zeroed)
    }

    private companion object {
        /** 文字显示到 0.1°。 */
        const val TENTH_DEGREE = 0.1f
    }
}
