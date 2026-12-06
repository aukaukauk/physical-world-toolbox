package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.io.ByteArrayOutputStream

/*
 * MIFARE DESFire 的几条只读命令，一律包装成 ISO 7816-4 的 APDU 发：`90 <命令码> 00 00 [Lc 参数] 00`，
 * 应答是「数据 + 91 + 状态码」。卡在一次激活里由第一条命令定下帧格式，前面发过的标准 SELECT 也是 7816-4 的格式，
 * 所以全程只用包装这一种写法，不用原生帧。不发任何认证或写命令：文件要认证时卡回 9D 或 AE，如实记成被拒绝。
 */

/** 成功。 */
internal const val DESFIRE_OK = 0x00

/** 卡上没有要选的应用。 */
internal const val DESFIRE_NO_SUCH_APPLICATION = 0xA0

/** 后面还有数据，要发「取下一帧」接着取。 */
internal const val DESFIRE_ADDITIONAL_FRAME = 0xAF

private const val CMD_SELECT_APPLICATION = 0x5A
private const val CMD_READ_DATA = 0xBD
private const val CMD_READ_RECORDS = 0xBB
private const val CMD_GET_FILE_SETTINGS = 0xF5

/** 包装后应答状态字的高字节。 */
private const val SW1_DESFIRE = 0x91

/**
 * 「取下一帧」最多发这么多次。一帧最多 59 字节数据，要读的文件最大约 9 帧；再多就当成通信出了问题，
 * 不跟着一张一直回「还有」的卡耗下去。
 */
internal const val DESFIRE_MAX_CONTINUATIONS = 32

/** 应答末尾不是 91 xx：这张卡不是 DESFire，或者不认这种包装。[sw] 是卡回的两个状态字节。 */
internal class NotDesfireException(val sw: Int) : Exception()

/** DESFire 的状态码放进 [TransitGap.sw] 的写法：和卡回的两个状态字节一样，0x9100 加状态码。 */
internal fun desfireSw(status: Int): Int = (SW1_DESFIRE shl 8) or (status and 0xFF)

/**
 * 把 DESFire 命令包装成 APDU、用 [send] 发出去、把后续帧接起来。
 *
 * 状态码是 AF 就发「取下一帧」接着取，最多 [DESFIRE_MAX_CONTINUATIONS] 次，超过按通信断了处理；
 * 中途出现 00、AF 以外的状态码时就此返回它，不再接着取。应答的状态字高字节不是 91 时抛 [NotDesfireException]；
 * 通信断了（[send] 抛 [ApduLostException]）换成 [CardLostException]。
 */
internal class WrappedDesfire(private val apdu: ApduTransport) : DesfireTransport {
    override fun command(code: Int, params: ByteArray): DesfireReply {
        val data = ByteArrayOutputStream()
        var request = wrap(code, params)
        var continuations = 0
        while (true) {
            val reply = try {
                apdu.send(request)
            } catch (lost: ApduLostException) {
                throw CardLostException(lost)
            }
            if (reply.sw ushr 8 != SW1_DESFIRE) throw NotDesfireException(reply.sw)
            data.write(reply.data)
            val status = reply.sw and 0xFF
            if (status != DESFIRE_ADDITIONAL_FRAME) return DesfireReply(status, data.toByteArray())
            if (++continuations > DESFIRE_MAX_CONTINUATIONS) throw CardLostException(null)
            request = wrap(DESFIRE_ADDITIONAL_FRAME, ByteArray(0))
        }
    }

    /** 没有参数：`90 <码> 00 00 00`；有参数：`90 <码> 00 00 <参数长度> <参数> 00`。末尾的 00 是 Le。 */
    private fun wrap(code: Int, params: ByteArray): ByteArray {
        require(params.size <= 0xFF)
        if (params.isEmpty()) return byteArrayOf(0x90.toByte(), code.toByte(), 0, 0, 0)
        return byteArrayOf(0x90.toByte(), code.toByte(), 0, 0, params.size.toByte()) + params + byteArrayOf(0)
    }
}

/** 选应用。[aid] 是 3 字节应用号，按线上的顺序。返回状态码：00 选中，A0 卡上没有这个应用。不需要认证。 */
internal fun DesfireTransport.selectApplication(aid: ByteArray): Int {
    require(aid.size == 3)
    return command(CMD_SELECT_APPLICATION, aid).status
}

/** 读一个数据文件（标准文件、备份文件都用它），从头读到尾。 */
internal fun DesfireTransport.readData(file: Int): DesfireReply = command(CMD_READ_DATA, wholeFile(file))

/** 读一个记录文件的全部记录，首尾相接，最旧的在前。 */
internal fun DesfireTransport.readRecords(file: Int): DesfireReply = command(CMD_READ_RECORDS, wholeFile(file))

/** 文件类型：标准数据文件。 */
internal const val DESFIRE_STANDARD_FILE = 0x00

/** 文件类型：备份数据文件。 */
internal const val DESFIRE_BACKUP_FILE = 0x01

/** 文件类型：线性记录文件。 */
internal const val DESFIRE_LINEAR_RECORD_FILE = 0x03

/** 文件类型：循环记录文件。 */
internal const val DESFIRE_CYCLIC_RECORD_FILE = 0x04

/** 记录文件的设置里，当前记录数从这个偏移起，3 字节，低字节在前。 */
private const val SETTINGS_RECORD_COUNT_OFFSET = 10

/**
 * 取文件设置得到的、这里用得上的两项。
 *
 * [type]：00 标准、01 备份、02 数值、03 线性记录、04 循环记录。
 * [recordCount]：记录文件里现在有几条记录；不是记录文件、或者应答不够长时为 null。
 */
internal class DesfireFileSettings(val type: Int, val recordCount: Int?)

/** 文件设置。取不到（要认证、文件不存在……）为 null。 */
internal fun DesfireTransport.fileSettings(file: Int): DesfireFileSettings? {
    val reply = command(CMD_GET_FILE_SETTINGS, byteArrayOf(file.toByte()))
    val data = reply.data
    if (reply.status != DESFIRE_OK || data.isEmpty()) return null
    val type = data[0].toInt() and 0xFF
    val isRecordFile = type == DESFIRE_LINEAR_RECORD_FILE || type == DESFIRE_CYCLIC_RECORD_FILE
    val recordCount = if (isRecordFile && data.size >= SETTINGS_RECORD_COUNT_OFFSET + 3) {
        (0 until 3).sumOf { (data[SETTINGS_RECORD_COUNT_OFFSET + it].toInt() and 0xFF) shl (8 * it) }
    } else {
        null
    }
    return DesfireFileSettings(type, recordCount)
}

/** 文件号，偏移 0（3 字节），长度 0（3 字节，表示读到末尾 / 全部记录）。多字节参数是低字节在前。 */
private fun wholeFile(file: Int): ByteArray = byteArrayOf(file.toByte(), 0, 0, 0, 0, 0, 0)

/** 一种按应用号认的 DESFire 卡：选中它的应用以后，怎么读下去。 */
internal interface DesfireCardReader {
    val scheme: TransitScheme

    /** 应用号，3 字节，按线上的顺序。 */
    val application: ByteArray

    /**
     * 已经选中了这个应用，接着读完。阻塞调用；通信断了不抛异常，按读到多少记在结果里。
     * [outOfTime] 在开始读新的一部分之前看。返回 [TransitResult.Success]、[TransitResult.Lost] 或 [TransitResult.Failed]。
     */
    fun read(desfire: DesfireTransport, outOfTime: () -> Boolean = { false }): TransitResult
}
