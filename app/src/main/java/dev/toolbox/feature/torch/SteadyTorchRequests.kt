package dev.toolbox.feature.torch

import dev.toolbox.core.camera.TorchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext

/**
 * 常亮模式的开灯请求（打开手电、常亮时换亮度）：按点击的先后一个一个执行，执行时才读当前选的亮度。
 *
 * 开灯可能挂起：刚离开相机工具时相机还没关好，[dev.toolbox.core.camera.TorchController.setOn] 会等它关好再用同一档试一次
 * （最多约 1 s）。只靠单线程调度器排队不够：一个请求挂起等待时，排在后面的请求会先跑完，等前一个醒来再点灯，
 * 生效的就成了较早的那一档。所以整次开灯（含等待和重试）都在 [running] 里做完，后一个请求等前一个彻底结束才读档位、开灯，
 * 最后生效的一定是最新选的那一档。锁是公平的，请求按提交的先后拿到。
 *
 * @param context 执行开灯的调度器（系统调用是阻塞的，用后台线程）。
 * @param level 当前选的设备亮度档，执行时读。
 * @param turnOn 带亮度档和开灯凭证开灯。
 */
internal class SteadyTorchRequests(
    private val scope: CoroutineScope,
    private val context: CoroutineContext,
    private val level: () -> Int,
    private val turnOn: suspend (level: Int, claim: Long) -> TorchResult,
) {
    private val running = Mutex()

    /** 排一次开灯。[onResult] 按请求的先后调用，调用时下一个请求还没开始。 */
    fun submit(claim: Long, onResult: (TorchResult) -> Unit): Job = scope.launch(context) {
        running.withLock { onResult(turnOn(level(), claim)) }
    }
}
