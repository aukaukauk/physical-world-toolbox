package dev.toolbox.core.nfc.hce

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 卡模拟服务和页面的会合处，整个进程一份（挂在 [dev.toolbox.core.AppContainer.hce] 上）。
 *
 * 服务由系统创建，拿不到页面的 ViewModel，两边都从容器里取这一个对象：页面 [arm] 一份 NDEF 文件，
 * 服务把读卡器送来的指令交给 [process]。没有 [arm] 时一律回「找不到」，等于没装这个服务。
 * 观察模式下服务收到的轮询帧经 [onFrames] 转给 [frames]，「读卡器探测」页订阅它。
 */
class HceHub {
    @Volatile
    private var emulator: Type4TagEmulator? = null

    private val _reads = MutableStateFlow(0)

    /** 自上次 [resetReads] 以来，对方读完整个 NDEF 文件的次数（一次靠近只计一次）。 */
    val reads: StateFlow<Int> = _reads.asStateFlow()

    private val _frames = MutableSharedFlow<FrameBatch>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 观察模式下收到的轮询帧。没人订阅时直接丢掉，不留旧的。 */
    val frames: SharedFlow<FrameBatch> = _frames.asSharedFlow()

    /** 现在是否在应答。 */
    val armed: Boolean get() = emulator != null

    /** 开始应答这份 NDEF 文件（两字节长度 + 消息），换掉之前的。 */
    fun arm(ndefFile: ByteArray) {
        emulator = Type4TagEmulator(ndefFile.copyOf()) { _reads.update { it + 1 } }
    }

    /** 停止应答，之后的指令一律回「找不到」。 */
    fun disarm() {
        emulator = null
    }

    fun resetReads() {
        _reads.value = 0
    }

    /** 服务收到的一条指令。 */
    fun process(apdu: ByteArray): ByteArray {
        val current = emulator ?: return notFound()
        return synchronized(current) { current.process(apdu) }
    }

    /** 链路断开（服务的 onDeactivated）。 */
    fun deactivated() {
        val current = emulator ?: return
        synchronized(current) { current.reset() }
    }

    /** 服务收到的一批轮询帧。在系统回调线程上调，不阻塞：缓冲满了丢最旧的。 */
    fun onFrames(frames: List<PollFrame>, arrivalNanos: Long) {
        if (frames.isEmpty()) return
        _frames.tryEmit(FrameBatch(frames, arrivalNanos))
    }
}
