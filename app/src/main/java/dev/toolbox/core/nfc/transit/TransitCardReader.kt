package dev.toolbox.core.nfc.transit

import java.io.ByteArrayOutputStream
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CancellationException

/** 一次阻塞式 APDU 交换。响应包含末尾的两个状态字节。 */
fun interface ApduTransport {
    fun transceive(command: ByteArray): ByteArray
}

enum class TransitScheme { T_UNION }

/**
 * 卡号保留完整数字，金额均以分为单位，时间使用卡内的本地时间。
 *
 * @property balanceFen 余额；有透支时为负。实际余额为 0、卡片又不回答透支查询时就是 0（没有透支信息，不是查到没透支）。
 * @property transactionsError 交易记录没读全时的原因（[transactions] 只有出错之前读到的那几条）；读全了为 null。
 */
data class TransitCard(
    val scheme: TransitScheme,
    val cardNumber: String,
    val balanceFen: Long,
    val validFrom: LocalDate?,
    val validUntil: LocalDate?,
    val transactions: List<TransitTransaction>,
    val transactionsError: String? = null,
)

/** [amountFen] 是记录内的无符号金额，[kind] 表示交易类型。 */
data class TransitTransaction(
    val time: LocalDateTime?,
    val amountFen: Long,
    val kind: Kind,
    val terminal: String?,
) {
    enum class Kind { PURCHASE, RECHARGE, OTHER }
}

sealed interface TransitResult {
    data class Success(val card: TransitCard) : TransitResult
    data object NotTransitCard : TransitResult
    data class Failed(val reason: String) : TransitResult
}

object TransitCardReader {
    /** 按 JT/T 978.2 读取交通联合电子钱包。阻塞调用，调用方负责通道的连接和关闭。 */
    fun read(transport: ApduTransport): TransitResult {
        return try {
            readWallet(transport)
        } catch (failure: ReadFailure) {
            TransitResult.Failed(failure.reason)
        }
    }

    private fun readWallet(transport: ApduTransport): TransitResult {
        val select = transport.exchange("选择交通联合应用", "00A4040008A00000063201010500".hexToByteArray())
        if (select.status == 0x6A82) return TransitResult.NotTransitCard
        select.dataOrThrow()

        val balance = transport.readBalance()
        val info = transport.exchange("读取公共应用信息", "00B095001E".hexToByteArray()).dataOrThrow(30)
        val pan = info.toHexString(10, 20)
        // 公共文件通常左补一个 0，压缩数字型卡号也可在右端用 F 补齐。
        val number = if (pan.endsWith('f')) pan.trimEnd('f') else pan.removePrefix("0")
        if (number.length !in 16..19 || !number.all { it in '0'..'9' }) {
            throw ReadFailure("读取公共应用信息失败，卡号格式错误")
        }
        val transactions = mutableListOf<TransitTransaction>()
        val transactionsError = try {
            transport.readTransactions(transactions)
            null
        } catch (failure: ReadFailure) {
            // 余额、卡号已经读到了：保留它们和出错之前的记录，只标出记录没读全
            failure.reason
        }
        return TransitResult.Success(
            TransitCard(
                scheme = TransitScheme.T_UNION,
                cardNumber = number,
                balanceFen = balance,
                validFrom = info.dateAt(20),
                validUntil = info.dateAt(24),
                transactions = transactions.toList(),
                transactionsError = transactionsError,
            ),
        )
    }

    private fun ApduTransport.readBalance(): Long {
        val wallet = exchange("读取钱包余额", "805C000204".hexToByteArray()).dataOrThrow(4)
        val balance = wallet.uint32At(0).toInt().toLong()
        if (balance != 0L) return balance
        // 分开维护实际余额和已透支金额的卡，实际余额为零时仍可能有欠款。
        // 很多卡不支持这条查询（回 6A86、6D00 等）：当作没有透支信息，余额就是读到的 0。通信断了照常报错。
        val debt = exchange("读取已透支金额", "805C020204".hexToByteArray())
        if (debt.status != 0x9000 || debt.data.size != 4) return balance
        return -debt.data.uint32At(0)
    }

    /** 按卡内顺序把记录加进 [into]；中途出错抛 [ReadFailure]，已经加进去的留着。 */
    private fun ApduTransport.readTransactions(into: MutableList<TransitTransaction>) {
        // 循环文件 0x18 有十条记录，其中记录 1 最新。按卡内顺序保留无时间的记录。
        for (recordNumber in 1..10) {
            val command = byteArrayOf(0, 0xB2.toByte(), recordNumber.toByte(), 0xC4.toByte(), 0)
            val reply = exchange("读取第 $recordNumber 条交易记录", command)
            if (reply.status == 0x6A83) break
            val record = reply.dataOrThrow(23)
            if (record.all { it == 0.toByte() } || record.all { it == 0xFF.toByte() }) break
            val kind = when (record[9].toInt()) {
                0x02 -> TransitTransaction.Kind.RECHARGE
                0x06, 0x09 -> TransitTransaction.Kind.PURCHASE
                else -> TransitTransaction.Kind.OTHER
            }
            val terminal = record.toHexString(10, 16).uppercase()
            into.add(
                TransitTransaction(
                    time = record.dateTimeAt(16),
                    amountFen = record.uint32At(5),
                    kind = kind,
                    terminal = terminal.takeUnless { it == "000000000000" || it == "FFFFFFFFFFFF" },
                ),
            )
        }
    }
}

private class ReadFailure(val reason: String) : Exception(reason)

private data class Reply(val step: String, val data: ByteArray, val status: Int) {
    fun dataOrThrow(size: Int? = null): ByteArray {
        if (status != 0x9000) {
            val sw = status.toString(16).uppercase().padStart(4, '0')
            throw ReadFailure("${step}失败，状态字 $sw")
        }
        if (size != null && data.size != size) {
            throw ReadFailure("${step}失败，应有 $size 字节，收到 ${data.size} 字节")
        }
        return data
    }
}

private fun ApduTransport.exchange(step: String, command: ByteArray): Reply {
    var request = command
    val data = ByteArrayOutputStream()
    // 所有命令均为短 APDU。6Cxx 给出正确的 Le，61xx 表示还需 GET RESPONSE。
    repeat(8) {
        val bytes = try {
            transceive(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw ReadFailure("${step}失败，无法与卡片通信（${failure.javaClass.simpleName}）")
        }
        if (bytes.size !in 2..258) throw ReadFailure("${step}失败，响应长度无效")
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
                return Reply(step, data.toByteArray(), (sw1 shl 8) or (sw2.toInt() and 0xFF))
            }
        }
    }
    throw ReadFailure("${step}失败，卡片反复要求继续应答")
}

private fun ByteArray.uint32At(offset: Int): Long {
    var value = 0L
    for (i in offset until offset + 4) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

private fun ByteArray.bcdAt(offset: Int): Int {
    val value = this[offset].toInt() and 0xFF
    val tens = value ushr 4
    val ones = value and 15
    return if (tens <= 9 && ones <= 9) tens * 10 + ones else -1
}

private fun ByteArray.dateAt(offset: Int): LocalDate? {
    val century = bcdAt(offset)
    val year = bcdAt(offset + 1)
    if (century <= 0 || year < 0) return null
    return try {
        LocalDate.of(century * 100 + year, bcdAt(offset + 2), bcdAt(offset + 3))
    } catch (_: DateTimeException) {
        null
    }
}

private fun ByteArray.dateTimeAt(offset: Int): LocalDateTime? {
    val date = dateAt(offset) ?: return null
    return try {
        date.atTime(bcdAt(offset + 4), bcdAt(offset + 5), bcdAt(offset + 6))
    } catch (_: DateTimeException) {
        null
    }
}
