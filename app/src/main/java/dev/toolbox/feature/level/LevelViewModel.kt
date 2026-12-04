package dev.toolbox.feature.level

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.map
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuroVector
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

/** 水平仪读的是哪个传感器。 */
enum class LevelSensor { GRAVITY, ACCELEROMETER, NONE }

/**
 * 水平仪的文字状态，每秒最多刷新 60 次（气泡另走 [LevelBubble] 的轨迹，按显示帧求值，只重画不重组）。
 *
 * @property tilt 显示用的倾角（平滑、已按置零校正，最后一位带回差）；还没有读数时为 null。
 * @property tooSteep 手机本身的总倾角超过 ±45°（不看置零），此时不给读数。
 */
data class LevelUiState(
    val sensor: LevelSensor = LevelSensor.GRAVITY,
    val tilt: Tilt? = null,
    val tooSteep: Boolean = false,
    val held: Boolean = false,
    val zeroed: Boolean = false,
) {
    val isLevel: Boolean get() = tilt != null && !tooSteep && LevelMath.isLevel(tilt.total)

    /**
     * 离水平够远了（[LevelMath.LEAVE_LEVEL_DEGREES] 以外，或超出量程）：调平的触感这时才重新上膛。
     * 和 [isLevel] 之间留一段回差，在 0.5° 附近抖动不会连振。还没有读数时为 false。
     */
    val farFromLevel: Boolean get() = tooSteep || (tilt != null && !LevelMath.isLevel(tilt.total) && tilt.total >= LevelMath.LEAVE_LEVEL_DEGREES)

    /** 置零要求有读数、在量程内、没锁定。 */
    val canZero: Boolean get() = tilt != null && !tooSteep && !held
}

/** 气泡位置，单位度（x 右边高为正，y 顶边高为正）。[visible] 为 false：没有读数或超出量程。 */
data class LevelBubble(val x: Float, val y: Float, val visible: Boolean) {
    companion object {
        val Hidden = LevelBubble(0f, 0f, false)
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

    private class Controls(
        val reference: FloatArray? = null,
        val heldState: LevelUiState? = null,
        val heldBubble: Trajectory<LevelBubble>? = null,
    )

    private val controls = MutableStateFlow(Controls())

    /** 文字最后一位（0.1°）的回差：平滑后的值落在两个数中间时不来回跳。只在文字那一路（单个收集者）里用。 */
    private val steadyX = DisplayHysteresis(TENTH_DEGREE)
    private val steadyY = DisplayHysteresis(TENTH_DEGREE)
    private val steadyTotal = DisplayHysteresis(TENTH_DEGREE)

    /** 上一次是不是超出量程（「太斜了」带回差，见 [LevelMath.tooSteep]）。同样只在文字那一路里读写。 */
    private var steep = false

    // 一个上游、一个平滑器：气泡和文字共用同一次订阅。重力向量的三个分量各自过 One Euro（Smoothing.GRAVITY），
    // 每条读数都进滤波器（在 Default 上，不占主线程）；之后每秒最多发 60 次。气泡和文字都从同一份平滑结果算，
    // 不会一个快一个慢。
    private val samples = (source?.readings ?: emptyFlow())
        .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.GRAVITY, maxSize = 3) { it.values })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 气泡的轨迹：每秒最多换 60 次，界面在每个显示帧上求值（120 Hz 屏幕上也每帧动），在绘制阶段读。 */
    val bubble: StateFlow<Trajectory<LevelBubble>> =
        combine(samples, controls) { s, c -> c.heldBubble ?: s.state.map { g -> bubbleOf(g, c.reference) } }
            .stateInScreen(viewModelScope, Trajectory.constant(LevelBubble.Hidden))

    /** 文字：和气泡同一份平滑结果，每秒最多刷新 60 次。 */
    val state: StateFlow<LevelUiState> =
        combine(
            samples.map<SmoothedFrame<OneEuroVectorState>, SmoothedFrame<OneEuroVectorState>?> { it }
                .onStart { emit(null) },
            controls,
        ) { s, c -> c.heldState ?: textOf(s?.let { it.state.at(it.nanos) }, c) }
            .stateInScreen(viewModelScope, LevelUiState(sensor = sensorKind))

    fun toggleHold() {
        controls.update { c ->
            if (c.heldState != null) {
                Controls(reference = c.reference)
            } else {
                val frozen = Trajectory.constant(bubble.value.at(System.nanoTime()))
                Controls(c.reference, heldState = state.value.copy(held = true), heldBubble = frozen)
            }
        }
    }

    /** 把当前姿态（平滑后的重力方向）记为零点。只在本次打开期间有效：ViewModel 随页面销毁。 */
    fun zero() {
        if (!state.value.canZero) return
        val g = samples.replayCache.lastOrNull()?.state?.at(System.nanoTime()) ?: return
        controls.update { Controls(reference = g) }
    }

    private fun bubbleOf(g: FloatArray, reference: FloatArray?): LevelBubble {
        val raw = TiltMath.fromGravity(g) ?: return LevelBubble.Hidden
        if (raw.total > LevelMath.RANGE_DEGREES) return LevelBubble.Hidden
        val t = if (reference != null) TiltMath.fromGravity(LevelMath.relativeTo(reference, g)) else raw
        return t?.let { LevelBubble(it.x, it.y, true) } ?: LevelBubble.Hidden
    }

    private fun textOf(g: FloatArray?, c: Controls): LevelUiState {
        val zeroed = c.reference != null
        if (g == null) return LevelUiState(sensorKind, zeroed = zeroed)
        val raw = TiltMath.fromGravity(g) ?: return LevelUiState(sensorKind, zeroed = zeroed)
        val tooSteep = LevelMath.tooSteep(raw.total, steep).also { steep = it }
        val shown = if (c.reference != null) TiltMath.fromGravity(LevelMath.relativeTo(c.reference, g)) else raw
        val steady = shown?.let { Tilt(steadyX.apply(it.x), steadyY.apply(it.y), steadyTotal.apply(it.total)) }
        return LevelUiState(sensorKind, tilt = steady, tooSteep = tooSteep, zeroed = zeroed)
    }

    private companion object {
        /** 文字显示到 0.1°。 */
        const val TENTH_DEGREE = 0.1f
    }
}
