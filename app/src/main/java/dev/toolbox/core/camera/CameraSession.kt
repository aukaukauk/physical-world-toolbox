package dev.toolbox.core.camera

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.TonemapCurve
import android.os.Build
import android.util.Log
import android.util.Rational
import android.util.Size
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfoUnavailableException
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.TorchState
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.Observer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 一个页面的相机会话：CameraX 的预览 + 逐帧分析，外加 Camera2 互操作（手动曝光、白平衡、色调曲线、每帧拍摄参数）。
 *
 * 用 [rememberCameraSession] 在页面里拿到它，不要自己 new。约定（和数据源一样）：
 * - **只在 app 在前台、页面的打开转场走完了、并且页面说可以（拿到相机权限）时打开**；退后台立即解绑释放，
 *   离开页面（返回、被别的页盖住）时等离开的转场走完、页面离开组合再解绑：转场中间不做绑定、解绑这类主线程重活。
 *   离开途中（[setQuiet]）预览照常出帧（被占位盖住），但不再分析、不再发拍摄参数，页面不会因此重组。
 *   页面不在了、app 在后台时，`adb shell dumpsys media.camera` 里看不到本 app 的客户端。
 * - 分析在专用的后台线程上，`STRATEGY_KEEP_ONLY_LATEST`，处理慢了丢中间帧，不阻塞预览。
 * - 打不开（没有这个摄像头、被占用、被系统禁用、出错）时 [status] 是 [CameraStatus.Failed]，不抛异常；
 *   页面显示原因和「重试」（[retry]）。被占用的情况，相机空出来后 CameraX 会自己打开，状态回到 [CameraStatus.Open]。
 * - 参数用 [applySettings] 声明式地给（曝光、白平衡、缩放、补光），打开后、重新打开后自动应用。
 *
 * 所有方法在主线程调用。日志标签 `CameraSession` 打印每次打开、释放和出错。
 */
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
class CameraSession internal constructor(private val context: Context) {

    private val mainExecutor = ContextCompat.getMainExecutor(context)

    private val _status = MutableStateFlow<CameraStatus>(CameraStatus.Idle)

    /** 打开中 / 已打开（带设备能力）/ 出错 / 没开。 */
    val status: StateFlow<CameraStatus> = _status.asStateFlow()

    private val _zoom = MutableStateFlow<ZoomInfo?>(null)

    /** 当前缩放倍率和范围；没打开时为 null。 */
    val zoom: StateFlow<ZoomInfo?> = _zoom.asStateFlow()

    private val _torchOn = MutableStateFlow(false)

    /** CameraX 报告的补光灯状态（[CameraSettings.torch]）。 */
    val torchOn: StateFlow<Boolean> = _torchOn.asStateFlow()

    private val _metadata = MutableStateFlow<FrameMetadata?>(null)

    /** 最近一帧的拍摄参数（每帧都更新，约 30 次 / 秒；界面要自己节流）。 */
    val metadata: StateFlow<FrameMetadata?> = _metadata.asStateFlow()

    private var config = CameraConfig()

    @Volatile
    private var analyzer: FrameAnalyzer? = null
    private var settings = CameraSettings()
    private var enabled = false
    private var hostStarted = false
    private var pageSettled = false
    private var released = false

    /** 页面正在离开：不再分析、不再发拍摄参数，也不再新打开；已经打开的保持到 [release]。分析线程会读。 */
    @Volatile
    private var quiet = false

    /** 出错后不自动重开（避免一直重试），直到 [retry]、页面重新可见或换了配置。 */
    private var blocked = false

    private var provider: ProcessCameraProvider? = null
    private var providerLoading = false
    private var bound: Bound? = null
    private var previewView: PreviewView? = null

    private val results = MetadataRing(RESULT_HISTORY)

    private class Bound(
        val camera: Camera,
        val sessionConfig: SessionConfig,
        val preview: Preview?,
        val analysis: ImageAnalysis?,
        val lifecycle: SessionLifecycle,
        val executor: ExecutorService?,
        val info: CameraDeviceInfo,
    ) {
        var stateObserver: Observer<CameraState>? = null
        var zoomObserver: Observer<ZoomState>? = null
        var torchObserver: Observer<Int>? = null
        var applied: CameraSettings? = null
        var appliedZoom: Float? = null
    }

    // ── 页面调用（经 rememberCameraSession） ──

    /** app（Activity）至少 STARTED，即在前台、可见。 */
    internal fun setHostStarted(started: Boolean) {
        if (started != hostStarted) Log.d(TAG, "host started=$started")
        if (started && !hostStarted) blocked = false
        hostStarted = started
        reconcile()
    }

    /** 页面的打开转场走完了（[dev.toolbox.ui.theme.rememberPageSettled]）。之前不绑定相机。 */
    internal fun setPageSettled(settled: Boolean) {
        if (settled == pageSettled) return
        Log.d(TAG, "page settled=$settled")
        pageSettled = settled
        reconcile()
    }

    /** 页面正在离开（[dev.toolbox.ui.theme.rememberPageLeaving]）。离开被打断、页面又回来时设回 false。 */
    internal fun setQuiet(value: Boolean) {
        if (value == quiet) return
        Log.d(TAG, "page leaving=$value")
        quiet = value
        if (value) {
            results.clear()
        } else {
            reconcile()
        }
    }

    internal fun update(config: CameraConfig, analyzer: FrameAnalyzer?, enabled: Boolean) {
        this.analyzer = analyzer
        if (config != this.config) {
            this.config = config
            blocked = false
            close()
        }
        if (enabled != this.enabled) Log.d(TAG, "enabled=$enabled")
        this.enabled = enabled
        reconcile()
    }

    /** 声明想要的参数。和上次一样时什么都不做。 */
    fun applySettings(settings: CameraSettings) {
        if (settings == this.settings) return
        this.settings = settings
        bound?.let(::applyTo)
    }

    /** 出错后重来：解绑、重新绑定。 */
    fun retry() {
        Log.i(TAG, "retry")
        blocked = false
        close()
        reconcile()
    }

    /** 当前预览画面的截图（冻结画面这类用途）；没有预览时为 null。主线程调用。 */
    fun snapshot(): android.graphics.Bitmap? = if (bound != null) previewView?.bitmap else null

    internal fun attachPreview(view: PreviewView) {
        if (previewView === view) return
        previewView = view
        bound?.preview?.surfaceProvider = view.surfaceProvider
    }

    internal fun detachPreview(view: PreviewView) {
        if (previewView !== view) return
        previewView = null
        bound?.preview?.surfaceProvider = null
    }

    /** 页面离开：解绑并且之后不再打开。 */
    internal fun release() {
        released = true
        close()
    }

    // ── 打开 / 关闭 ──

    private fun shouldRun() = hostStarted && enabled && pageSettled && !released && !blocked

    private fun reconcile() {
        if (shouldRun()) {
            // 离开途中不新打开（绑定是主线程重活）；已经开着的留到页面离开组合再关
            if (bound == null && !quiet) open()
        } else {
            close()
            if (!blocked) _status.value = CameraStatus.Idle
        }
    }

    private fun open() {
        if (cameraDisabledByPolicy()) {
            fail(CameraFailure.DISABLED, "被设备管理策略禁用")
            return
        }
        _status.value = CameraStatus.Opening
        val p = provider
        if (p == null) {
            if (providerLoading) return
            val future = ProcessCameraProvider.getInstance(context)
            // 一般已经预热好了（CameraWarmup，启动后在后台线程初始化）：直接绑定，不再绕一圈主线程消息
            if (future.isDone) {
                val ready = runCatching { future.get() }.getOrNull()
                if (ready != null) {
                    provider = ready
                    bind(ready)
                    return
                }
            }
            providerLoading = true
            future.addListener({
                providerLoading = false
                try {
                    provider = future.get()
                } catch (e: Exception) {
                    Log.w(TAG, "CameraX 初始化失败", e)
                    if (!released) fail(if (noCameraAtAll()) CameraFailure.NO_CAMERA else CameraFailure.ERROR, "初始化失败")
                    return@addListener
                }
                reconcile()
            }, mainExecutor)
            return
        }
        bind(p)
    }

    private fun bind(provider: ProcessCameraProvider) {
        val config = this.config
        val selector = when (config.lens) {
            CameraLens.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
            CameraLens.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        val has = try {
            provider.hasCamera(selector)
        } catch (e: CameraInfoUnavailableException) {
            Log.w(TAG, "查不到摄像头", e)
            false
        }
        if (!has) {
            fail(CameraFailure.NO_CAMERA, "没有 ${config.lens} 摄像头")
            return
        }
        CameraArbiter.sessionOpening(this)

        val fourByThree = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val analysisSize = config.analysis
        val preview = if (config.preview) {
            Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(fourByThree).build())
                .build()
        } else {
            null
        }
        val executor = analysisSize?.let {
            Executors.newSingleThreadExecutor { r -> Thread(r, "camera-analysis").apply { isDaemon = true } }
        }
        val analysis = analysisSize?.let { size ->
            val selectorForAnalysis = ResolutionSelector.Builder()
                .setAspectRatioStrategy(fourByThree)
                .setResolutionStrategy(
                    ResolutionStrategy(Size(size.width, size.height), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                )
                .build()
            ImageAnalysis.Builder()
                .setResolutionSelector(selectorForAnalysis)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
                .also { it.setAnalyzer(executor!!, ::analyze) }
        }
        // 每帧的拍摄结果（曝光时间、卷帘读出时间、白平衡增益……）挂在整个会话的重复请求上
        val sessionConfig = SessionConfig.Builder(listOfNotNull(preview, analysis))
            .camera2Interop { repeatingCaptureCallback = captureCallback }
            .build()
        val lifecycle = SessionLifecycle()
        val begin = System.nanoTime()
        val camera = try {
            provider.bindToLifecycle(lifecycle, selector, sessionConfig)
        } catch (e: IllegalArgumentException) {
            cleanupFailedBind(lifecycle, executor)
            fail(CameraFailure.NO_CAMERA, "绑定失败：${e.message}")
            return
        } catch (e: IllegalStateException) {
            cleanupFailedBind(lifecycle, executor)
            fail(CameraFailure.ERROR, "绑定失败：${e.message}")
            return
        } catch (e: UnsupportedOperationException) {
            cleanupFailedBind(lifecycle, executor)
            fail(CameraFailure.ERROR, "绑定失败：${e.message}")
            return
        }
        val info = buildInfo(camera, config.lens)
        val b = Bound(camera, sessionConfig, preview, analysis, lifecycle, executor, info)
        bound = b
        Log.i(TAG, "open $info analysis=${analysis?.resolutionInfo?.resolution} bind=${(System.nanoTime() - begin) / 1_000_000} ms")

        previewView?.let { preview?.surfaceProvider = it.surfaceProvider }
        val cameraInfo = camera.cameraInfo
        b.stateObserver = Observer<CameraState> { state -> onCameraState(b, state) }.also {
            cameraInfo.cameraState.observeForever(it)
        }
        b.zoomObserver = Observer<ZoomState> { z ->
            if (bound !== b) return@Observer
            _zoom.value = ZoomInfo(z.zoomRatio, z.minZoomRatio, z.maxZoomRatio)
            // 范围拿到之后再按设置夹一次
            applyZoom(b)
        }.also { cameraInfo.zoomState.observeForever(it) }
        b.torchObserver = Observer<Int> { t ->
            if (bound === b) _torchOn.value = t == TorchState.ON
        }.also { cameraInfo.torchState.observeForever(it) }
        applyTo(b)
    }

    private fun cleanupFailedBind(lifecycle: SessionLifecycle, executor: ExecutorService?) {
        lifecycle.destroy()
        executor?.shutdown()
        CameraArbiter.sessionClosed(this)
    }

    private fun onCameraState(b: Bound, state: CameraState) {
        if (bound !== b) return
        val mapped = mapCameraState(state.type.toKind(), state.error?.code)
        if (state.error != null) Log.w(TAG, "相机状态 ${state.type} 错误码 ${state.error?.code}")
        if (mapped == MappedCameraState.Open && _status.value !is CameraStatus.Open) {
            // 每次（重新）打开后把参数整组再设一遍：打开前设的可能没生效，被别的 app 抢走再回来时也要恢复
            b.applied = null
            b.appliedZoom = null
            applyTo(b)
        }
        _status.value = when (mapped) {
            MappedCameraState.Open -> CameraStatus.Open(b.info)
            MappedCameraState.Opening, MappedCameraState.Closed -> CameraStatus.Opening
            is MappedCameraState.Failed -> CameraStatus.Failed(mapped.reason)
        }
    }

    private fun close() {
        val b = bound ?: return
        bound = null
        val begin = System.nanoTime()
        val cameraInfo = b.camera.cameraInfo
        b.stateObserver?.let { cameraInfo.cameraState.removeObserver(it) }
        b.zoomObserver?.let { cameraInfo.zoomState.removeObserver(it) }
        b.torchObserver?.let { cameraInfo.torchState.removeObserver(it) }
        b.analysis?.clearAnalyzer()
        b.preview?.surfaceProvider = null
        try {
            provider?.unbind(b.sessionConfig)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "解绑出错", e)
        }
        b.lifecycle.destroy()
        b.executor?.shutdown()
        results.clear()
        _metadata.value = null
        _zoom.value = null
        _torchOn.value = false
        CameraArbiter.sessionClosed(this)
        Log.i(TAG, "release ${b.info.cameraId} unbind=${(System.nanoTime() - begin) / 1_000_000} ms")
    }

    private fun fail(reason: CameraFailure, why: String) {
        Log.w(TAG, "打不开：$reason（$why）")
        blocked = true
        close()
        _status.value = CameraStatus.Failed(reason)
    }

    private fun cameraDisabledByPolicy(): Boolean =
        runCatching { context.getSystemService(DevicePolicyManager::class.java)?.getCameraDisabled(null) == true }
            .getOrDefault(false)

    private fun noCameraAtAll(): Boolean =
        runCatching { context.getSystemService(CameraManager::class.java)?.cameraIdList?.isEmpty() != false }
            .getOrDefault(false)

    // ── 参数 ──

    private fun applyTo(b: Bound) {
        val s = settings
        val last = b.applied
        b.applied = s
        applyZoom(b)
        val control = b.camera.cameraControl
        if (b.info.hasFlash && (last == null || last.torch != s.torch)) control.enableTorch(s.torch)
        if (last != null && last.exposure == s.exposure && last.awb == s.awb && last.linearToneMap == s.linearToneMap) return

        Log.i(TAG, "参数 exposure=${s.exposure} awb=${s.awb} linear=${s.linearToneMap}")
        val info = b.info
        // 每次整组重设：先清掉上一组，回到自动时就什么都不留
        val future = control.applyCamera2InteropAsync {
            clearAllCaptureRequestOptions()
            when (val e = s.exposure) {
                ExposureSetting.Auto -> Unit
                is ExposureSetting.Manual -> {
                    setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                    setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, e.exposureNanos)
                    setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, e.iso)
                    e.frameDurationNanos?.let { setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, it) }
                }
            }
            when (s.awb) {
                AwbSetting.AUTO -> Unit
                AwbSetting.LOCKED -> setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                AwbSetting.DAYLIGHT -> if (CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT in info.awbModes) {
                    setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT)
                }
            }
            if (s.linearToneMap) {
                when (info.linearToneMap) {
                    LinearToneMap.CONTRAST_CURVE -> {
                        val line = floatArrayOf(0f, 0f, 1f, 1f)
                        setCaptureRequestOption(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
                        setCaptureRequestOption(CaptureRequest.TONEMAP_CURVE, TonemapCurve(line, line, line))
                    }
                    LinearToneMap.GAMMA_VALUE -> {
                        setCaptureRequestOption(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
                        setCaptureRequestOption(CaptureRequest.TONEMAP_GAMMA, 1f)
                    }
                    LinearToneMap.UNSUPPORTED -> Unit
                }
            }
        }
        future.addListener({
            try {
                future.get()
            } catch (e: Exception) {
                // 被下一组参数顶掉、相机关闭途中被取消，都是正常的；其他失败记下来
                val cause = (e as? ExecutionException)?.cause ?: e
                val superseded = cause is CameraControl.OperationCanceledException || e is CancellationException
                if (bound === b && !superseded) Log.w(TAG, "参数没生效", e)
            }
        }, mainExecutor)
    }

    private fun applyZoom(b: Bound) {
        val z = _zoom.value ?: return
        val target = settings.zoomRatio.coerceIn(z.min, z.max)
        if (b.appliedZoom == target) return
        b.appliedZoom = target
        b.camera.cameraControl.setZoomRatio(target)
    }

    // ── 每帧 ──

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (quiet) return
            val md = result.toMetadata() ?: return
            results.put(md)
            _metadata.value = md
        }
    }

    private fun analyze(image: ImageProxy) {
        try {
            val a = analyzer ?: return
            if (quiet) return
            if (image.format != ImageFormat.YUV_420_888 || image.planes.size < 3) return
            val p = image.planes
            val w = image.width
            val h = image.height
            val cw = (w + 1) / 2
            val ch = (h + 1) / 2
            val ts = image.imageInfo.timestamp
            val exact = results.find(ts)
            val frame = CameraFrame(
                width = w,
                height = h,
                y = PlaneView(p[0].buffer, p[0].rowStride, p[0].pixelStride, w, h),
                u = PlaneView(p[1].buffer, p[1].rowStride, p[1].pixelStride, cw, ch),
                v = PlaneView(p[2].buffer, p[2].rowStride, p[2].pixelStride, cw, ch),
                rotationDegrees = image.imageInfo.rotationDegrees,
                timestampNanos = ts,
                metadata = exact ?: results.latest(),
                metadataExact = exact != null,
            )
            a.analyze(frame)
        } catch (e: RuntimeException) {
            Log.w(TAG, "分析出错", e)
        } finally {
            image.close()
        }
    }

    private fun buildInfo(camera: Camera, lens: CameraLens): CameraDeviceInfo {
        val chars = camera.cameraInfo.cameraCharacteristics
        fun <T> ch(key: CameraCharacteristics.Key<T>): T? =
            try {
                chars.get(key)
            } catch (e: IllegalArgumentException) {
                null
            }
        val caps = ch(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val toneModes = ch(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
        val linear = when {
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps &&
                CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE in toneModes -> LinearToneMap.CONTRAST_CURVE
            CameraMetadata.TONEMAP_MODE_GAMMA_VALUE in toneModes -> LinearToneMap.GAMMA_VALUE
            else -> LinearToneMap.UNSUPPORTED
        }
        val active = ch(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val ill1 = ch(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
        val cm1 = ch(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)
        val calibration = if (ill1 != null && cm1 != null) {
            val ill2 = ch(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()?.takeIf { it > 0 }
            ColorCalibration(
                illuminant1 = ill1,
                colorMatrix1 = cm1.toList(),
                calibration1 = ch(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)?.toList(),
                illuminant2 = ill2,
                colorMatrix2 = if (ill2 != null) ch(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.toList() else null,
                calibration2 = if (ill2 != null) ch(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)?.toList() else null,
            )
        } else {
            null
        }
        val exposureRange = ch(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = ch(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        return CameraDeviceInfo(
            cameraId = camera.cameraInfo.cameraId,
            lens = lens,
            hasFlash = camera.cameraInfo.hasFlashUnit(),
            exposureTimeRangeNanos = exposureRange?.let { it.lower..it.upper },
            sensitivityRange = isoRange?.let { it.lower..it.upper },
            maxAnalogSensitivity = ch(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY),
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            linearToneMap = linear,
            awbModes = (ch(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: IntArray(0)).toSet(),
            activeArrayWidth = active?.width() ?: 0,
            activeArrayHeight = active?.height() ?: 0,
            colorCalibration = calibration,
            hardwareLevel = ch(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL),
        )
    }

    private companion object {
        const val TAG = "CameraSession"
        const val RESULT_HISTORY = 16
    }
}

/** 会话自己的生命周期：绑定时 RESUMED，解绑时 DESTROYED。页面的生命周期由 [rememberCameraSession] 另外跟踪。 */
private class SessionLifecycle : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    init {
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** 最近几帧的拍摄参数，按传感器时间戳找。拍摄结果和图像到达的先后不固定，所以留一小段。 */
internal class MetadataRing(private val capacity: Int) {
    private val items = ArrayDeque<FrameMetadata>(capacity)

    @Synchronized
    fun put(md: FrameMetadata) {
        if (items.size == capacity) items.removeFirst()
        items.addLast(md)
    }

    @Synchronized
    fun find(timestampNanos: Long): FrameMetadata? = items.lastOrNull { it.sensorTimestampNanos == timestampNanos }

    @Synchronized
    fun latest(): FrameMetadata? = items.lastOrNull()

    @Synchronized
    fun clear() = items.clear()
}

private fun ColorSpaceTransform.toList(): List<Double> {
    val r = Array(9) { Rational.ZERO }
    copyElements(r, 0)
    return r.map { it.toDouble() }
}

private fun TotalCaptureResult.toMetadata(): FrameMetadata? {
    val ts = get(CaptureResult.SENSOR_TIMESTAMP) ?: return null
    val gains = get(CaptureResult.COLOR_CORRECTION_GAINS)
    val crop = get(CaptureResult.SCALER_CROP_REGION)
    return FrameMetadata(
        sensorTimestampNanos = ts,
        exposureTimeNanos = get(CaptureResult.SENSOR_EXPOSURE_TIME),
        sensitivity = get(CaptureResult.SENSOR_SENSITIVITY),
        frameDurationNanos = get(CaptureResult.SENSOR_FRAME_DURATION),
        rollingShutterSkewNanos = get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
        aeMode = get(CaptureResult.CONTROL_AE_MODE),
        aeState = get(CaptureResult.CONTROL_AE_STATE),
        awbMode = get(CaptureResult.CONTROL_AWB_MODE),
        awbState = get(CaptureResult.CONTROL_AWB_STATE),
        colorGains = gains?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) },
        colorTransform = get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.toList(),
        neutralColorPoint = get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.map { it.toDouble() },
        cropRegion = crop?.let { CropRect(it.left, it.top, it.width(), it.height()) },
        zoomRatio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) get(CaptureResult.CONTROL_ZOOM_RATIO) else null,
        toneMapMode = get(CaptureResult.TONEMAP_MODE),
    )
}
