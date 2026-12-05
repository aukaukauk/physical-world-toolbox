package dev.toolbox.core.nfc.transit

/** 一次阻塞式 APDU 交换。响应包含末尾的两个状态字节。 */
fun interface ApduTransport {
    fun transceive(command: ByteArray): ByteArray
}

/** 卡是按哪种射频技术被发现的。一个标签对象只对应一种。 */
enum class TransitTech { ISO_DEP_A, ISO_DEP_B }
