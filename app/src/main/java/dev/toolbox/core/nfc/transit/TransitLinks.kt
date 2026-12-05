package dev.toolbox.core.nfc.transit

/** 一次阻塞式 APDU 交换。响应包含末尾的两个状态字节。 */
fun interface ApduTransport {
    fun transceive(command: ByteArray): ByteArray
}

/** FeliCa 的一次收发。帧含开头的长度字节（把自己也算进去），不含同步码和校验（系统自己加）。 */
fun interface FelicaTransport {
    fun transceive(frame: ByteArray): ByteArray
}

/**
 * 一条 DESFire 命令：命令码加参数。「还有后续帧」已经接好，[DesfireReply.status] 是最后一帧的状态码。
 * 通信断了抛 [CardLostException]。
 */
fun interface DesfireTransport {
    fun command(code: Int, params: ByteArray): DesfireReply
}

/**
 * 一条 DESFire 命令的应答。[status] 是 DESFire 自己的状态码（00 成功、A0 没有这个应用……），
 * [data] 是各帧的数据按顺序接起来；[status] 不是 00 时 [data] 只是出错之前收到的部分。
 */
class DesfireReply(val status: Int, val data: ByteArray)

/** 卡是按哪种射频技术被发现的。一个标签对象只对应一种。 */
enum class TransitTech { ISO_DEP_A, ISO_DEP_B, FELICA }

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

/** 收发 FeliCa 帧的通道。[transceive] 的通信错误原样抛出，由调用方包装。 */
interface FelicaLink : FelicaTransport, CardLink {
    /** 发现标签时的 IDm，8 字节。 */
    val idm: ByteArray

    /** 发现标签时系统给的那一个系统码；系统没给时为 null。 */
    val systemCode: Int?
}

/** 一张贴上来的卡，交通卡这一侧看到的样子。 */
interface TransitTag {
    val techs: Set<TransitTech>

    /** 没有 IsoDep、连不上时为 null。 */
    fun openApdu(): ApduLink?

    /** 没有 NfcF、连不上时为 null。 */
    fun openFelica(): FelicaLink?
}

/**
 * 和卡的通信断了。只带原因的类名，不带原因本身：系统异常的消息里可能有命令或应答的字节，卡里的数据不进异常。
 */
class CardLostException(cause: Exception?) : Exception(cause?.javaClass?.simpleName)
