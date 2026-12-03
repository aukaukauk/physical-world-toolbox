package dev.toolbox.feature.level

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.LowPass
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.perFrame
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
 * 水平仪的文字状态，每帧刷新一次（气泡另走 [LevelBubble]，也是每帧一次，只重画不重组）。
 *
 * @property tilt 显示用的倾角（低通、已按置零校正）；还没有读数时为 null。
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

    /** 加速度计含有手的晃动，给气泡一个很短的低通（τ 60 ms）；重力传感器已经是系统滤过的，不再滤。 */
    private val bubbleFilter = if (sensorKind == LevelSensor.ACCELEROMETER) LowPass(0.06f) else null

    /**
     * 读数文字的低通，让 0.1° 那一位不至于一直跳。气泡不用它。文字每帧刷新，τ 取 100 ms：
     * 静止时一样稳（传感器约 120 Hz，滤波器每秒吃一百多条），转动时只落后约 0.1 秒。
     */
    private val textFilter = LowPass(TEXT_TIME_CONSTANT_SECONDS)

    private class Sample(val bubble: FloatArray, val smooth: FloatArray)

    private class Controls(
        val reference: FloatArray? = null,
        val heldState: LevelUiState? = null,
        val heldBubble: LevelBubble? = null,
    )

    private val controls = MutableStateFlow(Controls())

    /** 最近一条低通后的重力向量，置零时用。 */
    @Volatile private var latestSmooth: FloatArray? = null

    // 一个上游、一处状态（两个低通）：两个下游共用同一次订阅。
    // 低通吃每一条读数（在 Default 上，不占主线程）；之后按帧合并，气泡和文字每帧最多算一次。
    private val samples = (source?.readings ?: emptyFlow())
        .map { r ->
            val g = r.values.copyOf(3)
            val bubble = bubbleFilter?.update(g, r.timestampNanos) ?: g
            val smooth = textFilter.update(g, r.timestampNanos)
            latestSmooth = smooth
            Sample(bubble, smooth)
        }
        .perFrame()
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 气泡：每帧更新一次，界面在绘制阶段读。 */
    val bubble: StateFlow<LevelBubble> =
        combine(samples, controls) { s, c -> c.heldBubble ?: bubbleOf(s.bubble, c.reference) }
            .stateInScreen(viewModelScope, LevelBubble.Hidden)

    /** 文字：和气泡一样每帧更新一次。 */
    val state: StateFlow<LevelUiState> =
        combine(
            samples.map<Sample, Sample?> { it }.onStart { emit(null) },
            controls,
        ) { s, c -> c.heldState ?: textOf(s, c) }
            .stateInScreen(viewModelScope, LevelUiState(sensor = sensorKind))

    fun toggleHold() {
        controls.update { c ->
            if (c.heldState != null) {
                Controls(reference = c.reference)
            } else {
                Controls(c.reference, heldState = state.value.copy(held = true), heldBubble = bubble.value)
            }
        }
    }

    /** 把当前姿态（低通后的重力方向）记为零点。只在本次打开期间有效：ViewModel 随页面销毁。 */
    fun zero() {
        if (!state.value.canZero) return
        val g = latestSmooth ?: return
        controls.update { Controls(reference = g.copyOf()) }
    }

    private fun bubbleOf(g: FloatArray, reference: FloatArray?): LevelBubble {
        val raw = TiltMath.fromGravity(g) ?: return LevelBubble.Hidden
        if (raw.total > LevelMath.RANGE_DEGREES) return LevelBubble.Hidden
        val t = if (reference != null) TiltMath.fromGravity(LevelMath.relativeTo(reference, g)) else raw
        return t?.let { LevelBubble(it.x, it.y, true) } ?: LevelBubble.Hidden
    }

    private fun textOf(s: Sample?, c: Controls): LevelUiState {
        val zeroed = c.reference != null
        val g = s?.smooth ?: return LevelUiState(sensorKind, zeroed = zeroed)
        val raw = TiltMath.fromGravity(g) ?: return LevelUiState(sensorKind, zeroed = zeroed)
        val tooSteep = raw.total > LevelMath.RANGE_DEGREES
        val shown = if (c.reference != null) TiltMath.fromGravity(LevelMath.relativeTo(c.reference, g)) else raw
        return LevelUiState(sensorKind, tilt = shown, tooSteep = tooSteep, zeroed = zeroed)
    }

    private companion object {
        const val TEXT_TIME_CONSTANT_SECONDS = 0.1f
    }
}
