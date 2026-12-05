package dev.toolbox.core.nfc.apdu

import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** 一条命令的应答：[data] 是去掉末尾状态字的数据（61xx 续取的已经接上），[sw] 是最后的状态字。 */
class ApduReply(val data: ByteArray, val sw: Int) {
    val ok: Boolean get() = sw == SW_OK
}

/** 和卡的通信断了（卡移开、系统收回了标签、应答残缺）。只带原因的类型，不带命令或应答的内容。 */
class ApduLostException(cause: Exception) : Exception(cause.javaClass.simpleName, cause)

const val SW_OK = 0x9000

/**
 * 发一条短 APDU，处理两种「再来一次」：61xx 用 GET RESPONSE 把剩下的数据接上，6Cxx 按卡给的长度重发。
 * 最多来回 8 轮；通信异常（取消除外）、应答不足两字节、轮数用完都抛 [ApduLostException]。
 */
fun ApduTransport.send(command: ByteArray): ApduReply {
    var request = command
    val data = ByteArrayOutputStream()
    repeat(MAX_ROUNDS) {
        val bytes = try {
            transceive(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ApduLostException(failure)
        }
        if (bytes.size < 2) throw ApduLostException(IOException("short response"))
        val end = bytes.size - 2
        val sw1 = bytes[end].toInt() and 0xFF
        val sw2 = bytes[end + 1]
        when (sw1) {
            0x6C -> request = request.copyOf().also { it[it.lastIndex] = sw2 }
            0x61 -> {
                data.write(bytes, 0, end)
                request = byteArrayOf(0, 0xC0.toByte(), 0, 0, sw2)
            }
            else -> {
                data.write(bytes, 0, end)
                return ApduReply(data.toByteArray(), (sw1 shl 8) or (sw2.toInt() and 0xFF))
            }
        }
    }
    throw ApduLostException(IOException("too many continuation rounds"))
}

private const val MAX_ROUNDS = 8

/** 状态字的四位十六进制写法（「6985」）。 */
fun swHex(sw: Int): String = (sw and 0xFFFF).toString(16).uppercase().padStart(4, '0')
