package dev.toolbox.feature.irremote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * 串行发射队列：所有发射排成一队，一次只发一个（`ConsumerIrManager.transmit` 一次只能发一段）。
 * 队列满了新的请求直接丢掉（[offer] 返回 false），不在后面越积越多。
 * [cancelAll] 停掉正在发的（发到一半的那一帧系统会发完）并清空排队的；之后还能接着用。
 * 只在一个线程（主线程）上调用。
 */
class SerialQueue<T>(
    private val scope: CoroutineScope,
    private val capacity: Int = 4,
    private val handler: suspend (T) -> Unit,
) {
    private var channel = Channel<T>(capacity)
    private var worker: Job? = null

    fun offer(item: T): Boolean {
        if (worker?.isActive != true) {
            val ch = channel
            worker = scope.launch { for (next in ch) handler(next) }
        }
        return channel.trySend(item).isSuccess
    }

    fun cancelAll() {
        worker?.cancel()
        worker = null
        channel.cancel()
        channel = Channel(capacity)
    }
}
