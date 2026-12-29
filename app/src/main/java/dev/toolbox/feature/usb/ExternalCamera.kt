package dev.toolbox.feature.usb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.core.camera.CameraArbiter
import dev.toolbox.core.camera.CameraPace
import dev.toolbox.core.camera.LiveViewHost
import dev.toolbox.core.camera.pickFrameRate
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/*
 * UVC 摄像头：这一版不自己驱动 UVC 协议，只用系统已经接好的「外接相机」（Camera2 里 LENS_FACING_EXTERNAL 的相机）。
 * 有的手机系统带外接相机支持，插上 USB 摄像头后它会作为一个新的相机出现；没有的就列不出来，页面照实说明。
 */

/** 像素尺寸。 */
data class PixelSize(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height
}

/**
 * 系统列出来的一个外接相机。
 *
 * @property preview 预览用的分辨率（[PreviewSizing.choose] 选的），列不出可用分辨率时为 null。
 * @property previewFps 这个分辨率下系统给的最高帧率，没有时为 null。
 * @property targetFps 预览时要的帧率范围（[pickFrameRate]），由相机自己定时为 null。
 * @property rotated 传感器方向是 90° 或 270°，画面要竖着放（外接相机一般是 0°）。
 */
data class ExternalCameraInfo(
    val id: String,
    val sizes: List<PixelSize>,
    val preview: PixelSize?,
    val previewFps: Int?,
    val rotated: Boolean = false,
    val targetFps: IntRange? = null,
)

object PreviewSizing {
    /** 预览不超过 1080p：外接相机多半走 MJPEG 解码，再大既费电也没必要。 */
    const val MAX_PREVIEW_PIXELS = 1_920L * 1_080L

    /** 不超过 [maxPixels] 的里面最大的；都超过时取最小的；空表为 null。面积相同时取更宽的。 */
    fun choose(sizes: List<PixelSize>, maxPixels: Long = MAX_PREVIEW_PIXELS): PixelSize? {
        val order = compareBy<PixelSize>({ it.pixels }, { it.width })
        return sizes.filter { it.pixels <= maxPixels }.maxWithOrNull(order) ?: sizes.minWithOrNull(order)
    }

    /** 最短帧间隔（纳秒）→ 帧率（四舍五入）；不合理的值为 null。 */
    fun fps(minFrameDurationNanos: Long): Int? =
        if (minFrameDurationNanos <= 0) null else (1e9 / minFrameDurationNanos).roundToInt().takeIf { it in 1..1_000 }
}

object ExternalCameras {
    private const val TAG = "ExternalCameras"

    /** 列出外接相机。不需要相机权限。会做几次跨进程调用，别在主线程上调。 */
    fun list(manager: CameraManager): List<ExternalCameraInfo> {
        val ids = runCatching { manager.cameraIdList.toList() }
            .onFailure { Log.w(TAG, "cameraIdList failed", it) }
            .getOrDefault(emptyList())
        return ids.mapNotNull { id ->
            val c = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: return@mapNotNull null
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraMetadata.LENS_FACING_EXTERNAL) return@mapNotNull null
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val raw = map?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            val sizes = raw.map { PixelSize(it.width, it.height) }.distinct().sortedByDescending { it.pixels }
            val preview = PreviewSizing.choose(sizes)
            val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty().map { it.lower..it.upper }
            val fps = preview?.let { p ->
                runCatching { map?.getOutputMinFrameDuration(SurfaceTexture::class.java, Size(p.width, p.height)) }
                    .getOrNull()?.let(PreviewSizing::fps)
            } ?: ranges.maxOfOrNull { it.last }
            val orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            ExternalCameraInfo(
                id, sizes, preview, fps,
                rotated = orientation % 180 != 0,
                // 这个分辨率出不到的帧率不要去要
                targetFps = pickFrameRate(ranges.filter { fps == null || it.last <= fps }, CameraPace.SMOOTH),
            )
        }
    }
}

/** 预览打不开的原因。 */
enum class PreviewFailure { IN_USE, DISABLED, DISCONNECTED, ERROR }

sealed interface PreviewStatus {
    data object Idle : PreviewStatus
    data object Opening : PreviewStatus
    data object Streaming : PreviewStatus
    data class Failed(val reason: PreviewFailure) : PreviewStatus
}

/**
 * 一个外接相机的预览会话（Camera2，只有一路预览输出，不分析画面）。只在主线程上调用。
 *
 * [update] 声明「现在想要什么」：相机、分辨率、画布都有并且 active 时打开，任何一项变了先关再按新的开；
 * 打不开时停在 [PreviewStatus.Failed]，同样的声明不会反复重试，[retry] 才重来。
 * 打开前通过 [CameraArbiter] 让手电让出相机。
 */
internal class ExternalCameraSession(private val context: Context) {
    private val manager: CameraManager? = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val _status = MutableStateFlow<PreviewStatus>(PreviewStatus.Idle)
    val status: StateFlow<PreviewStatus> = _status.asStateFlow()

    private data class Target(val id: String, val size: PixelSize, val fps: IntRange?, val texture: SurfaceTexture)

    private var target: Target? = null
    private var generation = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null

    fun update(id: String?, size: PixelSize?, fps: IntRange?, texture: SurfaceTexture?, active: Boolean) {
        val wanted = if (active && id != null && size != null && texture != null) Target(id, size, fps, texture) else null
        if (wanted == target) return
        close()
        if (wanted != null) open(wanted)
    }

    fun retry() {
        val t = target ?: return
        close()
        open(t)
    }

    /** 画布要销毁了：用着它的话先关掉相机，免得相机往已经释放的画布上写。 */
    fun textureDestroyed(texture: SurfaceTexture) {
        if (target?.texture === texture) close()
    }

    fun close() {
        release()
        target = null
        _status.value = PreviewStatus.Idle
    }

    private fun open(t: Target) {
        target = t
        val m = manager
        if (m == null || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            fail(PreviewFailure.ERROR)
            return
        }
        val gen = ++generation
        _status.value = PreviewStatus.Opening
        CameraArbiter.sessionOpening(this)
        val callback = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (gen != generation) {
                    camera.close()
                    return
                }
                device = camera
                startPreview(camera, t, gen)
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (gen == generation) fail(PreviewFailure.DISCONNECTED)
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                if (gen == generation) fail(failureOf(error))
            }
        }
        try {
            m.openCamera(t.id, callback, main)
            Log.i(TAG, "open ${t.id} ${t.size.width}x${t.size.height} rate=${t.fps ?: "auto"}")
        } catch (e: CameraAccessException) {
            Log.w(TAG, "openCamera failed", e)
            fail(if (e.reason == CameraAccessException.CAMERA_DISABLED) PreviewFailure.DISABLED else PreviewFailure.DISCONNECTED)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "openCamera failed", e)
            fail(PreviewFailure.DISCONNECTED)
        } catch (e: SecurityException) {
            Log.w(TAG, "openCamera failed", e)
            fail(PreviewFailure.ERROR)
        }
    }

    private fun startPreview(camera: CameraDevice, t: Target, gen: Int) {
        t.texture.setDefaultBufferSize(t.size.width, t.size.height)
        val s = Surface(t.texture)
        surface = s
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(configured: CameraCaptureSession) {
                if (gen != generation) {
                    configured.close()
                    return
                }
                session = configured
                runCatching {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(s)
                        t.fps?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(it.first, it.last)) }
                    }.build()
                    configured.setRepeatingRequest(request, null, main)
                }.onSuccess {
                    _status.value = PreviewStatus.Streaming
                }.onFailure {
                    Log.w(TAG, "setRepeatingRequest failed", it)
                    fail(PreviewFailure.ERROR)
                }
            }

            override fun onConfigureFailed(configured: CameraCaptureSession) {
                configured.close()
                if (gen == generation) fail(PreviewFailure.ERROR)
            }
        }
        runCatching {
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(OutputConfiguration(s)),
                ContextCompat.getMainExecutor(context),
                callback,
            )
            camera.createCaptureSession(config)
        }.onFailure {
            Log.w(TAG, "createCaptureSession failed", it)
            fail(PreviewFailure.ERROR)
        }
    }

    /** 停在失败状态：资源都放掉，但记着目标，同样的声明不再重试。 */
    private fun fail(reason: PreviewFailure) {
        release()
        _status.value = PreviewStatus.Failed(reason)
    }

    private fun release() {
        generation++
        val hadCamera = device != null || session != null
        session?.let { runCatching { it.close() } }
        session = null
        device?.let { runCatching { it.close() } }
        device = null
        surface?.release()
        surface = null
        CameraArbiter.sessionClosed(this)
        if (hadCamera) Log.i(TAG, "closed")
    }

    private fun failureOf(error: Int): PreviewFailure = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE, CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> PreviewFailure.IN_USE
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> PreviewFailure.DISABLED
        else -> PreviewFailure.ERROR
    }

    private companion object {
        const val TAG = "ExternalCamera"
    }
}

/** 页面用的预览会话：离开组合时关掉。 */
@Composable
internal fun rememberExternalCameraSession(): ExternalCameraSession {
    val context = LocalContext.current.applicationContext
    val session = remember(context) { ExternalCameraSession(context) }
    DisposableEffect(session) {
        onDispose { session.close() }
    }
    return session
}

/**
 * 外接相机的预览画面，按画面比例居中放在父布局里（取景框里上下或左右留边，不拉伸、不裁切）。
 *
 * 只在这些条件都满足时打开相机：[active]（用户点了「打开预览」并且有相机权限）、app 在前台、页面打开的转场走完、
 * 页面没在离开。退后台立即关，回来自动重开（预览不像串口，重开没有副作用）。
 */
@Composable
internal fun ExternalCameraPreview(
    session: ExternalCameraSession,
    camera: ExternalCameraInfo,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val host = (LocalActivity.current as? LifecycleOwner) ?: LocalLifecycleOwner.current
    var started by remember(host) { mutableStateOf(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(host) {
        val lifecycle = host.lifecycle
        val observer = LifecycleEventObserver { _, _ -> started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()
    var texture by remember { mutableStateOf<SurfaceTexture?>(null) }
    val size = camera.preview
    val run = active && started && settled && !leaving
    SideEffect { session.update(camera.id, size, camera.targetFps, texture, run) }
    val current by rememberUpdatedState(session)
    val root = LocalView.current
    Box(modifier, contentAlignment = Alignment.Center) {
        if (settled && size != null) {
            val ratio = if (camera.rotated) size.height.toFloat() / size.width else size.width.toFloat() / size.height
            AndroidView(
                factory = { ctx ->
                    val view = TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                texture = st
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                current.textureDestroyed(st)
                                texture = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                    LiveViewHost(view, root)
                },
                modifier = Modifier.aspectRatio(ratio),
            )
        }
    }
}

/** 页面在的时候监听相机的增减（外接相机插上、拔掉）。系统注册时会把现有的相机各报一次。 */
@Composable
internal fun CameraAvailability(onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val changed by rememberUpdatedState(onChanged)
    DisposableEffect(context) {
        val manager = context.getSystemService(CameraManager::class.java)
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) = changed()
            override fun onCameraUnavailable(cameraId: String) = changed()
        }
        runCatching { manager?.registerAvailabilityCallback(callback, Handler(Looper.getMainLooper())) }
        onDispose { runCatching { manager?.unregisterAvailabilityCallback(callback) } }
    }
}
