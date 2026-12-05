package dev.toolbox.core.camera

import android.os.Looper
import android.util.Log

/**
 * 进程内的相机 / 闪光灯协调：同一时刻只让一方用。
 *
 * - 相机会话（预览、分析、CameraX 的补光）打开时，[TorchController] 点着的手电先被关掉、标成「被相机占用」；
 * - 相机会话开着的时候，[TorchController] 不去点灯（系统也不允许：手电模式要求相机没被打开），直接报占用；
 * - 离开页面的相机会话不当场解绑，排在 [CameraReleaseQueue] 里等转场走完再放；要用相机或闪光灯的一方先
 *   [releasePending]，排着的当场放掉，所以同一时刻仍然只有一方占着摄像头。
 *
 * 平时一屏只有一个工具，离开页面就释放，几乎不会撞上；这里兜住页面切换动画期间两屏同时在的那一小段。
 * 别的 app 占着相机时，系统会通过 TorchCallback / CameraState 告诉我们，不经过这里。
 */
internal object CameraArbiter {
    private const val TAG = "CameraArbiter"

    private val sessions = mutableSetOf<Any>()
    private val torches = mutableSetOf<TorchController>()

    /** 本 app 有没有打开着的相机会话。 */
    val cameraBusy: Boolean
        @Synchronized get() = sessions.isNotEmpty()

    /**
     * 马上要用相机或闪光灯：排着等释放的相机会话当场同步放掉。CameraX 的解绑要在主线程上做，所以只在主线程上起作用；
     * 在后台线程上打开相机的（AR 的会话线程）由调用方先在主线程上调一次。
     */
    fun releasePending() {
        if (Looper.myLooper() !== Looper.getMainLooper()) return
        CameraReleaseQueue.flushForOpening()
    }

    /** 相机会话打开前调用：先把排着等释放的相机放掉（[releasePending]），再把点着的手电关掉。 */
    fun sessionOpening(owner: Any) {
        releasePending()
        val toPreempt = synchronized(this) {
            sessions += owner
            torches.toList().also { torches.clear() }
        }
        toPreempt.forEach {
            Log.i(TAG, "相机会话打开，关掉手电")
            it.preemptByCamera()
        }
    }

    @Synchronized
    fun sessionClosed(owner: Any) {
        sessions -= owner
    }

    /** 手电点亮后登记；相机会话开着时返回 false（不该点）。 */
    @Synchronized
    fun torchLit(torch: TorchController): Boolean {
        if (sessions.isNotEmpty()) return false
        torches += torch
        return true
    }

    @Synchronized
    fun torchOff(torch: TorchController) {
        torches -= torch
    }
}
