package dev.toolbox.feature.armeasure

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Trace
import android.util.Log
import android.view.Surface
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import dev.toolbox.core.camera.CameraArbiter
import dev.toolbox.core.perf.JankTracking
import dev.toolbox.core.perf.traceMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.locks.ReentrantLock
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.concurrent.withLock

/**
 * 一个 ARCore 会话和它的相机画面。
 *
 * 线程：
 * - 主线程：可用性检查、安装流程（要 Activity）、界面的命令（[setActive]、[addPoint]……）。
 * - 会话线程（[HandlerThread]）：建会话、`resume` / `pause` / `close`。这些调用可能要几十到几百毫秒，
 *   `close` 官方说可能要几秒，都不放在主线程上。
 * - GL 线程（[renderer]）：`setCameraTextureName`、`setDisplayGeometry`、`update`、命中测试、锚点，画背景。
 *
 * 会话和锚点只在 [lock] 里碰。GL 线程用 `tryLock`：会话线程在 resume / pause 时，GL 线程这一帧只重画上一帧，
 * 不排队等（GLSurfaceView.onPause 在主线程上等 GL 线程停下，GL 线程不能被卡住）。
 *
 * ARCore 独占相机：打开前通知 [CameraArbiter]（在主线程上先把排着等释放的相机放掉，再关掉本 app 点着的手电），
 * 暂停后登记释放。
 *
 * 离开页面：开始离开时页面让 GL 线程停画（不等它，见 [glSwitch]），会话在会话线程上暂停（摄像头随之关闭）；
 * ViewModel 清掉时在会话线程上关闭。主线程上不做 ARCore 的暂停、关闭。`resume` / `pause` / `close` 在 systrace 里
 * 各有一段 `ArMeasure.*`，耗时打在日志里（标签 `ArMeasure`）；profile 包里暂停、关闭期间的帧打上「相机释放中」。
 */
internal class ArSessionController(context: Context) {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("ArSession").apply { start() }
    private val worker = Handler(thread.looper)
    private val lock = ReentrantLock()

    private val _availability = MutableStateFlow<ArAvailability>(ArAvailability.Checking)
    val availability: StateFlow<ArAvailability> = _availability.asStateFlow()

    private val _status = MutableStateFlow<ArSessionStatus>(ArSessionStatus.Idle)
    val status: StateFlow<ArSessionStatus> = _status.asStateFlow()

    private val _snapshot = MutableStateFlow<ArFrameSnapshot?>(null)

    /** GL 线程每帧的快照；还没有画面时为 null。 */
    val snapshot: StateFlow<ArFrameSnapshot?> = _snapshot.asStateFlow()

    private val _streaming = MutableStateFlow(false)

    /** 这次 resume 以后第一帧相机画面已经画出来了（取景框占位可以淡出）。 */
    val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    /** 界面要不要会话在跑（主线程写，会话线程读）。 */
    @Volatile
    private var desired = false

    @Volatile
    private var released = false

    /** 已经调过 requestInstall 并返回 INSTALL_REQUESTED，回到前台时要再问一次结果（主线程）。 */
    private var installRequested = false

    /** CameraNotAvailableException 后已经重试的次数（会话线程）。 */
    private var cameraRetries = 0

    // ── 以下只在 lock 里碰 ──
    private var session: Session? = null
    private var resumed = false
    private val anchors = ArrayList<Anchor>()

    private val commands = ConcurrentLinkedQueue<PointCommand>()

    /** 掉帧记录里「相机释放中」的两个标记：暂停（离开、退后台）和关闭（ViewModel 清掉）。 */
    private val pauseMark = Any()
    private val closeMark = Any()

    private enum class PointCommand { ADD, UNDO, CLEAR }

    /** 交给 GLSurfaceView 的渲染器。 */
    val renderer: ArRenderer = ArRenderer()

    // ── 可用性与安装（主线程） ──

    /** 问 ARCore 本机能不能用。第一次可能先得到「检查中」，稍后再问。 */
    fun checkAvailability() {
        if (released) return
        ArCoreApk.getInstance().checkAvailabilityAsync(appContext) { a -> main.post { onAvailability(a) } }
    }

    private fun onAvailability(a: ArCoreApk.Availability) {
        if (released) return
        Log.i(TAG, "ARCore 可用性：$a")
        val current = _availability.value
        _availability.value = when (a) {
            ArCoreApk.Availability.UNKNOWN_CHECKING -> {
                main.postDelayed({ checkAvailability() }, RECHECK_DELAY_MS)
                return
            }
            ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArAvailability.Ready
            ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED, ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD ->
                when (current) {
                    // 正在装、刚拒绝：保持，由安装流程的结果决定
                    ArAvailability.Installing, ArAvailability.Declined -> current
                    else -> ArAvailability.NeedsInstall(update = a == ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD)
                }
            ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> ArAvailability.Unsupported
            else -> ArAvailability.Unknown
        }
    }

    /**
     * 用户点了「安装」：走 ARCore 自己的安装流程（弹一个说明，再跳到应用商店，装不装由用户决定）。
     * 只在用户点按钮时、以及从安装流程回来时（[onHostResumed]）调用。
     */
    fun requestInstall(activity: Activity) {
        if (released) return
        try {
            val result = ArCoreApk.getInstance().requestInstall(activity, !installRequested)
            Log.i(TAG, "requestInstall → $result")
            when (result) {
                ArCoreApk.InstallStatus.INSTALLED -> {
                    installRequested = false
                    _availability.value = ArAvailability.Ready
                }
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                    installRequested = true
                    _availability.value = ArAvailability.Installing
                }
            }
        } catch (e: UnavailableUserDeclinedInstallationException) {
            installRequested = false
            _availability.value = ArAvailability.Declined
        } catch (e: UnavailableDeviceNotCompatibleException) {
            installRequested = false
            _availability.value = ArAvailability.Unsupported
        } catch (e: RuntimeException) {
            Log.w(TAG, "requestInstall 失败", e)
            installRequested = false
            _availability.value = ArAvailability.Unknown
        }
    }

    /** Activity 回到前台：从安装流程回来就接着问结果；还没确定能用时再查一次。 */
    fun onHostResumed(activity: Activity) {
        if (released) return
        when {
            installRequested -> requestInstall(activity)
            _availability.value != ArAvailability.Ready && _availability.value != ArAvailability.Unsupported -> checkAvailability()
        }
    }

    /** 「重新检查」（查不出来时）。 */
    fun recheckAvailability() {
        _availability.value = ArAvailability.Checking
        checkAvailability()
    }

    // ── 会话（主线程调用，会话线程执行） ──

    /** 页面可见、在前台、有权限、ARCore 可用时为 true。重复调用没关系。 */
    fun setActive(active: Boolean) {
        if (released || desired == active) return
        desired = active
        if (active) {
            cameraRetries = 0
            // 刚离开的相机工具可能还排着等释放：在主线程上当场放掉，会话线程打开时摄像头已经空出来
            CameraArbiter.releasePending()
            if (_status.value !is ArSessionStatus.Running) _status.value = ArSessionStatus.Starting
        } else {
            JankTracking.cameraReleasing(pauseMark, true)
        }
        worker.post(::reconcile)
    }

    /** 会话打开失败后点「重试」。 */
    fun retry() {
        if (released) return
        CameraArbiter.releasePending()
        _status.value = ArSessionStatus.Starting
        worker.post {
            cameraRetries = 0
            reconcile()
        }
    }

    fun addPoint() = enqueue(PointCommand.ADD)

    fun undo() = enqueue(PointCommand.UNDO)

    fun clear() = enqueue(PointCommand.CLEAR)

    /**
     * 命令在 GL 线程的下一帧相机画面里执行。会话没在跑、或这次恢复后还没有画面时不收：
     * 否则会攒起来，恢复后一次执行好几条（连点几下「撤销」，回来一次删掉好几个点）。
     */
    private fun enqueue(command: PointCommand) {
        if (released || !desired || !_streaming.value) return
        commands += command
    }

    /** ViewModel 清掉时调用：在会话线程上暂停、关闭会话，然后结束线程。 */
    fun release() {
        if (released) return
        released = true
        desired = false
        main.removeCallbacksAndMessages(null)
        JankTracking.cameraReleasing(closeMark, true)
        worker.post {
            var pauseMs = 0L
            var closeMs = 0L
            lock.withLock {
                runCatching {
                    anchors.forEach { it.detach() }
                    anchors.clear()
                    if (resumed) pauseMs = traceMillis("ArMeasure.pause") { session?.pause() }
                    closeMs = traceMillis("ArMeasure.close") { session?.close() }
                }.onFailure { Log.w(TAG, "关闭会话出错", it) }
                resumed = false
                session = null
            }
            CameraArbiter.sessionClosed(this)
            Log.i(TAG, "会话已关闭 pause=$pauseMs ms close=$closeMs ms")
            JankTracking.cameraReleasing(pauseMark, false)
            JankTracking.cameraReleasing(closeMark, false)
            thread.quitSafely()
        }
    }

    private fun reconcile() {
        if (!released) {
            if (desired) start() else stop()
        }
        JankTracking.cameraReleasing(pauseMark, false)
    }

    private fun start() {
        var resumeMs = 0L
        val failure: ArSessionFailure? = lock.withLock {
            if (resumed) return
            val s = session ?: createSession() ?: return
            CameraArbiter.sessionOpening(this)
            try {
                resumeMs = traceMillis("ArMeasure.resume") { s.resume() }
                resumed = true
                null
            } catch (e: CameraNotAvailableException) {
                Log.w(TAG, "摄像头打不开（第 ${cameraRetries + 1} 次）", e)
                ArSessionFailure.CAMERA_IN_USE
            } catch (e: SecurityException) {
                Log.w(TAG, "没有相机权限", e)
                ArSessionFailure.ERROR
            } catch (e: RuntimeException) {
                Log.w(TAG, "resume 失败", e)
                ArSessionFailure.ERROR
            }
        }
        if (failure == null) {
            cameraRetries = 0
            _status.value = ArSessionStatus.Running
            Log.i(TAG, "会话已恢复 resume=$resumeMs ms")
            return
        }
        CameraArbiter.sessionClosed(this)
        // 刚离开的相机工具可能还没放开摄像头：等一会儿再试几次
        if (failure == ArSessionFailure.CAMERA_IN_USE && cameraRetries < CAMERA_RETRIES) {
            cameraRetries++
            worker.postDelayed(::reconcile, CAMERA_RETRY_DELAY_MS)
        } else {
            _status.value = ArSessionStatus.Failed(failure)
        }
    }

    /** 在 lock 里调用。失败时设好状态并返回 null。 */
    private fun createSession(): Session? {
        return try {
            val begin = System.nanoTime()
            Trace.beginSection("ArMeasure.createSession")
            val s = try {
                Session(appContext)
            } finally {
                Trace.endSection()
            }
            val config = Config(s)
            config.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL)
            config.setFocusMode(Config.FocusMode.AUTO)
            // 阻塞到下一帧相机图像：GL 线程跟着相机帧率（约 30 fps）走，不空转
            config.setUpdateMode(Config.UpdateMode.BLOCKING)
            config.setLightEstimationMode(Config.LightEstimationMode.DISABLED)
            config.setDepthMode(
                if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED,
            )
            s.configure(config)
            Log.i(TAG, "会话已创建，深度：${config.depthMode} create=${(System.nanoTime() - begin) / 1_000_000} ms")
            session = s
            s
        } catch (e: UnavailableArcoreNotInstalledException) {
            onSessionUnavailable(ArAvailability.NeedsInstall(update = false))
        } catch (e: UnavailableApkTooOldException) {
            onSessionUnavailable(ArAvailability.NeedsInstall(update = true))
        } catch (e: UnavailableSdkTooOldException) {
            fail(ArSessionFailure.NOT_COMPATIBLE, e)
        } catch (e: UnavailableDeviceNotCompatibleException) {
            fail(ArSessionFailure.NOT_COMPATIBLE, e)
        } catch (e: Exception) {
            fail(ArSessionFailure.ERROR, e)
        }
    }

    private fun onSessionUnavailable(availability: ArAvailability): Session? {
        _status.value = ArSessionStatus.Idle
        _availability.value = availability
        return null
    }

    private fun fail(reason: ArSessionFailure, e: Exception): Session? {
        Log.w(TAG, "建会话失败：$reason", e)
        _status.value = ArSessionStatus.Failed(reason)
        return null
    }

    private fun stop() {
        var pauseMs = 0L
        val wasResumed = lock.withLock {
            val was = resumed
            if (resumed) {
                pauseMs = traceMillis("ArMeasure.pause") {
                    runCatching { session?.pause() }.onFailure { Log.w(TAG, "pause 失败", it) }
                }
                resumed = false
            }
            was
        }
        _streaming.value = false
        // 暂停前没来得及处理的命令丢掉，不留到下次恢复
        commands.clear()
        if (_status.value !is ArSessionStatus.Failed) _status.value = ArSessionStatus.Idle
        CameraArbiter.sessionClosed(this)
        if (wasResumed) Log.i(TAG, "会话已暂停 pause=$pauseMs ms")
    }

    // ── GL 线程 ──

    inner class ArRenderer : GLSurfaceView.Renderer {
        private val background = ArBackgroundRenderer()
        private var width = 0
        private var height = 0
        private var boundSession: Session? = null
        private var boundRotation = -1
        private var boundWidth = 0
        private var boundHeight = 0
        private var hasImage = false
        private var planesDetected = false
        private var frameCount = 0
        private var lastTimestamp = 0L

        /** 屏幕旋转（Surface.ROTATION_*）。app 锁定竖屏，一般是 0。 */
        @Volatile
        var displayRotation: Int = Surface.ROTATION_0

        /** 取景框圆角半径（像素）和圆角外的颜色、没有画面时的底色（0..1 RGBA）。 */
        @Volatile
        var cornerRadiusPx: Float = 0f

        @Volatile
        var outerColor: FloatArray = floatArrayOf(0f, 0f, 0f, 1f)

        @Volatile
        var fillColor: FloatArray = floatArrayOf(0f, 0f, 0f, 1f)

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            background.createOnGlThread()
            // EGL 上下文是新的：纹理要重新交给会话
            boundSession = null
            hasImage = false
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            GLES20.glViewport(0, 0, w, h)
            width = w
            height = h
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            if (!lock.tryLock()) {
                // 会话线程正在 resume / pause：重画上一帧，不等
                drawBackground(hasImage)
                return
            }
            try {
                drawLocked()
            } finally {
                lock.unlock()
            }
        }

        private fun drawBackground(camera: Boolean) {
            background.draw(width, height, camera, cornerRadiusPx, outerColor, fillColor)
        }

        private fun drawLocked() {
            val s = session
            if (s == null || !resumed || width == 0 || height == 0) {
                hasImage = false
                drawBackground(false)
                return
            }
            if (boundSession !== s) {
                s.setCameraTextureName(background.textureId)
                boundSession = s
                boundRotation = -1
            }
            val rotation = displayRotation
            if (rotation != boundRotation || width != boundWidth || height != boundHeight) {
                s.setDisplayGeometry(rotation, width, height)
                boundRotation = rotation
                boundWidth = width
                boundHeight = height
            }
            val frame = try {
                s.update()
            } catch (e: SessionPausedException) {
                drawBackground(hasImage)
                return
            } catch (e: CameraNotAvailableException) {
                Log.w(TAG, "update：摄像头不可用", e)
                drawBackground(hasImage)
                return
            } catch (e: RuntimeException) {
                Log.w(TAG, "update 失败", e)
                drawBackground(hasImage)
                return
            }
            background.updateTexCoords(frame)
            // 第一帧之前时间戳是 0，纹理里还没有图像
            hasImage = frame.timestamp != 0L
            drawBackground(hasImage)
            if (!hasImage || frame.timestamp == lastTimestamp) return
            lastTimestamp = frame.timestamp
            if (!_streaming.value) _streaming.value = true
            publish(s, frame)
        }

        private fun publish(s: Session, frame: Frame) {
            val camera = frame.camera
            val tracking = camera.trackingState.toAr()
            frameCount++
            // 平面列表不必每帧查：找到之前每帧查，找到以后每 10 帧查一次
            if (!planesDetected || frameCount % PLANE_CHECK_INTERVAL == 0) {
                planesDetected = s.getAllTrackables(Plane::class.java).any {
                    it.trackingState == TrackingState.TRACKING && it.subsumedBy == null
                }
            }
            val found = if (tracking == ArTracking.TRACKING) findHit(frame, camera.pose) else null
            applyCommands(found?.first)
            anchors.removeAll { anchor ->
                (anchor.trackingState == TrackingState.STOPPED).also { if (it) anchor.detach() }
            }
            val proj = FloatArray(16)
            val view = FloatArray(16)
            camera.getProjectionMatrix(proj, 0, NEAR_METERS, FAR_METERS)
            camera.getViewMatrix(view, 0)
            _snapshot.value = ArFrameSnapshot(
                timestampNanos = frame.timestamp,
                tracking = tracking,
                failure = camera.trackingFailureReason.toAr(),
                planesDetected = planesDetected,
                viewProj = ArMath.multiply(proj, view),
                width = width,
                height = height,
                points = anchors.map { it.pose.toVec3() },
                hit = found?.second,
            )
        }

        /** 屏幕中心的命中：落在已识别平面多边形里（并且相机在平面正面）的点，或深度点。取最近的一个。 */
        private fun findHit(frame: Frame, cameraPose: Pose): Pair<HitResult, CrosshairHit>? {
            val cameraPos = cameraPose.toVec3()
            for (hit in frame.hitTest(width / 2f, height / 2f)) {
                val pose = hit.hitPose
                val surface = when (val t = hit.trackable) {
                    is Plane -> {
                        val ok = t.trackingState == TrackingState.TRACKING &&
                            t.isPoseInPolygon(pose) &&
                            ArMath.isCameraInFront(pose.toVec3(), pose.yAxis.toVec3(), cameraPos)
                        when {
                            !ok -> null
                            t.type == Plane.Type.VERTICAL -> HitSurface.VERTICAL
                            else -> HitSurface.HORIZONTAL
                        }
                    }
                    is DepthPoint -> if (t.trackingState == TrackingState.TRACKING) HitSurface.DEPTH else null
                    else -> null
                }
                if (surface != null) return hit to CrosshairHit(pose.toVec3(), surface, hit.distance)
            }
            return null
        }

        private fun applyCommands(hit: HitResult?) {
            while (true) {
                when (commands.poll() ?: return) {
                    PointCommand.ADD -> if (hit != null && anchors.size < ArGuides.MAX_POINTS) {
                        try {
                            anchors += hit.createAnchor()
                        } catch (e: RuntimeException) {
                            Log.w(TAG, "建锚点失败", e)
                        }
                    }
                    PointCommand.UNDO -> anchors.removeLastOrNull()?.detach()
                    PointCommand.CLEAR -> {
                        anchors.forEach { it.detach() }
                        anchors.clear()
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "ArMeasure"
        const val RECHECK_DELAY_MS = 200L
        const val CAMERA_RETRIES = 4
        const val CAMERA_RETRY_DELAY_MS = 600L
        const val PLANE_CHECK_INTERVAL = 10
        const val NEAR_METERS = 0.05f
        const val FAR_METERS = 100f

        fun Pose.toVec3() = Vec3(tx(), ty(), tz())

        fun FloatArray.toVec3() = Vec3(this[0], this[1], this[2])

        fun TrackingState.toAr(): ArTracking = when (this) {
            TrackingState.TRACKING -> ArTracking.TRACKING
            TrackingState.PAUSED -> ArTracking.PAUSED
            TrackingState.STOPPED -> ArTracking.STOPPED
        }

        fun TrackingFailureReason.toAr(): ArFailure = when (this) {
            TrackingFailureReason.NONE -> ArFailure.NONE
            TrackingFailureReason.BAD_STATE -> ArFailure.BAD_STATE
            TrackingFailureReason.INSUFFICIENT_LIGHT -> ArFailure.INSUFFICIENT_LIGHT
            TrackingFailureReason.EXCESSIVE_MOTION -> ArFailure.EXCESSIVE_MOTION
            TrackingFailureReason.INSUFFICIENT_FEATURES -> ArFailure.INSUFFICIENT_FEATURES
            TrackingFailureReason.CAMERA_UNAVAILABLE -> ArFailure.CAMERA_UNAVAILABLE
        }
    }
}
