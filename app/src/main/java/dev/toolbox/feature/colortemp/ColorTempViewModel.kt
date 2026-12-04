package dev.toolbox.feature.colortemp

import android.hardware.camera2.CameraMetadata
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.ColorCalibration
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.camera.YuvSampling
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 用哪种办法从相机估计光源颜色。 */
enum class CctMethod {
    /** 自动白平衡估计的光源颜色 + 相机出厂的 DNG 色彩标定矩阵（首选）。 */
    AWB_NEUTRAL,

    /** 没有标定矩阵：白平衡固定在「日光」预设，看画面中心的平均颜色（备用）。 */
    DAYLIGHT_PRESET,

    /** 两种都做不了（没有标定矩阵，也不支持日光预设）。 */
    UNSUPPORTED,
}

/** 画面太暗 / 太亮，估计不可靠。 */
enum class ColorTempHint { DARK, BRIGHT }

/**
 * 色温估算的界面状态（纯数据）。
 *
 * @property kelvin 相关色温；还没有结果时为 null。
 * @property lux 光线传感器的照度（和色温无关，原稿同屏显示）。
 * @property method 估计办法；相机还没打开时为 null。
 */
data class ColorTempUiState(
    val kelvin: Double? = null,
    val duv: Double? = null,
    val lux: Float? = null,
    val luxAvailable: Boolean = true,
    val method: CctMethod? = null,
    val hint: ColorTempHint? = null,
    val recordHint: Boolean = false,
) {
    val referenceIndex: Int? get() = kelvin?.let(ColorTempMath::referenceIndex)
    val outOfRange: Boolean get() = kelvin != null && (kelvin < ColorTempMath.RANGE_LOW_K || kelvin > ColorTempMath.RANGE_HIGH_K)
    val offLocus: Boolean get() = duv != null && abs(duv) > ColorTempMath.OFF_LOCUS_DUV
}

/**
 * 色温估算。逐帧在分析线程上估计一次光源色度，取最近约 1 秒的中位数（按 mired），每秒更新 4 次。
 * 办法见 [ColorTempMath]：首选自动白平衡 + DNG 标定矩阵；相机没有标定矩阵时改用日光预设。
 */
class ColorTempViewModel(sources: DataSources) : ViewModel() {

    private val light = sources.sensor(DataSourceId.LIGHT)

    private val _method = MutableStateFlow<CctMethod?>(null)

    /** 估计办法；页面按它决定白平衡设置（日光预设时固定白平衡）。 */
    val method: StateFlow<CctMethod?> = _method.asStateFlow()

    private val estimate = MutableStateFlow<Pair<Double, Double>?>(null)
    private val hint = MutableStateFlow<ColorTempHint?>(null)
    private val recordHint = MutableStateFlow(false)

    @Volatile
    private var calibration: ColorCalibration? = null

    @Volatile
    private var daylightSupported = false

    /** 换了办法（或重新打开相机）时加一，分析线程看到后清空累积的结果。 */
    @Volatile
    private var generation = 0

    // ── 只在分析线程上用 ──
    private var seenGeneration = -1
    private val mireds = ArrayDeque<Double>()
    private val duvs = ArrayDeque<Double>()
    private var withoutNeutral = 0
    private var lastPublish = Long.MIN_VALUE

    /** 相机状态变了（页面调用）：打开后按这台相机的能力选办法。 */
    fun onCamera(status: CameraStatus) {
        if (status !is CameraStatus.Open) return
        val info = status.info
        calibration = info.colorCalibration
        daylightSupported = CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT in info.awbModes
        setMethod(
            when {
                calibration != null -> CctMethod.AWB_NEUTRAL
                daylightSupported -> CctMethod.DAYLIGHT_PRESET
                else -> CctMethod.UNSUPPORTED
            },
        )
    }

    private fun setMethod(m: CctMethod) {
        if (_method.value == m) return
        _method.value = m
        generation++
        estimate.value = null
        hint.value = null
    }

    val analyzer = FrameAnalyzer { frame -> analyze(frame) }

    private fun analyze(frame: CameraFrame) {
        if (seenGeneration != generation) {
            seenGeneration = generation
            mireds.clear()
            duvs.clear()
            withoutNeutral = 0
        }
        val xy = when (_method.value) {
            CctMethod.AWB_NEUTRAL -> awbNeutral(frame)
            CctMethod.DAYLIGHT_PRESET -> daylightPreset(frame)
            CctMethod.UNSUPPORTED, null -> null
        } ?: return
        val cct = ColorTempMath.cct(xy[0], xy[1])
        mireds.addLast(1e6 / cct.kelvin)
        duvs.addLast(cct.duv)
        while (mireds.size > WINDOW) {
            mireds.removeFirst()
            duvs.removeFirst()
        }
        val now = frame.timestampNanos
        if (mireds.size >= MIN_FRAMES && (lastPublish == Long.MIN_VALUE || now - lastPublish >= PUBLISH_INTERVAL_NANOS)) {
            lastPublish = now
            estimate.value = 1e6 / median(mireds) to median(duvs)
        }
    }

    /** 首选：白平衡估计的光源颜色（中性点，或增益的倒数）经标定矩阵换回 xy。 */
    private fun awbNeutral(frame: CameraFrame): DoubleArray? {
        val cal = calibration ?: return null
        val md = frame.metadata
        val neutral = md?.neutralColorPoint?.toDoubleArray() ?: md?.colorGains?.let(ColorTempMath::neutralFromGains)
        if (neutral == null) {
            // 这台相机不报告白平衡结果：改用日光预设
            if (++withoutNeutral >= NO_NEUTRAL_FRAMES) {
                setMethod(if (daylightSupported) CctMethod.DAYLIGHT_PRESET else CctMethod.UNSUPPORTED)
            }
            return null
        }
        withoutNeutral = 0
        hint.value = exposureHint(frame)
        return ColorTempMath.neutralToXy(neutral, cal)
    }

    /** 备用：日光预设生效后，画面中心的平均颜色。 */
    private fun daylightPreset(frame: CameraFrame): DoubleArray? {
        // 白平衡还没切到日光预设的帧不算
        if (frame.metadata?.awbMode != CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT) return null
        val h = exposureHint(frame)
        hint.value = h
        if (h != null) return null
        val m = YuvSampling.mean(frame, YuvSampling.centerSquare(frame.width, frame.height, CENTER_FRACTION), step = 4)
        if (m.count == 0) return null
        return ColorTempMath.daylightPresetXy(ColorTempMath.yuvToLinear(m.y, m.u, m.v))
    }

    private fun exposureHint(frame: CameraFrame): ColorTempHint? {
        val m = YuvSampling.mean(frame, YuvSampling.centerSquare(frame.width, frame.height, CENTER_FRACTION), step = 8)
        return when {
            m.count == 0 -> null
            m.y < DARK_Y -> ColorTempHint.DARK
            m.y > BRIGHT_Y -> ColorTempHint.BRIGHT
            else -> null
        }
    }

    @Volatile
    private var lastLux: Float? = null

    /**
     * 照度一格：平滑后的照度（和测光表同一组参数 [Smoothing.LUX]），每秒最多刷新 60 次；读数停下来后照样每帧发，
     * 直到走到最后一条读数。色温估计另有自己的发布间隔，不受影响。
     */
    private val lux = (light?.readings ?: emptyFlow())
        .smoothPerFrame(oneEuro<SensorReading>(Smoothing.LUX) { r -> r.x.takeIf { it.isFinite() } })
        .map<SmoothedFrame<OneEuroState>, Float?> { f -> f.state.at(f.nanos).also { lastLux = it } }
        .flowOn(Dispatchers.Default)
        .onStart { emit(lastLux) }

    val state: StateFlow<ColorTempUiState> = combine(estimate, lux, _method, hint, recordHint) { e, l, m, h, r ->
        ColorTempUiState(
            kelvin = e?.first,
            duv = e?.second,
            lux = l,
            luxAvailable = light != null,
            method = m,
            hint = h,
            recordHint = r,
        )
    }.stateInScreen(viewModelScope, ColorTempUiState(luxAvailable = light != null))

    private var hintJob: Job? = null

    /** 录制：这一版还没有，按钮暂时显示「后续版本提供」。 */
    fun onRecord() {
        hintJob?.cancel()
        recordHint.value = true
        hintJob = viewModelScope.launch {
            delay(RECORD_HINT_MILLIS)
            recordHint.value = false
        }
    }

    private companion object {
        /** 约 1 秒的帧。 */
        const val WINDOW = 30
        const val MIN_FRAMES = 5
        const val PUBLISH_INTERVAL_NANOS = 250_000_000L
        const val NO_NEUTRAL_FRAMES = 20
        const val CENTER_FRACTION = 0.6f
        const val DARK_Y = 20.0
        const val BRIGHT_Y = 240.0
        const val RECORD_HINT_MILLIS = 2_000L

        fun median(values: Collection<Double>): Double {
            val sorted = values.sorted()
            val n = sorted.size
            return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
        }
    }
}
