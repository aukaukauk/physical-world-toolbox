package dev.toolbox.feature.height

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuroVector
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/** 测高仪读的是哪个传感器。 */
enum class HeightSensor { GRAVITY, ACCELEROMETER, NONE }

/** 现在进行到哪一步（第 1 步是填距离，一直都能改）。 */
enum class HeightStep { AIM_BASE, AIM_TOP, DONE }

/**
 * 测高仪页面的状态，每秒最多刷新 60 次。
 *
 * @property liveAngle 当前瞄准线的仰角（平滑过、最后一位带回差，度）；还没有读数时为 null。
 * @property base / top 记下来的底部角、顶部角。只瞄顶部的算法不用 [base]。
 */
data class HeightUiState(
    val sensor: HeightSensor = HeightSensor.GRAVITY,
    val method: HeightMethod = HeightMethod.EYE_LEVEL,
    val aim: AimMode = AimMode.EDGE,
    val distance: Float = HeightMath.DEFAULT_DISTANCE,
    val eyeHeight: Float = HeightMath.DEFAULT_EYE_HEIGHT,
    val liveAngle: Float? = null,
    val base: RecordedAngle? = null,
    val top: RecordedAngle? = null,
) {
    val step: HeightStep
        get() = when {
            method == HeightMethod.TWO_ANGLES && base == null -> HeightStep.AIM_BASE
            top == null -> HeightStep.AIM_TOP
            else -> HeightStep.DONE
        }

    /** 顶部角：记下来的，或者正在瞄的（还没记时跟着手机走）。瞄底部那一步还没有顶部角。 */
    val topAngle: Float?
        get() = top?.degrees ?: liveAngle.takeIf { step == HeightStep.AIM_TOP }

    /** 高度（米）；算不出来（还缺角度、角度超范围、顶部不比底部高）时为 null。 */
    val height: Float?
        get() {
            val t = topAngle ?: return null
            return when (method) {
                HeightMethod.EYE_LEVEL -> HeightMath.heightEyeLevel(distance, t, eyeHeight)
                HeightMethod.TWO_ANGLES -> base?.let { HeightMath.heightTwoAngles(distance, t, it.degrees) }
            }
        }

    /** 最近一次记录时手在晃。 */
    val unsteady: Boolean
        get() = listOfNotNull(base, top).any { it.spread > HeightMath.UNSTEADY_SPREAD }

    /** 能按「记录」：有读数，并且角度在能用的范围里。重测随时可以。 */
    val canRecord: Boolean
        get() = step == HeightStep.DONE || (liveAngle != null && HeightMath.usableAngle(liveAngle))
}

/**
 * 测高仪：重力传感器（没有时用加速度计）算瞄准线的仰角，配合用户填的水平距离做三角测量。
 * 读数照水平仪的写法：每条读数都进 One Euro（[Smoothing.GRAVITY]），按帧发出；另外留着最近几秒的原始读数，
 * 记录时用按下之前那 0.5 秒的平均值，不用按下那一下（手指会把手机压歪）。
 */
class HeightViewModel(sources: DataSources) : ViewModel() {

    private val sensorKind: HeightSensor = when {
        sources.sensor(DataSourceId.GRAVITY) != null -> HeightSensor.GRAVITY
        sources.sensor(DataSourceId.ACCELEROMETER) != null -> HeightSensor.ACCELEROMETER
        else -> HeightSensor.NONE
    }
    private val source = when (sensorKind) {
        HeightSensor.GRAVITY -> sources.sensor(DataSourceId.GRAVITY)
        HeightSensor.ACCELEROMETER -> sources.sensor(DataSourceId.ACCELEROMETER)
        HeightSensor.NONE -> null
    }

    private data class Controls(
        val method: HeightMethod = HeightMethod.EYE_LEVEL,
        val aim: AimMode = AimMode.EDGE,
        val distance: Float = HeightMath.DEFAULT_DISTANCE,
        val eyeHeight: Float = HeightMath.DEFAULT_EYE_HEIGHT,
        val base: RecordedAngle? = null,
        val top: RecordedAngle? = null,
    )

    private val controls = MutableStateFlow(Controls())
    private val buffer = GravityBuffer()

    /** 文字最后一位（0.1°）的回差，只在文字那一路（单个收集者）里用。 */
    private val steadyAngle = DisplayHysteresis(TENTH_DEGREE)

    /** 最近一帧平滑后的重力向量：没有足够的原始读数时记录用它。 */
    @Volatile
    private var lastGravity: FloatArray? = null

    private val frames = (source?.readings ?: emptyFlow())
        .onEach { buffer.add(System.nanoTime(), it.values) }
        .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.GRAVITY, maxSize = 3) { it.values })
        .flowOn(Dispatchers.Default)

    val state: StateFlow<HeightUiState> =
        combine(
            frames.map<SmoothedFrame<OneEuroVectorState>, SmoothedFrame<OneEuroVectorState>?> { it }.onStart { emit(null) },
            controls,
        ) { frame, c ->
            val g = frame?.let { it.state.at(it.nanos) }
            if (g != null) lastGravity = g
            val angle = g?.let { HeightMath.elevation(it, c.aim) }?.let(steadyAngle::apply)
            HeightUiState(sensorKind, c.method, c.aim, c.distance, c.eyeHeight, angle, c.base, c.top)
        }.stateInScreen(viewModelScope, HeightUiState(sensor = sensorKind))

    fun selectMethod(method: HeightMethod) = controls.update {
        if (it.method == method) it else it.copy(method = method, base = null, top = null)
    }

    /** 换瞄准方式。已经记下的角度照样有效（角度就是角度，和怎么瞄的无关）。 */
    fun toggleAim() = controls.update { it.copy(aim = if (it.aim == AimMode.EDGE) AimMode.CAMERA else AimMode.EDGE) }

    fun stepDistance(steps: Int) = controls.update { it.copy(distance = HeightMath.stepDistance(it.distance, steps)) }

    fun stepEyeHeight(steps: Int) = controls.update { it.copy(eyeHeight = HeightMath.stepEyeHeight(it.eyeHeight, steps)) }

    /**
     * 主按钮：记下这一步的角度；全部记完以后再按是重测。
     *
     * @param pressNanos 手指按下按钮的时刻（`System.nanoTime()`）；读屏双击这类没有按下的点击传 null，按现在算。
     */
    fun primary(pressNanos: Long?) {
        val c = controls.value
        val step = HeightUiState(method = c.method, base = c.base, top = c.top).step
        if (step == HeightStep.DONE) {
            controls.update { it.copy(base = null, top = null) }
            return
        }
        val angle = steadyAngleBefore(pressNanos ?: System.nanoTime(), c.aim) ?: return
        if (!HeightMath.usableAngle(angle.degrees)) return
        controls.update {
            when (step) {
                HeightStep.AIM_BASE -> it.copy(base = angle)
                else -> it.copy(top = angle)
            }
        }
    }

    private fun steadyAngleBefore(pressNanos: Long, aim: AimMode): RecordedAngle? {
        val to = pressNanos - PRESS_GUARD_NANOS
        return HeightMath.steadyAngle(buffer.snapshot(), to - WINDOW_NANOS, to, aim)
            ?: lastGravity?.let { HeightMath.elevation(it, aim) }?.let { RecordedAngle(it) }
    }

    private companion object {
        const val TENTH_DEGREE = 0.1f

        /** 取按下之前多长一段的平均（纳秒）。 */
        const val WINDOW_NANOS = 500_000_000L

        /** 按下前这一点点也不要：手指快碰到屏幕时手已经在动。 */
        const val PRESS_GUARD_NANOS = 30_000_000L
    }
}
