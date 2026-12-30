package dev.toolbox.core.nfc

import java.io.ByteArrayOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** NDEF 记录的逻辑内容。分块在读取时合并，类型、标识和载荷均保留原始字节。 */
data class NdefRecordData(val tnf: Int, val type: ByteArray, val id: ByteArray, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is NdefRecordData && tnf == other.tnf && type.contentEquals(other.type) &&
            id.contentEquals(other.id) && payload.contentEquals(other.payload)

    override fun hashCode(): Int =
        ((tnf * 31 + type.contentHashCode()) * 31 + id.contentHashCode()) * 31 + payload.contentHashCode()
}

/** 消息头、字段长度或分块顺序不符合 NDEF 格式。 */
class NdefFormatException(message: String) : IllegalArgumentException(message)

private const val MB = 0x80
private const val ME = 0x40
private const val CF = 0x20
private const val SR = 0x10
private const val IL = 0x08

private fun checkFormat(condition: Boolean, message: String) {
    if (!condition) throw NdefFormatException(message)
}

private fun checkFields(tnf: Int, typeLength: Int, idLength: Int, payloadLength: Long) {
    when (tnf) {
        0 -> checkFormat(typeLength == 0 && idLength == 0 && payloadLength == 0L, "空记录不能携带字段")
        in 1..4 -> checkFormat(typeLength > 0, "记录缺少类型")
        5, 7 -> checkFormat(typeLength == 0, "未知类型记录的类型字段应为空")
        else -> throw NdefFormatException("逻辑记录的 TNF 无效")
    }
}

private data class PhysicalRecord(val flags: Int, val data: NdefRecordData)

/** 按无符号数读取四字节长度，先核对剩余字节，再按声明长度分配内存。 */
private fun ByteBuffer.readPhysicalRecord(first: Boolean, continuation: Boolean): PhysicalRecord {
    val flags = get().toInt() and 0xff
    val tnf = flags and 7
    val typeLength = get().toInt() and 0xff
    val payloadLength = if (flags and SR != 0) (get().toInt() and 0xff).toLong() else int.toLong() and 0xffffffffL
    val idLength = if (flags and IL != 0) get().toInt() and 0xff else 0
    checkFormat((flags and MB != 0) == first, "记录的消息起始标志有误")
    checkFormat(flags and CF == 0 || flags and ME == 0, "未结束的分块不能结束消息")
    if (continuation) {
        checkFormat(tnf == 6 && typeLength == 0 && flags and IL == 0, "续块的类型或标识标志有误")
    } else {
        checkFields(tnf, typeLength, idLength, payloadLength)
        checkFormat(tnf != 0 || flags and CF == 0, "空记录不能分块")
    }
    checkFormat(typeLength + idLength + payloadLength <= remaining(), "记录长度超过消息边界")
    val type = ByteArray(typeLength).also { get(it) }
    val id = ByteArray(idLength).also { get(it) }
    val payload = ByteArray(payloadLength.toInt()).also { get(it) }
    return PhysicalRecord(flags, NdefRecordData(tnf, type, id, payload))
}

/** 读取恰好一条完整消息。NFC Forum NDEF 1.0 §2.3.3、§3.2。 */
fun parseNdefMessage(bytes: ByteArray): List<NdefRecordData> {
    val buffer = ByteBuffer.wrap(bytes)
    val records = mutableListOf<NdefRecordData>()
    try {
        do {
            var chunk = buffer.readPhysicalRecord(first = records.isEmpty(), continuation = false)
            val first = chunk.data
            if (chunk.flags and CF == 0) {
                records.add(first)
            } else {
                val payload = ByteArrayOutputStream()
                payload.write(first.payload)
                do {
                    chunk = buffer.readPhysicalRecord(first = false, continuation = true)
                    payload.write(chunk.data.payload)
                } while (chunk.flags and CF != 0)
                records.add(first.copy(payload = payload.toByteArray()))
            }
        } while (chunk.flags and ME == 0)
    } catch (_: BufferUnderflowException) {
        throw NdefFormatException("记录头或消息结尾不完整")
    }
    checkFormat(!buffer.hasRemaining(), "消息结束标志后仍有数据")
    return records
}

/** 核对写标签与原始编码共用的约束，直接给出编码后的字节数。 */
internal fun validateNdefRecords(records: List<NdefRecordData>): Int {
    var bytes = 0L
    checkFormat(records.isNotEmpty(), "NDEF 消息至少需要一条记录")
    for ((tnf, type, id, payload) in records) {
        checkFormat(tnf != 7, "编码不能使用保留的 TNF")
        checkFormat(type.size <= 255 && id.size <= 255, "类型或标识超过 255 字节")
        checkFields(tnf, type.size, id.size, payload.size.toLong())
        // 标志和类型长度各一字节，载荷长度一或四字节，有标识时再加一个长度字节。
        bytes += 2L + type.size + payload.size + (if (payload.size <= 255) 1 else 4)
        if (id.isNotEmpty()) bytes += 1 + id.size
    }
    checkFormat(bytes <= Int.MAX_VALUE, "消息过大")
    return bytes.toInt()
}

/** 编码为一条完整消息，载荷在 255 字节以内时使用短记录，无标识时省略标识长度。 */
fun encodeNdefMessage(records: List<NdefRecordData>): ByteArray = encode(records, file = false)

/** 模拟标签文件以两字节大端长度开头，直接与消息一起写入。 */
internal fun encodeNdefFile(records: List<NdefRecordData>): ByteArray = encode(records, file = true)

private fun encode(records: List<NdefRecordData>, file: Boolean): ByteArray {
    val size = validateNdefRecords(records)
    checkFormat(!file || size <= 65535, "消息长度超出两字节范围")
    val output = ByteArray(if (file) size + 2 else size)
    var at = 0
    if (file) {
        output[at++] = (size ushr 8).toByte()
        output[at++] = size.toByte()
    }
    records.forEachIndexed { index, record ->
        val (tnf, type, id, payload) = record
        var flags = tnf
        if (index == 0) flags = flags or MB
        if (index == records.lastIndex) flags = flags or ME
        if (payload.size <= 255) flags = flags or SR
        if (id.isNotEmpty()) flags = flags or IL
        output[at++] = flags.toByte()
        output[at++] = type.size.toByte()
        if (payload.size > 255) {
            output[at++] = (payload.size ushr 24).toByte()
            output[at++] = (payload.size ushr 16).toByte()
            output[at++] = (payload.size ushr 8).toByte()
        }
        output[at++] = payload.size.toByte()
        if (id.isNotEmpty()) output[at++] = id.size.toByte()
        type.copyInto(output, at)
        at += type.size
        id.copyInto(output, at)
        at += id.size
        payload.copyInto(output, at)
        at += payload.size
    }
    check(at == output.size)
    return output
}
