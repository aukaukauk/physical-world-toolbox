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
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreenWhenChanged
import dev.toolbox.core.tr
import dev.toolbox.feature.light.LightMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.math.floor

/** 色温是怎么来的：有后置色温传感器的手机直接读它，没有的从相机估计。 */
enum class CctMethod {
    /** 后置色温传感器（见 [CctSensorViewModel]），不用相机。 */
    SENSOR,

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
 * 色温计的界面状态（纯数据）。
 *
 * @property kelvin 相关色温；还没有结果时为 null。
 * @property lux 照度，和色温同屏显示：用色温传感器时是同一颗传感器量的，用相机时是光线传感器的；没有时为 null。
 * @property method 估计办法；相机还没打开时为 null。
 * @property frontLux 正面光线传感器的照度，只有用色温传感器时才给；[hasFrontLux] 为真时页面把前后两面的照度并排写。
 * @property hint 太暗时不给色温（见 [shownKelvin]）。
 * @property trouble 色温传感器读不到数的原因；能读、或者用的是相机时为 null。
 * @property cameraOpen 相机开着（能开始录制的条件之一）。
 * @property outOfRange 超出量程，只作参考。ViewModel 接着上一次的判断给（带回差，见 [ColorTempMath.outOfRange]）；
 *   不给时只按进入阈值判断。
 * @property offLocus 偏离黑体轨迹，只作参考，只有用相机时才知道。同上（见 [ColorTempMath.offLocus]）。
 */
data class ColorTempUiState(
    val kelvin: Double? = null,
    val lux: Float? = null,
    val frontLux: Float? = null,
    val hasFrontLux: Boolean = false,
    val method: CctMethod? = null,
    val hint: ColorTempHint? = null,
    val trouble: SensorUnavailable? = null,
    val cameraOpen: Boolean = false,
    val outOfRange: Boolean = kelvin != null && ColorTempMath.outOfRange(previous = false, kelvin),
    val offLocus: Boolean = false,
) {
    /** 能开始录制：传感器能读，或者相机开着、这台相机能估计（办法已经选好、不是 UNSUPPORTED）。权限由页面另外看。 */
    val canRecord: Boolean
        get() = when (method) {
            CctMethod.SENSOR -> trouble == null
            CctMethod.AWB_NEUTRAL, CctMethod.DAYLIGHT_PRESET -> cameraOpen
            CctMethod.UNSUPPORTED, null -> false
        }

    /** 页面上写的色温：太暗时读数不可信，不写。 */
    val shownKelvin: Double? get() = kelvin.takeUnless { hint == ColorTempHint.DARK }

    val referenceIndex: Int? get() = shownKelvin?.let(ColorTempMath::referenceIndex)

    /**
     * 和 [other] 看起来一样。平滑后的读数时时刻刻都在变，写出来的字隔一阵才变一次：照度比写出来的字；
     * 色温写到 10 K，分档的界线也都是整数，还要管刻度上的圆点，按 1 K 比，圆点差不到五分之一个像素。
     */
    internal fun looksLike(other: ColorTempUiState): Boolean =
        hasFrontLux == other.hasFrontLux && method == other.method && hint == other.hint && trouble == other.trouble &&
            cameraOpen == other.cameraOpen && outOfRange == other.outOfRange && offLocus == other.offLocus &&
            kelvin?.let { floor(it) } == other.kelvin?.let { floor(it) } &&
            lux?.let(LightMath::formatLux) == other.lux?.let(LightMath::formatLux) &&
            frontLux?.let(LightMath::formatLux) == other.frontLux?.let(LightMath::formatLux)
}

/** 发布出去的一次估计，连同两个「只作参考」的判断（带回差，接着上一次发布的判断算）。 */
private data class PublishedCct(val kelvin: Double, val duv: Double, val outOfRange: Boolean, val offLocus: Boolean)

/**
 * 用摄像头的色温计，给没有后置色温传感器的手机。逐帧在分析线程上估计一次光源色度，取最近约 1 秒的中位数（按 mired），每秒更新 4 次。
 * 办法见 [ColorTempMath]：首选自动白平衡 + DNG 标定矩阵；相机没有标定矩阵时改用日光预设。
 */
class ColorTempViewModel(
    sources: DataSources,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel() {

    private val light = sources.sensor(DataSourceId.LIGHT)

    /** 办法、代数和最近约 1 秒的窗口（见 [CctTracker]）。 */
    private val tracker = CctTracker()

    /** 估计办法；页面按它决定白平衡设置（日光预设时固定白平衡）。 */
    val method: StateFlow<CctMethod?> = tracker.method

    private val estimate = MutableStateFlow<PublishedCct?>(null)
    private val hint = MutableStateFlow<ColorTempHint?>(null)
    private val cameraOpen = MutableStateFlow(false)

    /**
     * 录制：每发布一次估计（约每 0.25 秒）记一行，见 [ColorTempRecording]。时间戳用录制器自己的单调时钟
     * （`System.nanoTime`，在发布的那一刻取）：相机帧的 `SENSOR_TIMESTAMP` 的时基随机型而定
     * （`SENSOR_INFO_TIMESTAMP_SOURCE` 为 UNKNOWN 时不是 `elapsedRealtimeNanos`），而发布的值本来就是约 1 秒窗口的中位数，
     * 几十毫秒的分析延迟无关紧要。离开页面（[onCleared]、页面的 `StopRecordingWhenHidden`）停止并保存；
     * 相机中途出错、被别的应用占用时停止并写明「数据源中断」（[onCamera]）。
     */
    val recorder = Recorder(store = records, scope = viewModelScope, finishScope = appScope)

    // 只在分析线程上用（录制器会复制）
    private val row = DoubleArray(ColorTempRecording.COLUMNS.size)

    @Volatile
    private var calibration: ColorCalibration? = null

    /**
     * 相机状态变了（页面调用，每次变化都要调，包括退后台时的 Idle）。离开 Open、重新进入 Open 时都清空读数：
     * 回到前台、重新打开相机时不先显示旧场景的色温。打开后按这台相机的能力选办法。
     */
    fun onCamera(status: CameraStatus) {
        cameraOpen.value = status is CameraStatus.Open
        if (status !is CameraStatus.Open) {
            val wasOpen = tracker.cameraLeft()
            if (wasOpen) clearReadings()
            // 相机出错、被占用，或者开着的相机断开后重新排队打开：再录下去只是空白，停止并保存已经录下的。
            // 变成 Idle（退后台、离开页面）不在这里停：那由 StopRecordingWhenHidden / onCleared 以「离开页面」停
            if (status is CameraStatus.Failed || (wasOpen && status is CameraStatus.Opening)) {
                recorder.stop(StopCause.SOURCE_LOST)
            }
            return
        }
        val info = status.info
        calibration = info.colorCalibration
        tracker.cameraOpened(
            cameraId = info.cameraId,
            hasCalibration = info.colorCalibration != null,
            daylightSupported = CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT in info.awbModes,
        )
        clearReadings()
    }

    private fun clearReadings() {
        estimate.value = null
        hint.value = null
    }

    val analyzer = FrameAnalyzer { frame -> analyze(frame) }

    private fun analyze(frame: CameraFrame) {
        val gen = tracker.beginFrame()
        val xy = when (tracker.method.value) {
            CctMethod.AWB_NEUTRAL -> awbNeutral(frame, gen)
            CctMethod.DAYLIGHT_PRESET -> daylightPreset(frame)
            CctMethod.SENSOR, CctMethod.UNSUPPORTED, null -> null
        } ?: return
        val cct = ColorTempMath.cct(xy[0], xy[1])
        val published = tracker.add(cct.kelvin, cct.duv, frame.timestampNanos) ?: return
        // 算的时候相机关过（代数变了）：这一份是旧场景的，不发、不录
        if (tracker.generation != gen) return
        val previous = estimate.value
        estimate.value = PublishedCct(
            kelvin = published.first,
            duv = published.second,
            outOfRange = ColorTempMath.outOfRange(previous?.outOfRange == true, published.first),
            offLocus = ColorTempMath.offLocus(previous?.offLocus == true, published.second),
        )
        if (recorder.isRecording) {
            ColorTempRecording.fill(row, published.first, published.second, lastLux, tracker.method.value)
            recorder.append(row)
        }
    }

    /** 首选：白平衡估计的光源颜色（中性点，或增益的倒数）经标定矩阵换回 xy。 */
    private fun awbNeutral(frame: CameraFrame, gen: Int): DoubleArray? {
        val cal = calibration ?: return null
        val md = frame.metadata
        val neutral = md?.neutralColorPoint?.toDoubleArray() ?: md?.colorGains?.let(ColorTempMath::neutralFromGains)
        if (neutral == null) {
            // 这台相机不报告白平衡结果：改用日光预设，并记住这台相机，之后重新打开不再改回
            if (tracker.neutralMissing(gen) != null) clearReadings()
            return null
        }
        tracker.neutralSeen()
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

    /** 太暗 / 太亮，接着上一次发布的提示判断（带回差，见 [ColorTempMath.exposureHint]）。 */
    private fun exposureHint(frame: CameraFrame): ColorTempHint? {
        val m = YuvSampling.mean(frame, YuvSampling.centerSquare(frame.width, frame.height, CENTER_FRACTION), step = 8)
        if (m.count == 0) return null
        return ColorTempMath.exposureHint(hint.value, m.y)
    }

    @Volatile
    private var lastLux: Float? = null

    /**
     * 照度一格：平滑后的照度（和照度计同一组参数 [Smoothing.LUX]），每秒最多刷新 60 次；读数停下来后照样每帧发，
     * 直到走到最后一条读数。色温估计另有自己的发布间隔，不受影响。[lastLux] 录制要用，每一步都记下来，不管页面上的字变没变。
     */
    private val lux = (light?.readings ?: emptyFlow())
        .smoothPerFrame(oneEuro<SensorReading>(Smoothing.LUX) { r -> r.x.takeIf { it.isFinite() } })
        .map<SmoothedFrame<OneEuroState>, Float?> { f -> f.state.at(f.nanos).also { lastLux = it } }
        .onStart { emit(lastLux) }

    val state: StateFlow<ColorTempUiState> = combine(estimate, lux, method, hint, cameraOpen) { e, l, m, h, open ->
        ColorTempUiState(
            kelvin = e?.kelvin,
            lux = l,
            method = m,
            hint = h,
            cameraOpen = open,
            outOfRange = e?.outOfRange == true,
            offLocus = e?.offLocus == true,
        )
    }
        .distinctUntilChanged(ColorTempUiState::looksLike)
        .stateInScreenWhenChanged(viewModelScope, ColorTempUiState())

    /**
     * 录制按钮：没在录就开始（相机开着、能估计时），在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。
     */
    fun toggleRecording(toolName: String) {
        recorder.toggle {
            if (cameraOpen.value && tracker.method.value.let { it == CctMethod.AWB_NEUTRAL || it == CctMethod.DAYLIGHT_PRESET }) {
                recorder.start(ToolId.COLOR_TEMPERATURE, toolName, ColorTempRecording.COLUMNS)
            }
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override fun onCleared() {
        recorder.close()
    }

    private companion object {
        const val CENTER_FRACTION = 0.6f
    }
}

/**
 * 色温计录什么：每发布一次估计（约每 0.25 秒，窗口约 1 秒的中位数）一行。
 *
 * 两种估计办法的可信程度不一样，录制中办法也可能变（相机不报白平衡结果时从「白平衡中性点」退到「日光预设」），
 * 所以每一行都记下这一行是哪种办法得到的（[METHOD_AWB_NEUTRAL] / [METHOD_DAYLIGHT_PRESET]，编码表写在列名里），
 * 办法变了也接着录：看这一列就分得出来。
 */
internal object ColorTempRecording {
    const val METHOD_AWB_NEUTRAL = 1.0
    const val METHOD_DAYLIGHT_PRESET = 2.0

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("cct", tr("相关色温（摄像头估计，约 1 秒中位数）", "Correlated color temperature (camera estimate, median over about 1 s)"), "K"),
        RecordColumn("duv", tr("Duv（离黑体轨迹的距离，正为偏绿）", "Duv (distance from the Planckian locus, positive is greenish)"), null),
        RecordColumn("lux", tr("照度（光线传感器，同页面显示）", "Illuminance (light sensor, as shown on the page)"), "lx"),
        RecordColumn("method", tr("估计办法（1 = 白平衡中性点 + 色彩标定，2 = 日光白平衡下的画面平均色）", "Method (1 = white balance neutral point + color calibration, 2 = mean image color under daylight white balance)"), null),
    )

    /** 办法 → 编码；没有办法或不支持时 NaN（这时本来不会有估计）。 */
    fun methodCode(method: CctMethod?): Double = when (method) {
        CctMethod.AWB_NEUTRAL -> METHOD_AWB_NEUTRAL
        CctMethod.DAYLIGHT_PRESET -> METHOD_DAYLIGHT_PRESET
        CctMethod.SENSOR, CctMethod.UNSUPPORTED, null -> Double.NaN
    }

    /** 把一次估计填进 [row]（按 [COLUMNS] 的顺序）。没有照度读数（没有传感器、还没读到）时那一格是 NaN。 */
    fun fill(row: DoubleArray, kelvin: Double, duv: Double, lux: Float?, method: CctMethod?) {
        row[0] = kelvin.takeIf { it.isFinite() } ?: Double.NaN
        row[1] = duv.takeIf { it.isFinite() } ?: Double.NaN
        row[2] = lux?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN
        row[3] = methodCode(method)
    }
}
