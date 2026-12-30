package dev.toolbox.core.camera

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.toolbox.core.perf.RefreshBoost

/**
 * 进程内的相机 / 闪光灯协调：同一时刻只让一方用。
 *
 * - 相机会话（预览、分析、CameraX 的补光）打开时，[TorchController] 点着的手电先被关掉、标成「被相机占用」；
 * - 相机会话开着的时候，[TorchController] 不去点灯（系统也不允许：手电模式要求相机没被打开），直接报占用；
 * - 离开页面的相机会话不当场解绑，排在 [CameraReleaseQueue] 里等转场走完再放；要用相机或闪光灯的一方先
 *   [releasePending]，排着的当场放掉，所以同一时刻仍然只有一方占着摄像头。
 * - 放掉以后相机设备还要过一会儿才在别的线程上关好（[closingLeftMillis]）：这期间系统报手电不可用、开灯报占用，
 *   [TorchController] 把它当成暂时的，不当成被别的应用占着。
 *
 * 平时一屏只有一个工具，离开页面就释放，几乎不会撞上；这里兜住页面切换动画期间两屏同时在的那一小段。
 * 别的 app 占着相机时，系统会通过 TorchCallback / CameraState 告诉我们，不经过这里。
 */
internal object CameraArbiter {
    private const val TAG = "CameraArbiter"

    private val sessions = mutableSetOf<Any>()
    private val torches = mutableSetOf<TorchController>()

    /** [CameraReleaseQueue] 里有排着等释放的相机。队列在主线程上改，手电的后台线程也会读。 */
    @Volatile
    private var queued = false

    /** 最近一次有相机会话关掉的时刻（uptime 毫秒）；还没关过为 null。 */
    @Volatile
    private var closedAt: Long? = null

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
        RefreshBoost.camera(true)
        toPreempt.forEach {
            Log.i(TAG, "相机会话打开，关掉手电")
            it.preemptByCamera()
        }
    }

    fun sessionClosed(owner: Any) {
        val none = synchronized(this) {
            // 本来就没开着的（没打开过、已经报过关）不算：不然会凭空多出一段「相机在关」
            if (sessions.remove(owner)) closedAt = SystemClock.uptimeMillis()
            sessions.isEmpty()
        }
        if (none) RefreshBoost.camera(false)
    }

    /** [CameraReleaseQueue] 每次变动后报一下还有没有排着的。 */
    fun releaseQueued(any: Boolean) {
        queued = any
    }

    /**
     * 本 app 放掉的相机还要多久才算关好（毫秒），0 表示没有在关的（[cameraClosingLeft]）。
     * 排着等释放的算刚放掉；解绑、暂停以后相机设备还要一会儿才关好，这之前系统报的「不可用」「占用」是暂时的。任何线程可调。
     */
    fun closingLeftMillis(): Long = cameraClosingLeft(queued, closedAt, SystemClock.uptimeMillis())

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
