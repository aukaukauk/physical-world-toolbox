package dev.toolbox.feature.gmeter

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.map
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuroVector
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * G 值仪表的文字状态，每秒最多刷新 60 次（小球另走 [GMeterViewModel.ball] 的轨迹，按显示帧求值）。
 *
 * @property available 本机有加速度计。
 * @property axes 平滑后的三轴读数（g，最后一位带回差）；还没有读数时为 null。
 * @property total 平滑后的合成值（g）。
 * @property peak 本次打开或上次清零以来的峰值（原始读数，不平滑）。
 * @property rangeG 传感器声明的量程（g）；不知道时为 null。
 */
data class GMeterUiState(
    val available: Boolean = true,
    val axes: GVector? = null,
    val total: Float? = null,
    val peak: GPeak = GPeak(),
    val rangeG: Float? = null,
    val recordHint: Boolean = false,
)

class GMeterViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.ACCELEROMETER)
    private val rangeG: Float? = source?.info?.maximumRange?.takeIf { it > 0f }?.let(GMeterMath::toG)
    private val maximumRange: Float = source?.info?.maximumRange ?: 0f

    private val peak = MutableStateFlow(GPeak())
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    private val steadyX = DisplayHysteresis(HUNDREDTH_G)
    private val steadyY = DisplayHysteresis(HUNDREDTH_G)
    private val steadyZ = DisplayHysteresis(HUNDREDTH_G)
    private val steadyTotal = DisplayHysteresis(HUNDREDTH_G)

    // 一次订阅（60 Hz）：每条原始读数先记峰值，再进三个分量各自的 One Euro（Smoothing.ACCELERATION）；
    // 之后每秒最多发 60 次。小球和文字都从同一份平滑结果算
    private val samples = (source?.readings ?: emptyFlow())
        .onEach(::trackPeak)
        .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.ACCELERATION, maxSize = 3) { it.values })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 小球的轨迹（g，x 右、y 上）：界面每个显示帧求值，在绘制阶段读。没有读数时为 null。 */
    val ball: StateFlow<Trajectory<Pair<Float, Float>?>> =
        samples.map { s -> s.state.map<FloatArray, Pair<Float, Float>?> { v -> ballOf(v) } }
            .stateInScreen(viewModelScope, Trajectory.constant(null))

    val state: StateFlow<GMeterUiState> =
        combine(
            samples.map<SmoothedFrame<OneEuroVectorState>, SmoothedFrame<OneEuroVectorState>?> { it }
                .onStart { emit(null) },
            peak,
            recordHint,
        ) { s, p, hint -> textOf(s?.let { it.state.at(it.nanos) }, p, hint) }
            .stateInScreen(viewModelScope, GMeterUiState(available = source != null, rangeG = rangeG))

    /** 峰值清零：从下一条读数重新记。 */
    fun resetPeak() {
        peak.value = GPeak()
    }

    /** 录制：这一版还没有，按钮暂时显示「后续版本提供」。 */
    fun onRecord() {
        hintJob?.cancel()
        recordHint.value = true
        hintJob = viewModelScope.launch {
            delay(RECORD_HINT_MILLIS)
            recordHint.value = false
        }
    }

    private fun trackPeak(reading: SensorReading) {
        val g = GMeterMath.axesInG(reading.values) ?: return
        val saturated = GMeterMath.isSaturated(reading.values, maximumRange)
        peak.update { it.add(g.total, saturated) }
    }

    private fun ballOf(v: FloatArray): Pair<Float, Float>? {
        val g = GMeterMath.axesInG(v) ?: return null
        return GMeterMath.ballPosition(g.x, g.y)
    }

    private fun textOf(values: FloatArray?, p: GPeak, hint: Boolean): GMeterUiState {
        val g = values?.let(GMeterMath::axesInG)
        return GMeterUiState(
            available = source != null,
            axes = g?.let { GVector(steadyX.apply(it.x), steadyY.apply(it.y), steadyZ.apply(it.z)) },
            total = g?.let { steadyTotal.apply(it.total) },
            peak = p,
            rangeG = rangeG,
            recordHint = hint,
        )
    }

    private companion object {
        /** 文字显示到 0.01 g。 */
        const val HUNDREDTH_G = 0.01f
        const val RECORD_HINT_MILLIS = 2_000L
    }
}
