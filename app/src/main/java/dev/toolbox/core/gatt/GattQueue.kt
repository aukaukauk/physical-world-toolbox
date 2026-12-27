package dev.toolbox.core.gatt

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

sealed interface GattConnectionState {
    data object Connecting : GattConnectionState

    /** 链路已建立，正在发现服务（在 [Connecting] 和 [Connected] 之间）。 */
    data object Discovering : GattConnectionState
    data object Connected : GattConnectionState
    data class Disconnected(val status: Int?, val reason: String?) : GattConnectionState
}

/** 外设或协议栈回复了非 0 的状态码。消息与 [statusReason] 相同，调用方可按 [status] 分类显示。 */
class GattStatusException(val status: Int) : IOException(statusReason(status))

/** @property instance 系统给的实例号：同一个服务里有几个相同 UUID 的特征时靠它分。 */
data class GattCharacteristicInfo(val uuid: UUID, val properties: Int, val descriptors: List<UUID>, val instance: Int? = null) {
    val canRead: Boolean get() = properties and 0x02 != 0
    val canWrite: Boolean get() = properties and 0x08 != 0
    val canWriteNoResponse: Boolean get() = properties and 0x04 != 0
    val canNotify: Boolean get() = properties and 0x10 != 0
    val canIndicate: Boolean get() = properties and 0x20 != 0
}

data class GattServiceInfo(val uuid: UUID, val primary: Boolean, val characteristics: List<GattCharacteristicInfo>)

fun gattPermissions(sdkInt: Int): List<String> =
    if (sdkInt >= 31) listOf("android.permission.BLUETOOTH_CONNECT") else emptyList()

internal data class Attribute(val service: UUID, val characteristic: UUID, val instance: Int = 0)
internal enum class GattAction { CONNECT, DISCOVER, READ, WRITE, CCCD, MTU, RSSI, DESCRIPTOR_READ }
internal data class GattOperation(val action: GattAction, val attribute: Attribute? = null, val descriptor: UUID? = null)
internal data class GattReply(val status: Int, val value: ByteArray = byteArrayOf(), val mtu: Int = 0, val rssi: Int = 0)

/** Core Vol 3, Part G §3.3.3.3。两种方式都可用时选通知。 */
internal fun cccdValue(properties: Int, enable: Boolean): ByteArray = when {
    !enable -> byteArrayOf(0, 0)
    properties and 0x10 != 0 -> byteArrayOf(1, 0)
    properties and 0x20 != 0 -> byteArrayOf(2, 0)
    else -> throw IllegalArgumentException("特征不支持通知或指示")
}

internal fun statusReason(status: Int): String = when (status) {
    2 -> "外设禁止读取"
    3 -> "外设禁止写入"
    5 -> "身份验证不足，可能需要配对"
    8 -> "连接超时或授权不足"
    13 -> "属性值长度无效"
    15 -> "链路加密不足"
    19 -> "外设已断开连接"
    22 -> "本机已断开连接"
    133 -> "蓝牙协议栈连接或通信失败"
    else -> "蓝牙操作失败"
} + "（状态码 $status）"

/**
 * 只允许一个已发出、待回调的请求。等待队列时取消不会干扰正在传输的操作。
 * 已发出后超时或取消必须释放整条连接，否则同一特征的迟到回调无法与下次操作区分。
 */
internal class GattQueue(private val abandon: () -> Unit) {
    private val serial = Mutex()
    private var closed: String? = null
    private var pending: Pair<GattOperation, CompletableDeferred<GattReply>>? = null

    suspend fun execute(operation: GattOperation, timeoutMs: Long = 5000, start: () -> Boolean): GattReply =
        serial.withLock {
            val result = CompletableDeferred<GattReply>()
            synchronized(this) {
                closed?.let { throw IOException(it) }
                pending = operation to result
            }
            try {
                if (!start()) throw IOException("系统未接受 GATT 请求（${operation.action}）")
                val reply = withTimeout(timeoutMs) { result.await() }
                if (reply.status != 0) throw GattStatusException(reply.status)
                reply
            } catch (cancelled: CancellationException) {
                close("GATT 请求已取消或超时")
                abandon()
                throw cancelled
            } finally {
                synchronized(this) { pending = null }
            }
        }

    fun complete(operation: GattOperation, reply: GattReply) {
        val result = synchronized(this) { pending?.takeIf { it.first == operation }?.second }
        result?.complete(reply)
    }

    fun close(reason: String) {
        val result = synchronized(this) {
            closed = reason
            pending?.second
        }
        result?.completeExceptionally(IOException(reason))
    }
}
