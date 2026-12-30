package dev.toolbox.feature.vibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.stateInScreen
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class VibrationViewModel(
    sources: DataSources,
    records: () -> RecordStore,
    appScope: CoroutineScope,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel(), RecordingPage {

    private val source = sources.sensor(DataSourceId.ACCELEROMETER)
    private val nominalHz: Float? = source?.info?.nominalRateHz
    private val defaultRateHz: Int = nominalHz?.let { minOf(it, DEFAULT_RATE_HZ.toFloat()).roundToInt() } ?: DEFAULT_RATE_HZ
    private val highRateHz: Int? = nominalHz?.takeIf { it > DEFAULT_RATE_HZ * HIGH_MIN_RATIO }?.roundToInt()

    private val mode = MutableStateFlow(
        options.choice(OptionKey.MODE, SamplingMode.DEFAULT).takeIf { it != SamplingMode.HIGH || highRateHz != null } ?: SamplingMode.DEFAULT,
    )

    /**
     * 录制：每分析一次记一行摘要（每秒 4 行），列见 [VibrationRecording]。录制中采样率档位不能切换。
     * 离开页面、锁屏也接着录（[RecordingPage]）。
     */
    override val recorder = Recorder(store = records, scope = viewModelScope, finishScope = appScope)

    // 只在分析协程里用，录制器会复制
    private val row = DoubleArray(VibrationRecording.COLUMNS.size)

    init {
        // 传感器注册失败：再录下去只是空白，停止并保存已经录下的
        source?.let { s ->
            viewModelScope.launch {
                s.status.collect { if (it is SensorStatus.Unavailable) recorder.stop(StopCause.SOURCE_LOST) }
            }
        }
    }

    /** 这一档最近一次的结果。离开一会儿再回来要重新攒几秒数据，攒够之前接着显示它。只在分析协程里读写。 */
    private var lastSpectrum: VibrationSpectrum? = null
    private var lastMode: SamplingMode? = null

    /**
     * 按档位订阅加速度计，每条读数（带传感器时间戳）进环形缓冲；另一个协程每 [ANALYSIS_INTERVAL_MILLIS] 分析一次，
     * 录制中顺便记一行。换档时整个重来（旧的订阅取消、缓冲清空）。页面不看了（WhileSubscribed 到期）就注销传感器。
     *
     * 一秒两百条起的读数就在传感器线程上记进缓冲：每条只是写四个数，交给别的线程的话，叫醒它比记下来贵得多。
     */
    private val analysis: Flow<VibrationAnalysis> = mode.flatMapLatest { m ->
        val s = source ?: return@flatMapLatest flowOf(VibrationAnalysis(null, 0f))
        if (m != lastMode) lastSpectrum = null
        lastMode = m
        val period = if (m == SamplingMode.HIGH) FASTEST_PERIOD_MICROS else DEFAULT_PERIOD_MICROS
        channelFlow {
            val analyzer = VibrationAnalyzer()
            launch(SensorThread.dispatcher) { s.readings(period).collect { analyzer.add(it.timestampNanos, it.values) } }
            while (true) {
                delay(ANALYSIS_INTERVAL_MILLIS)
                var progress = 0f
                val spectrum = analyzer.analyze { progress = it }
                if (recorder.isRecording) {
                    VibrationRecording.fill(spectrum, row)
                    recorder.append(row)
                }
                if (spectrum != null) lastSpectrum = spectrum
                send(VibrationAnalysis(lastSpectrum, progress))
            }
        }.onStart { emit(VibrationAnalysis(lastSpectrum, 0f)) }
    }.flowOn(Dispatchers.Default)

    val state: StateFlow<VibrationUiState> =
        combine(analysis, mode) { a, m ->
            VibrationUiState(
                available = source != null,
                mode = m,
                defaultRateHz = defaultRateHz,
                highRateHz = highRateHz,
                spectrum = a.spectrum,
                progress = a.progress,
            )
        }.stateInScreen(
            viewModelScope,
            VibrationUiState(available = source != null, mode = mode.value, defaultRateHz = defaultRateHz, highRateHz = highRateHz),
        )

    /** 换采样率档位。录制中不换（页面上也禁用了）：同一条记录里的上限和分辨率不能变。 */
    fun selectMode(m: SamplingMode) {
        if (m == SamplingMode.HIGH && highRateHz == null) return
        if (recorder.state.value.isActive) return
        mode.value = m
        options.put(OptionKey.MODE, m)
    }

    /** 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。 */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(ToolId.VIBRATION_SPECTRUM, toolName, VibrationRecording.COLUMNS, sourceKey = VibrationRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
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
    }
}
