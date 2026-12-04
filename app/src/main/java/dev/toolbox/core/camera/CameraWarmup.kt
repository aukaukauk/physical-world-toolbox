package dev.toolbox.core.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.camera.lifecycle.ProcessCameraProvider
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 相机预热：应用启动约一秒后（首页第一帧已经画完），在后台线程
 * - 初始化 CameraX（`ProcessCameraProvider.getInstance`：枚举摄像头、读特性，不打开任何摄像头、不需要相机权限、
 *   不亮隐私指示）；
 * - 读好手电要用的闪光灯信息（[TorchController.prewarm]）。
 *
 * 这样第一次打开相机类工具时 CameraX 已经就绪，页面展开完就能直接绑定，不用在转场里或转场后再等初始化；
 * 打开手电、频闪仪时也不用在主线程上读摄像头列表。为什么放在启动时而不是点开分类页或卡片时：
 * 初始化在模拟器上要几百毫秒、真机上也有一两百毫秒，点卡片到页面展开完只有半秒，来不及；
 * 而它只是读设备信息，放在后台线程上对首页没有影响。没有摄像头的设备什么也不做。
 *
 * 用固定延迟而不是「主线程空闲时」：首页上一直有动的东西（实时读数、小图形），慢的机器上主线程可能好几秒都不空闲，
 * 空闲回调就一直等着（模拟器上实测拖到七秒以后，用户已经点进相机工具了）。
 *
 * 由 [dev.toolbox.MainActivity] 调用；重复调用无害（只做一次）。
 */
object CameraWarmup {
    private const val TAG = "CameraWarmup"

    /** 启动后等多久再开始：让开冷启动的第一帧。主线程忙时这条消息自然排在第一帧后面。 */
    private const val DELAY_MILLIS = 1_000L

    private val started = AtomicBoolean(false)

    fun start(context: Context, hasCamera: Boolean, hasFlash: Boolean) {
        if (!hasCamera && !hasFlash) return
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            Thread({ warm(app, hasCamera, hasFlash) }, "camera-warmup").apply { isDaemon = true }.start()
        }, DELAY_MILLIS)
    }

    private fun warm(context: Context, hasCamera: Boolean, hasFlash: Boolean) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val begin = System.nanoTime()
        if (hasFlash) runCatching { TorchController.prewarm(context) }.onFailure { Log.w(TAG, "闪光灯信息读取失败", it) }
        if (hasCamera) {
            try {
                // 结果不用在这里取：CameraSession 再调 getInstance 拿到的是同一个（已完成的）future
                ProcessCameraProvider.getInstance(context).addListener({
                    Log.i(TAG, "CameraX ready in ${(System.nanoTime() - begin) / 1_000_000} ms")
                }, Runnable::run)
            } catch (e: RuntimeException) {
                Log.w(TAG, "CameraX 预热失败", e)
            }
        }
    }
}
