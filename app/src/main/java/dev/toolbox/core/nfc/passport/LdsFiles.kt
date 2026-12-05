package dev.toolbox.core.nfc.passport

import java.io.ByteArrayOutputStream

/** 电子证件里要读的几个文件的文件号。 */
object LdsFile {
    const val DG1 = 0x0101
    const val DG2 = 0x0102
    const val SOD = 0x011D
}

/**
 * 按文件开头的 TLV 头算出整个文件的字节数（标签 1 字节 + 长度域 + 长度）。[header] 至少要有 4 字节。
 * 长度域不合法时抛 [PassportException]（BAD_DATA）；超过 32767 字节（两字节偏移读不到）时抛 TOO_LARGE。
 */
fun ldsFileLength(header: ByteArray): Int {
    if (header.size < 2) throw PassportException(PassportFailure.BAD_DATA)
    val lead = header[1].toInt() and 0xFF
    val total = when {
        lead < 0x80 -> 2 + lead
        lead == 0x81 && header.size >= 3 -> 3 + (header[2].toInt() and 0xFF)
        lead == 0x82 && header.size >= 4 -> 4 + (((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF))
        lead in 0x83..0x84 -> throw PassportException(PassportFailure.TOO_LARGE)
        else -> throw PassportException(PassportFailure.BAD_DATA)
    }
    if (total > MAX_FILE) throw PassportException(PassportFailure.TOO_LARGE)
    return total
}

/**
 * 在安全报文下读一个完整的文件：选文件 → 先读 4 字节算出总长 → 每次读 [LDS_BLOCK] 字节直到读完。
 * 某一块芯片回 `6700` / `6Cxx`（长度不对）时把块长改成 [LDS_SMALL_BLOCK] 重读这一块。
 * 每读完一块调一次 [onBlock]（已读, 总长）。芯片拒绝选文件或读文件时抛 [PassportException]（REFUSED，带状态字）。
 */
fun readLdsFile(channel: SecureChannel, fid: Int, onBlock: (done: Int, total: Int) -> Unit): ByteArray {
    val selected = channel.select(fid)
    if (selected != SW_OK) throw PassportException(PassportFailure.REFUSED, selected)
    val first = readBlock(channel, 0, 4)
    if (first.size < 4) throw PassportException(PassportFailure.BAD_DATA)
    val total = ldsFileLength(first)
    val out = ByteArrayOutputStream(total)
    out.write(first, 0, minOf(first.size, total))
    onBlock(out.size(), total)
    var block = LDS_BLOCK
    while (out.size() < total) {
        val offset = out.size()
        val want = minOf(block, total - offset)
        val chunk = try {
            readBlock(channel, offset, want)
        } catch (e: PassportException) {
            val sw = e.sw
            if (block != LDS_SMALL_BLOCK && sw != null && (sw == 0x6700 || sw shr 8 == 0x6C)) {
                block = LDS_SMALL_BLOCK
                continue
            }
            throw e
        }
        if (chunk.isEmpty()) throw PassportException(PassportFailure.BAD_DATA)
        out.write(chunk, 0, minOf(chunk.size, total - offset))
        onBlock(out.size(), total)
    }
    return out.toByteArray()
}

/** 读一块；成功（9000，或读到文件尾的 6282）时返回数据，其余状态字抛 REFUSED。 */
private fun readBlock(channel: SecureChannel, offset: Int, le: Int): ByteArray {
    val reply = channel.readBinary(offset, le)
    if (reply.sw != SW_OK && reply.sw != 0x6282) throw PassportException(PassportFailure.REFUSED, reply.sw)
    return reply.data
}

private const val SW_OK = 0x9000

/** 每次读的块长。 */
internal const val LDS_BLOCK = 0xE0

/** 芯片嫌块太长时退到的块长。 */
internal const val LDS_SMALL_BLOCK = 0x80

/** 两字节偏移（最高位不能用）能读到的最大文件。 */
private const val MAX_FILE = 0x7FFF
