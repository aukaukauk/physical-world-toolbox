package dev.toolbox.feature.gmeter

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.measure.map
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.oneEuroVector
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch

/**
 * G 值仪表的文字状态，每秒最多刷新 60 次（小球另走 [GMeterViewModel.ball] 的轨迹，按显示帧求值）。
 *
 * @property available 本机有加速度计。
 * @property axes 平滑后的三轴读数（g，最后一位带回差）；还没有读数时为 null。
 * @property total 平滑后的合成值（g）。
 * @property rangeG 传感器声明的量程（g）；不知道时为 null。
 */
data class GMeterUiState(
    val available: Boolean = true,
    val axes: GVector? = null,
    val total: Float? = null,
    val rangeG: Float? = null,
)

class GMeterViewModel(
    sources: DataSources,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val source = sources.sensor(DataSourceId.ACCELEROMETER)
    private val rangeG: Float? = source?.info?.maximumRange?.takeIf { it > 0f }?.let(GMeterMath::toG)
    private val maximumRange: Float = source?.info?.maximumRange ?: 0f

    /**
     * 录制：每条原始读数（约 60 Hz）一行，列见 [GMeterRecording]。时间戳用读数自带的 `elapsedRealtimeNanos`，
     * 所以录制器的时钟也用它。离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    // 读数线程（Default）上串行复用，录制器会复制
    private val row = DoubleArray(GMeterRecording.COLUMNS.size)

    init {
        // 传感器注册失败：再录下去只是空白，停止并保存已经录下的
        source?.let { s ->
            viewModelScope.launch {
                s.status.collect { if (it is SensorStatus.Unavailable) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
    }

    private val steadyX = DisplayHysteresis(HUNDREDTH_G)
    private val steadyY = DisplayHysteresis(HUNDREDTH_G)
    private val steadyZ = DisplayHysteresis(HUNDREDTH_G)
    private val steadyTotal = DisplayHysteresis(HUNDREDTH_G)

    // 一次订阅（60 Hz）：每条原始读数录制中先记一行，然后进三个分量各自的 One Euro（Smoothing.ACCELERATION）；
    // 之后每秒最多发 60 次。小球和文字都从同一份平滑结果算
    private val samples = (source?.readings ?: emptyFlow())
        .onEach(::recordRow)
        .smoothPerFrame(oneEuroVector<SensorReading>(Smoothing.ACCELERATION, maxSize = 3) { it.values })
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)

    /** 小球的轨迹（g，x 右、y 上）：界面每个显示帧求值，在绘制阶段读。没有读数时为 null。 */
    val ball: StateFlow<Trajectory<Pair<Float, Float>?>> =
        samples.map { s -> s.state.map<FloatArray, Pair<Float, Float>?> { v -> ballOf(v) } }
            .stateInScreen(viewModelScope, Trajectory.constant(null))

    val state: StateFlow<GMeterUiState> =
        samples.map { textOf(it.state.at(it.nanos)) }
            .stateInScreen(viewModelScope, GMeterUiState(available = source != null, rangeG = rangeG))

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.G_METER, toolName, GMeterRecording.COLUMNS, sourceKey = GMeterRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    private fun recordRow(reading: SensorReading) {
        if (!recorder.isRecording) return
        GMeterRecording.fill(reading.values, maximumRange, row)
        recorder.append(row, reading.timestampNanos)
    }

    private fun ballOf(v: FloatArray): Pair<Float, Float>? {
        val g = GMeterMath.axesInG(v) ?: return null
        return GMeterMath.ballPosition(g.x, g.y)
    }

    private fun textOf(values: FloatArray): GMeterUiState {
        val g = GMeterMath.axesInG(values)
        return GMeterUiState(
            available = source != null,
            axes = g?.let { GVector(steadyX.apply(it.x), steadyY.apply(it.y), steadyZ.apply(it.z)) },
            total = g?.let { steadyTotal.apply(it.total) },
            rangeG = rangeG,
        )
    }

    private companion object {
        /** 文字显示到 0.01 g。 */
        const val HUNDREDTH_G = 0.01f
    }
}
