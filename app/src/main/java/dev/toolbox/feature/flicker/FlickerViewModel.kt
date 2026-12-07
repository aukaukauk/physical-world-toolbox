package dev.toolbox.feature.flicker

import android.hardware.camera2.CameraMetadata
import androidx.lifecycle.ViewModel
import dev.toolbox.core.camera.CameraDeviceInfo
import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraSettings
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.ExposureSetting
import dev.toolbox.core.camera.FrameAnalyzer
import dev.toolbox.core.camera.LinearToneMap
import dev.toolbox.core.camera.YuvSampling
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * 频闪检测的界面状态（纯数据）。
 *
 * @property running 正在分析画面。页面打开、相机就绪后自动开始。
 * @property frozen 用户点了「冻结读数」：停止分析、读数停在冻结时的结果。冻结期间回到页面也不会自动开始，再点一次才继续。
 * @property verdict 最近一次（稳定的）判断；暂停后保留。
 * @property readoutNanos 卷帘读出时间（第一行到最后一行开始曝光的时间）。
 * @property readoutEstimated 相机不报告读出时间，按帧时长估计的（频率误差会大很多）。
 * @property manualUnsupported 这颗摄像头不能手动设曝光时间：自动曝光会把闪烁抹平，测不了。
 */
data class FlickerUiState(
    val running: Boolean = false,
    val frozen: Boolean = false,
    val lens: CameraLens = CameraLens.BACK,
    val verdict: FlickerVerdict? = null,
    val exposureNanos: Long? = null,
    val iso: Int? = null,
    val readoutNanos: Long? = null,
    val readoutEstimated: Boolean = false,
    val manualUnsupported: Boolean = false,
) {
    val result: FlickerResult? get() = (verdict as? FlickerVerdict.Detected)?.result

    /** 在检测，但还没有结果。 */
    val collecting: Boolean get() = running && verdict == null

    /** 当前曝光下能测到的最高频率；光线不足、曝光被加长以后会变低。 */
    val upperLimitHz: Double?
        get() = exposureNanos?.let { FlickerMath.upperLimitHz(it * 1e-9) }
}

/**
 * 频闪检测。相机就绪后自动开始，用户可以冻结读数（和取色仪的「冻结取色」一样）。相机手动曝光（约 1/4000 s）、帧时长 37.3 ms；分析线程上每帧算每行的平均线性亮度，
 * 检测中每 0.5 秒用最近 12 帧分析一次（[FlickerMath]），连续两次结论一致才更新界面。
 * 画面亮度由 [FlickerExposureLimits] 自动调。
 */
class FlickerViewModel : ViewModel() {

    private val _state = MutableStateFlow(FlickerUiState())
    val state: StateFlow<FlickerUiState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(CameraSettings())

    /** 页面交给相机会话的参数（手动曝光、线性色调）。 */
    val settings: StateFlow<CameraSettings> = _settings.asStateFlow()

    @Volatile
    private var info: CameraDeviceInfo? = null

    @Volatile
    private var limits: FlickerExposureLimits? = null

    /** 现在请求的曝光（主线程设起点，之后只在分析线程上调整）。 */
    @Volatile
    private var exposure: FlickerExposure? = null

    @Volatile
    private var running = false

    /** 用户冻结了读数（只在主线程上读写）。 */
    private var userFrozen = false

    /** 开始、换镜头时加一；分析线程看到后清空累积的帧。 */
    @Volatile
    private var generation = 0

    private class Profile(
        val rows: FloatArray,
        val rowTimeNanos: Double,
        val exposureNanos: Long?,
        val level: Double,
        val readoutNanos: Long,
        val estimated: Boolean,
    )

    // ── 只在分析线程上用 ──
    private var seenGeneration = -1
    private val profiles = ArrayDeque<Profile>()
    private var lastAnalysis = Long.MIN_VALUE
    private var lastAdjust = Long.MIN_VALUE
    private var previous: FlickerVerdict? = null

    /** 相机状态变了（页面调用）：打开后按这颗摄像头的能力定曝光。 */
    fun onCamera(status: CameraStatus) {
        if (status !is CameraStatus.Open) return
        val i = status.info
        // 换镜头的途中可能还收到旧镜头的状态
        if (i.lens != _state.value.lens || info == i) return
        val l = if (i.manualSensor) FlickerExposureLimits.of(i.exposureTimeRangeNanos, i.sensitivityRange, i.maxAnalogSensitivity) else null
        info = i
        limits = l
        if (l == null) {
            exposure = null
            running = false
            _settings.value = CameraSettings()
            _state.update { it.copy(running = false, manualUnsupported = true, exposureNanos = null, iso = null) }
            return
        }
        val start = l.start
        exposure = start
        apply(start)
        _state.update { it.copy(manualUnsupported = false, exposureNanos = start.exposureNanos, iso = start.iso) }
        resume()
    }

    private fun apply(e: FlickerExposure) {
        val i = info ?: return
        _settings.value = CameraSettings(
            exposure = ExposureSetting.Manual(e.exposureNanos, e.iso, FRAME_DURATION_NANOS),
            linearToneMap = i.linearToneMap != LinearToneMap.UNSUPPORTED,
        )
    }

    /** 冻结 / 继续（底部按钮）。冻结后保留结果，继续时重新开始检测。 */
    fun toggleFreeze() {
        if (userFrozen) {
            userFrozen = false
            _state.update { it.copy(frozen = false) }
            resume()
        } else {
            userFrozen = true
            stop()
            _state.update { it.copy(frozen = true) }
        }
    }

    /** 相机就绪、用户没冻结时开始检测（相机打开后、回到页面时调用）；已经在测就不动。 */
    fun resume() {
        if (running || userFrozen || limits == null) return
        generation++
        running = true
        _state.update { it.copy(running = true, verdict = null) }
    }

    /** 停止分析（退到后台、离开页面时调用）；不算用户冻结，回来后会自动继续。 */
    fun stop() {
        if (!running) return
        running = false
        _state.update { it.copy(running = false) }
    }

    /** 前后镜头切换：清空结果，相机按新镜头重新打开，打开后自动开始。 */
    fun switchLens() {
        running = false
        userFrozen = false
        generation++
        info = null
        limits = null
        exposure = null
        _settings.value = CameraSettings()
        _state.update {
            FlickerUiState(lens = if (it.lens == CameraLens.BACK) CameraLens.FRONT else CameraLens.BACK)
        }
    }

    val analyzer = FrameAnalyzer { frame -> analyze(frame) }

    private fun analyze(frame: CameraFrame) {
        val l = limits ?: return
        val requested = exposure ?: return
        val gen = generation
        if (seenGeneration != gen) {
            seenGeneration = gen
            profiles.clear()
            previous = null
            lastAnalysis = Long.MIN_VALUE
        }
        val md = frame.metadata
        // 线性色调曲线生效时 Y 本身就是线性亮度；否则按 sRGB 曲线反算（近似）
        val linear = md?.toneMapMode == CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE ||
            md?.toneMapMode == CameraMetadata.TONEMAP_MODE_GAMMA_VALUE
        val w = frame.width
        // 中间一半的列：避开画面两边的暗角和杂物
        val rows = YuvSampling.rowMeans(
            frame.y,
            colFrom = w / 4,
            colTo = w * 3 / 4,
            colStep = 2,
            lut = if (linear) YuvSampling.IDENTITY else YuvSampling.SRGB_TO_LINEAR,
        )
        val level = rows.average()
        val now = frame.timestampNanos
        // 新的曝光参数还没生效的帧不拿来调整（相机有几帧的延迟）；设备把参数取整得太多、一直对不上时，等够时间也调
        val settled = md == null || (close(md.exposureTimeNanos, requested.exposureNanos) && close(md.sensitivity?.toLong(), requested.iso.toLong()))
        val since = if (lastAdjust == Long.MIN_VALUE) Long.MAX_VALUE else now - lastAdjust
        if ((settled && since >= ADJUST_INTERVAL_NANOS) || since >= SETTLE_TIMEOUT_NANOS) {
            lastAdjust = now
            val next = l.adjust(level, requested)
            if (next != null && generation == gen) {
                exposure = next
                apply(next)
                _state.update { it.copy(exposureNanos = next.exposureNanos, iso = next.iso) }
            }
        }
        if (!running) return

        val (readout, estimated) = RollingShutter.readout(md?.rollingShutterSkewNanos, md?.frameDurationNanos) ?: return
        val rowTime = RollingShutter.rowTimeNanos(readout, frame.height, md?.cropRegion?.height, info?.activeArrayHeight ?: 0)
        profiles.addLast(Profile(rows, rowTime, md?.exposureTimeNanos, level, readout, estimated))
        while (profiles.size > WINDOW) profiles.removeFirst()
        if (lastAnalysis != Long.MIN_VALUE && now - lastAnalysis < ANALYZE_INTERVAL_NANOS) return

        // 只用和最新一帧条件相同（行数、行时间、曝光时间）的帧
        val latest = profiles.last()
        val usable = profiles.filter {
            it.rows.size == latest.rows.size &&
                abs(it.rowTimeNanos - latest.rowTimeNanos) <= 0.02 * latest.rowTimeNanos &&
                close(it.exposureNanos, latest.exposureNanos ?: 0)
        }
        if (usable.size < FlickerMath.MIN_FRAMES + 2) return
        lastAnalysis = now
        val tooDark = l.maxed(requested) && usable.map { it.level }.average() < DARK_LEVEL
        val result = if (tooDark) null else FlickerMath.analyze(usable.map { it.rows }, latest.rowTimeNanos, latest.exposureNanos?.toDouble())
        val verdict = FlickerMath.verdict(result, tooDark)
        val stable = stable(previous, verdict)
        previous = verdict
        if (!running || generation != gen) return
        _state.update {
            if (!it.running) {
                it
            } else {
                it.copy(
                    verdict = stable ?: it.verdict,
                    readoutNanos = latest.readoutNanos,
                    readoutEstimated = latest.estimated,
                    exposureNanos = latest.exposureNanos ?: requested.exposureNanos,
                    iso = md?.sensitivity ?: requested.iso,
                )
            }
        }
    }

    /** 连续两次同一种结论（检测到的话频率也要一致）才算数；否则返回 null，界面保持原样。 */
    private fun stable(before: FlickerVerdict?, now: FlickerVerdict): FlickerVerdict? = when {
        before == null -> null
        now is FlickerVerdict.Detected && before is FlickerVerdict.Detected ->
            if (FlickerMath.agrees(before.result, now.result)) now else null
        now::class == before::class -> now
        else -> null
    }

    /** 相差不到 5%（设备会把曝光时间、ISO 取整到它支持的值）；不知道实际值时算作一致。 */
    private fun close(actual: Long?, expected: Long): Boolean =
        actual == null || expected <= 0 || abs(actual - expected) <= 0.05 * expected

    private companion object {
        /** 帧时长 37.3 ms：100/120 Hz 及其谐波、常见 PWM 频率在相邻两帧之间都会错开，条纹会动。 */
        const val FRAME_DURATION_NANOS = 37_300_000L
        const val WINDOW = 12
        const val ANALYZE_INTERVAL_NANOS = 500_000_000L
        const val ADJUST_INTERVAL_NANOS = 300_000_000L
        const val SETTLE_TIMEOUT_NANOS = 1_500_000_000L

        /** 曝光已经调到头、线性亮度还不到 2%：噪声太大，不下结论。 */
        const val DARK_LEVEL = 0.02
    }
}
