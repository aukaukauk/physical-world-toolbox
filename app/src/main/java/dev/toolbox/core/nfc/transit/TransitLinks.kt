package dev.toolbox.core.nfc.transit

/** 一次阻塞式 APDU 交换。响应包含末尾的两个状态字节。 */
fun interface ApduTransport {
    fun transceive(command: ByteArray): ByteArray
}

/** 卡是按哪种射频技术被发现的。一个标签对象只对应一种。 */
enum class TransitTech { ISO_DEP_A, ISO_DEP_B }

/** 一条已经连上的通道。 */
interface CardLink {
    /** 断开再连：卡回到刚上电的状态。卡已经移开时返回 false。 */
    fun reconnect(): Boolean

    fun setTimeout(millis: Int)

    /** 不抛异常。 */
    fun close()
}

/** 收发 APDU 的通道。[transceive] 的通信错误原样抛出，由调用方包装。 */
interface ApduLink : ApduTransport, CardLink

/** 一张贴上来的卡，交通卡这一侧看到的样子。 */
interface TransitTag {
    val techs: Set<TransitTech>

    /** 没有 IsoDep、连不上时为 null。 */
    fun openApdu(): ApduLink?
}

/**
 * 和卡的通信断了。只带原因的类名，不带原因本身：系统异常的消息里可能有命令或应答的字节，卡里的数据不进异常。
 */
class CardLostException(cause: Exception?) : Exception(cause?.javaClass?.simpleName)
