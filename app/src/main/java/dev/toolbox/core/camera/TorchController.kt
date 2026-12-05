package dev.toolbox.core.camera

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 手电点不亮的原因。 */
enum class TorchFailure {
    /** 本机没有闪光灯。 */
    NO_FLASH,

    /** 相机正被占用（别的 app 在拍照、录像、视频通话，或本 app 的相机工具开着）。 */
    IN_USE,

    /** 被系统禁用（设备管理策略、相机访问开关）。 */
    DISABLED,

    /** 其他错误。 */
    ERROR,
}

/** 一次开 / 关的结果。[Done.elapsedNanos] 是这次系统调用花的时间，频闪仪用它估计闪光灯能跟上的频率。 */
sealed interface TorchResult {
    data class Done(val elapsedNanos: Long) : TorchResult
    data class Failed(val reason: TorchFailure) : TorchResult

    /** 开灯请求已作废：拿凭证之后有人调用过 [TorchController.off]。灯没有被点亮。 */
    data object Revoked : TorchResult
}

/**
 * 手电筒模式（`CameraManager.setTorchMode`）：不打开相机、不需要相机权限。手电和频闪仪的闪光灯模式共用。
 *
 * - 用第一个有闪光灯的摄像头，优先后置。
 * - [lit] 是系统回调报告的实际状态（不是我们以为的状态）；[available] 为 false 表示系统说现在点不了（相机被占用）。
 * - Android 13 起、设备支持多档亮度（`FLASH_INFO_STRENGTH_MAXIMUM_LEVEL` > 1）时，[maxStrengthLevel] > 1，
 *   [setOn] 可以带亮度档。
 * - [setOn] 是阻塞的系统调用（一般几毫秒），在后台线程调用。所有开关串行执行（同一把锁）。
 * - **关灯不会被晚到的开灯盖掉**：开灯前先拿凭证 [claim]，开灯时带上；[off] 会让之前的凭证全部作废。
 *   这样「后台线程正要开灯、页面这时关灯」的竞争下，最后一定是灭的。
 * - **用完一定调用 [close]**：关灯并注销回调。app 进程被杀时系统也会关灯。
 *
 * 日志标签 `TorchController`。
 */
class TorchController(context: Context) {

    private val manager: CameraManager? = context.getSystemService(CameraManager::class.java)
    private val executor = ContextCompat.getMainExecutor(context)

    /** 点灯用的摄像头；本机没有闪光灯时为 null。 */
    val cameraId: String?

    /** 亮度档数；1 表示只能开关。 */
    val maxStrengthLevel: Int

    /** 系统默认的亮度档。 */
    val defaultStrengthLevel: Int

    init {
        // 一般已经由 CameraWarmup 在后台线程读好了；没读好就在这里读（几次系统调用）
        val info = flashInfo(manager)
        cameraId = info.cameraId
        maxStrengthLevel = info.maxStrengthLevel
        defaultStrengthLevel = info.defaultStrengthLevel
        Log.i(TAG, "camera=$cameraId levels=$maxStrengthLevel default=$defaultStrengthLevel")
    }

    val hasFlash: Boolean get() = cameraId != null

    private val _lit = MutableStateFlow(false)
    val lit: StateFlow<Boolean> = _lit.asStateFlow()

    private val _available = MutableStateFlow(true)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _preempted = MutableStateFlow(false)

    /** 被本 app 的相机会话抢走过（手电已被关掉）。下次点亮成功后复位。 */
    val preempted: StateFlow<Boolean> = _preempted.asStateFlow()

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id != cameraId) return
            _available.value = true
            _lit.value = enabled
        }

        override fun onTorchModeUnavailable(id: String) {
            if (id != cameraId) return
            _available.value = false
            _lit.value = false
        }
    }

    @Volatile
    private var registered = false

    @Volatile
    private var closed = false

    /** 开始接收系统的手电状态回调。页面打开时调用一次。 */
    fun start() {
        if (registered || closed || manager == null || cameraId == null) return
        manager.registerTorchCallback(executor, callback)
        registered = true
    }

    private val lock = Any()
    private var generation = 0L

    /** 本对象点亮过、还没关掉（锁里读写）。没点过、系统也说灯是灭的时，[off] 不再做系统调用。 */
    private var commandedOn = false

    /**
     * 开灯凭证：在决定开灯的那一刻（一般在主线程）拿，交给后台线程开灯时带上。
     * 刚离开的相机工具可能还排着等释放（[CameraReleaseQueue]），在主线程上拿凭证时先让它当场放掉，免得开灯报占用。
     */
    fun claim(): Long {
        CameraArbiter.releasePending()
        return synchronized(lock) { generation }
    }

    /**
     * 关灯，并让之前拿的凭证全部作废。阻塞到灯真正关掉（一般几毫秒），主线程可以直接调。
     * 本对象没点过灯、系统回调也说灯是灭的时什么系统调用都不做（离开页面、退后台时常见，免得在转场里白等一次系统调用）。
     */
    fun off(): TorchResult = synchronized(lock) {
        generation++
        if (!commandedOn && !_lit.value) {
            CameraArbiter.torchOff(this)
            return TorchResult.Done(0L)
        }
        setOn(false)
    }

    /**
     * 开或关。[level] 只在开、而且设备支持多档亮度时有用；为 null 用默认档。
     * [claim] 给了且已作废（之后调用过 [off]）时不开灯，返回 [TorchResult.Revoked]。
     * 阻塞调用，在后台线程用。
     */
    fun setOn(on: Boolean, level: Int? = null, claim: Long? = null): TorchResult = synchronized(lock) {
        if (on && claim != null && claim != generation) return TorchResult.Revoked
        setOnLocked(on, level)
    }

    private fun setOnLocked(on: Boolean, level: Int?): TorchResult {
        val id = cameraId ?: return TorchResult.Failed(TorchFailure.NO_FLASH)
        val m = manager ?: return TorchResult.Failed(TorchFailure.NO_FLASH)
        if (on && (closed || !CameraArbiter.torchLit(this))) return TorchResult.Failed(TorchFailure.IN_USE)
        val start = System.nanoTime()
        return try {
            if (on && level != null && maxStrengthLevel > 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                m.turnOnTorchWithStrengthLevel(id, level.coerceIn(1, maxStrengthLevel))
            } else {
                m.setTorchMode(id, on)
            }
            commandedOn = on
            if (on) _preempted.value = false else CameraArbiter.torchOff(this)
            TorchResult.Done(System.nanoTime() - start)
        } catch (e: CameraAccessException) {
            CameraArbiter.torchOff(this)
            Log.w(TAG, "setTorchMode($on) 失败：reason=${e.reason}", e)
            TorchResult.Failed(
                when (e.reason) {
                    CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE -> TorchFailure.IN_USE
                    CameraAccessException.CAMERA_DISABLED -> TorchFailure.DISABLED
                    else -> TorchFailure.ERROR
                },
            )
        } catch (e: IllegalArgumentException) {
            CameraArbiter.torchOff(this)
            Log.w(TAG, "setTorchMode($on) 参数不对", e)
            TorchResult.Failed(TorchFailure.ERROR)
        }
    }

    /** 相机会话要打开：关灯，标记被抢占。由 [CameraArbiter] 调用。 */
    internal fun preemptByCamera() {
        _preempted.value = true
        off()
    }

    /** 关灯并注销回调。之后这个对象不能再点灯。 */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            if (cameraId != null) off()
        }
        CameraArbiter.torchOff(this)
        if (registered) {
            manager?.unregisterTorchCallback(callback)
            registered = false
        }
        Log.i(TAG, "close")
    }

    /** 点灯用的摄像头和亮度档。整个进程不变，读一次缓存起来。 */
    internal class FlashInfo(val cameraId: String?, val maxStrengthLevel: Int, val defaultStrengthLevel: Int)

    internal companion object {
        private const val TAG = "TorchController"

        @Volatile
        private var cached: FlashInfo? = null

        /** 在后台线程提前读好（[CameraWarmup]），页面打开时建 TorchController 就不用在主线程上做系统调用。 */
        fun prewarm(context: Context) {
            flashInfo(context.getSystemService(CameraManager::class.java))
        }

        fun flashInfo(manager: CameraManager?): FlashInfo {
            cached?.let { return it }
            var id: String? = null
            var max = 1
            var default = 1
            var complete = manager != null
            try {
                val candidates = manager?.cameraIdList.orEmpty().mapNotNull { cid ->
                    val chars = manager?.getCameraCharacteristics(cid) ?: return@mapNotNull null
                    if (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) cid to chars else null
                }
                val pick = candidates.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                    ?: candidates.firstOrNull()
                if (pick != null) {
                    id = pick.first
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        max = pick.second.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                        default = pick.second.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL) ?: max
                    }
                }
            } catch (e: CameraAccessException) {
                complete = false
                Log.w(TAG, "读不到摄像头列表", e)
            } catch (e: IllegalArgumentException) {
                complete = false
                Log.w(TAG, "读不到摄像头特性", e)
            }
            val maxLevel = max.coerceAtLeast(1)
            val info = FlashInfo(id, maxLevel, default.coerceIn(1, maxLevel))
            // 读失败（相机服务一时不可用）不缓存，下次再读
            if (complete) cached = info
            return info
        }
    }
}
