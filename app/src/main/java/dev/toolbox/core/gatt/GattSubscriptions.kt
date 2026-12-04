package dev.toolbox.core.gatt

import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 多位收集者共享一个 CCCD。首次启用的成败必须在后续收集者判断是否已订阅之前确定。 */
internal class GattSubscriptions(
    private val configure: suspend (Attribute, Boolean) -> Unit,
    private val onDisableFailure: (Exception) -> Unit,
) {
    private val changes = Mutex()
    private val listeners = mutableMapOf<Attribute, MutableSet<SendChannel<ByteArray>>>()
    private var closedReason: String? = null

    /** [onActive] 在外设确认启用后（或已由前一位收集者启用时）调用一次，页面据此把开关从「正在订阅」切到「已订阅」。 */
    fun values(target: Attribute, onActive: () -> Unit = {}): Flow<ByteArray> = callbackFlow {
        changes.withLock {
            val first = synchronized(listeners) {
                closedReason?.let { throw IOException(it) }
                val group = listeners.getOrPut(target) { mutableSetOf() }
                group.add(channel)
                group.size == 1
            }
            if (first) {
                try {
                    // 外设可能先发送首值，再确认 CCCD。first() 的取消要等这次有超时的写入结束，再正常停用。
                    withContext(NonCancellable) { configure(target, true) }
                } catch (failure: Exception) {
                    // 本次启用未成功，下一位收集者必须自行启用，也无需写入停用值。
                    remove(target, channel)
                    throw failure
                }
            }
        }
        onActive()
        try {
            awaitClose()
        } finally {
            withContext(NonCancellable) {
                changes.withLock {
                    if (remove(target, channel)) {
                        try {
                            configure(target, false)
                        } catch (failure: Exception) {
                            onDisableFailure(failure)
                        }
                    }
                }
            }
        }
    }

    /** 返回本次是否移除了该特征的最后一位收集者。 */
    private fun remove(target: Attribute, channel: SendChannel<ByteArray>): Boolean = synchronized(listeners) {
        val group = listeners[target] ?: return false
        if (!group.remove(channel) || group.isNotEmpty()) return false
        listeners.remove(target)
        true
    }

    fun changed(target: Attribute, value: ByteArray) {
        val channels = synchronized(listeners) { listeners[target]?.toList().orEmpty() }
        for (channel in channels) {
            val sent = channel.trySend(value.copyOf())
            if (sent.isFailure && !sent.isClosed) channel.close(IOException("特征通知过快，接收缓冲已满"))
        }
    }

    fun close(reason: String) {
        val channels = synchronized(listeners) {
            closedReason = reason
            listeners.values.flatten().also { listeners.clear() }
        }
        channels.forEach { it.close(IOException(reason)) }
    }
}
