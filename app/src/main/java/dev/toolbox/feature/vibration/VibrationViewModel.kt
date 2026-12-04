package dev.toolbox.feature.vibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 采样率档位。 */
enum class SamplingMode {
    /** 请求 200 Hz（5 ms）：不需要特别的权限，大多数手机都给得到。 */
    DEFAULT,

    /** 请求最快（SENSOR_DELAY_FASTEST）：超过 200 Hz 要 HIGH_SAMPLING_RATE_SENSORS（清单里声明了，普通权限）。 */
    HIGH,
}

/** 正在攒第一段数据、或者分析出了结果。 */
data class VibrationAnalysis(val spectrum: VibrationSpectrum?, val progress: Float)

/**
 * 振动频谱页的状态，每 [VibrationViewModel.ANALYSIS_INTERVAL_MILLIS] 刷新一次。
 *
 * @property defaultRateHz 默认档实际能请求到的采样率：200 Hz 和传感器最快速率里小的那个。
 * @property highRateHz 传感器声明的最快速率；不比默认档快（没有高采样档可选）时为 null。
 * @property spectrum 最近一次分析；还没攒够一个窗口时为 null。
 * @property progress 第一个窗口攒了多少（0..1）。
 */
data class VibrationUiState(
    val available: Boolean = true,
    val mode: SamplingMode = SamplingMode.DEFAULT,
    val defaultRateHz: Int = VibrationViewModel.DEFAULT_RATE_HZ,
    val highRateHz: Int? = null,
    val spectrum: VibrationSpectrum? = null,
    val progress: Float = 0f,
    val recordHint: Boolean = false,
) {
    /** 这一档预计的采样率（还没有实测时用来写上限和坐标轴）。 */
    val expectedRateHz: Int get() = if (mode == SamplingMode.HIGH && highRateHz != null) highRateHz else defaultRateHz

    /** 现在的上限（奈奎斯特频率）：有实测用实测，否则按预计。 */
    val nyquistHz: Double get() = spectrum?.nyquistHz ?: (expectedRateHz / 2.0)

    /**
     * 选了高采样，实测却明显低于传感器声明的最快速率：系统限了速（Android 12 起关闭麦克风使用权限开关时上限 200 Hz，
     * 有的厂商另有限制）。
     */
    val rateCapped: Boolean
        get() = mode == SamplingMode.HIGH && highRateHz != null && spectrum != null &&
            spectrum.sampleRateHz < highRateHz * CAPPED_RATIO

    private companion object {
        const val CAPPED_RATIO = 0.7
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class VibrationViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.ACCELEROMETER)
    private val nominalHz: Float? = source?.info?.nominalRateHz
    private val defaultRateHz: Int = nominalHz?.let { minOf(it, DEFAULT_RATE_HZ.toFloat()).roundToInt() } ?: DEFAULT_RATE_HZ
    private val highRateHz: Int? = nominalHz?.takeIf { it > DEFAULT_RATE_HZ * HIGH_MIN_RATIO }?.roundToInt()

    private val mode = MutableStateFlow(SamplingMode.DEFAULT)
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    /**
     * 按档位订阅加速度计，每条读数（带传感器时间戳）进环形缓冲；另一个协程每 [ANALYSIS_INTERVAL_MILLIS] 分析一次。
     * 换档时整个重来（旧的订阅取消、缓冲清空）。页面不看了（WhileSubscribed 到期）就注销传感器。
     */
    private val analysis: Flow<VibrationAnalysis> = mode.flatMapLatest { m ->
        val s = source ?: return@flatMapLatest flowOf(VibrationAnalysis(null, 0f))
        val period = if (m == SamplingMode.HIGH) FASTEST_PERIOD_MICROS else DEFAULT_PERIOD_MICROS
        channelFlow {
            val analyzer = VibrationAnalyzer()
            launch { s.readings(period).collect { analyzer.add(it.timestampNanos, it.values) } }
            while (true) {
                delay(ANALYSIS_INTERVAL_MILLIS)
                var progress = 0f
                val spectrum = analyzer.analyze { progress = it }
                send(VibrationAnalysis(spectrum, progress))
            }
        }.onStart { emit(VibrationAnalysis(null, 0f)) }
    }.flowOn(Dispatchers.Default)

    val state: StateFlow<VibrationUiState> =
        combine(analysis, mode, recordHint) { a, m, hint ->
            VibrationUiState(
                available = source != null,
                mode = m,
                defaultRateHz = defaultRateHz,
                highRateHz = highRateHz,
                spectrum = a.spectrum,
                progress = a.progress,
                recordHint = hint,
            )
        }.stateInScreen(
            viewModelScope,
            VibrationUiState(available = source != null, defaultRateHz = defaultRateHz, highRateHz = highRateHz),
        )

    fun selectMode(m: SamplingMode) {
        if (m == SamplingMode.HIGH && highRateHz == null) return
        mode.value = m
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

    companion object {
        /** 默认档：200 Hz（5000 µs）。Android 12 起不声明 HIGH_SAMPLING_RATE_SENSORS 时能拿到的最快速率。 */
        const val DEFAULT_RATE_HZ = 200
        const val DEFAULT_PERIOD_MICROS = 5_000

        /** 0 = SENSOR_DELAY_FASTEST。 */
        const val FASTEST_PERIOD_MICROS = 0

        /** 传感器最快速率比默认档快这么多倍以上，才给「高采样」档。 */
        const val HIGH_MIN_RATIO = 1.2f

        const val ANALYSIS_INTERVAL_MILLIS = 250L
        const val RECORD_HINT_MILLIS = 2_000L
    }
}
