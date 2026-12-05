package dev.toolbox.core.nfc.hce

/** NDEF 标签应用的应用标识（NFC Forum Type 4 Tag，映射版本 2.0）。 */
val NDEF_AID: ByteArray = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)

/**
 * 能容纳的最大 NDEF 文件（含开头两字节的长度），和 [CC_FILE] 里写的上限一致。
 * NDEF 消息本身最多比它少两个字节。
 */
const val NDEF_FILE_MAX_BYTES = 2048

/** NDEF 消息的上限：文件上限减去两字节的长度。 */
const val NDEF_MESSAGE_MAX_BYTES = NDEF_FILE_MAX_BYTES - 2

/**
 * 能力容器文件（文件号 E103），固定 15 字节：映射版本 2.0；单次最多读 59、写 52 字节（各家 HCE 示例通用的保守值）；
 * NDEF 文件号 E104，最大 2048 字节，可读、不可写。
 */
internal val CC_FILE: ByteArray = byteArrayOf(
    0x00, 0x0F, 0x20, 0x00, 0x3B, 0x00, 0x34,
    0x04, 0x06, 0xE1.toByte(), 0x04, 0x08, 0x00, 0x00, 0xFF.toByte(),
)

private const val SW_OK = 0x9000
private const val SW_WRONG_LENGTH = 0x6700
private const val SW_SECURITY = 0x6982
private const val SW_CONDITIONS = 0x6985
private const val SW_NO_CURRENT_EF = 0x6986
private const val SW_NOT_FOUND = 0x6A82
private const val SW_WRONG_P1P2 = 0x6A86
private const val SW_WRONG_OFFSET = 0x6B00
private const val SW_INS_NOT_SUPPORTED = 0x6D00
private const val SW_CLA_NOT_SUPPORTED = 0x6E00

private const val INS_SELECT = 0xA4
private const val INS_READ_BINARY = 0xB0
private const val INS_UPDATE_BINARY = 0xD6

/** 只有状态字的应答。 */
internal fun statusWord(sw: Int): ByteArray = byteArrayOf((sw ushr 8).toByte(), sw.toByte())

/** 读卡器选不到本应用时的应答（找不到文件或应用）。 */
internal fun notFound(): ByteArray = statusWord(SW_NOT_FOUND)

/**
 * 一张只读的 NFC Forum Type 4 标签的应答机，纯内存操作，不依赖 Android。
 *
 * 只认选应用、选文件、读二进制三种指令；写一律拒绝。[ndefFile] 是 NDEF 文件的全部内容
 * （两字节大端长度 + NDEF 消息）。读卡方在同一次靠近（两次 [reset] 之间）读到 NDEF 文件末尾时调一次 [onRead]，
 * 重复读不重复计。线程上由调用方保证串行（系统在主线程上逐条送指令）。
 */
class Type4TagEmulator(private val ndefFile: ByteArray, private val onRead: () -> Unit) {

    private enum class File { NONE, CC, NDEF }

    private var appSelected = false
    private var current = File.NONE
    private var counted = false

    init {
        require(ndefFile.size in 2..NDEF_FILE_MAX_BYTES) { "NDEF file size out of range" }
    }

    /** 处理一条指令，返回应答（数据 + 两字节状态字）。 */
    fun process(apdu: ByteArray): ByteArray {
        if (apdu.size < 4) return statusWord(SW_WRONG_LENGTH)
        if (apdu[0].toInt() != 0x00) return statusWord(SW_CLA_NOT_SUPPORTED)
        return when (apdu[1].toInt() and 0xFF) {
            INS_SELECT -> select(apdu)
            INS_READ_BINARY -> read(apdu)
            INS_UPDATE_BINARY -> statusWord(SW_SECURITY)
            else -> statusWord(SW_INS_NOT_SUPPORTED)
        }
    }

    /** 链路断开（对方拿开、换了应用）：清掉选中状态，下一次靠近重新计数。 */
    fun reset() {
        appSelected = false
        current = File.NONE
        counted = false
    }

    private fun select(apdu: ByteArray): ByteArray {
        // 选择指令必须带数据：Lc + 数据，后面最多再跟一个 Le
        if (apdu.size < 5) return statusWord(SW_WRONG_LENGTH)
        val lc = apdu[4].toInt() and 0xFF
        if (apdu.size != 5 + lc && apdu.size != 6 + lc) return statusWord(SW_WRONG_LENGTH)
        val data = apdu.copyOfRange(5, 5 + lc)
        return when (apdu[2].toInt() and 0xFF) {
            0x04 -> if (data.contentEquals(NDEF_AID)) {
                appSelected = true
                current = File.NONE
                statusWord(SW_OK)
            } else {
                appSelected = false
                current = File.NONE
                statusWord(SW_NOT_FOUND)
            }
            0x00 -> when {
                !appSelected -> statusWord(SW_CONDITIONS)
                data.isFileId(0xE1, 0x03) -> {
                    current = File.CC
                    statusWord(SW_OK)
                }
                data.isFileId(0xE1, 0x04) -> {
                    current = File.NDEF
                    statusWord(SW_OK)
                }
                else -> statusWord(SW_NOT_FOUND)
            }
            else -> statusWord(SW_WRONG_P1P2)
        }
    }

    private fun read(apdu: ByteArray): ByteArray {
        val file = when (current) {
            File.NONE -> return statusWord(SW_NO_CURRENT_EF)
            File.CC -> CC_FILE
            File.NDEF -> ndefFile
        }
        val offset = (apdu[2].toInt() and 0xFF) * 256 + (apdu[3].toInt() and 0xFF)
        if (offset > file.size) return statusWord(SW_WRONG_OFFSET)
        // Le 没有或为 0 时按 256 算
        val le = if (apdu.size >= 5) (apdu[4].toInt() and 0xFF).takeIf { it != 0 } ?: 256 else 256
        val count = minOf(le, file.size - offset)
        if (current == File.NDEF && count > 0 && offset + count == file.size && !counted) {
            counted = true
            onRead()
        }
        return file.copyOfRange(offset, offset + count) + statusWord(SW_OK)
    }

    private fun ByteArray.isFileId(hi: Int, lo: Int): Boolean =
        size == 2 && (this[0].toInt() and 0xFF) == hi && (this[1].toInt() and 0xFF) == lo
}
