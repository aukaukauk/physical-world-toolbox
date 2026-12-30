package dev.toolbox.feature.lightcode

import java.util.zip.CRC32

/**
 * 一帧：13 字节头 + 一块数据，大端。
 *
 * `[0xF1][sessionId u16][k u16][streamLen u32][seq u32][payload]`
 *
 * - [sessionId]：发送端每次开始播放时随机取，接收端靠它分辨「同一次传输」。
 * - [k]：整段数据切成几块；[streamLen]：整段数据（容器）的字节数，最后一块补 0。
 * - [seq]：第几帧，`seq < k` 时就是第 seq 块原样，之后是随机组合（[FountainCoefficients]）。
 *
 * 首字节兼做版本号：喷泉码系数的算法一改就要换这个字节，两端才不会拿不同的算法解。
 */
class TransferFrame(
    val sessionId: Int,
    val k: Int,
    val streamLen: Int,
    val seq: Long,
    val payload: ByteArray,
) {
    val blockSize: Int get() = payload.size

    /** 用来判断两帧是不是同一次传输。 */
    val header: TransferHeader get() = TransferHeader(sessionId, k, streamLen, blockSize)

    fun toBytes(): ByteArray {
        val out = ByteArray(HEADER_BYTES + payload.size)
        out[0] = MAGIC.toByte()
        putU16(out, 1, sessionId)
        putU16(out, 3, k)
        putU32(out, 5, streamLen.toLong())
        putU32(out, 9, seq)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    companion object {
        const val MAGIC = 0xF1
        const val HEADER_BYTES = 13
        const val MIN_BLOCK = 16
        const val MAX_K = 4096

        /** 容器的固定开销（CRC 4 + 种类 1 + 名字长度 1）。 */
        const val MIN_STREAM = TransferContainer.FIXED_BYTES
        const val MAX_STREAM = TransferContainer.MAX_DATA_BYTES + TransferContainer.FIXED_BYTES + TransferContainer.MAX_NAME_BYTES

        /** 块数：整段长度按块大小向上取整。 */
        fun blockCount(streamLen: Int, blockSize: Int): Int = (streamLen + blockSize - 1) / blockSize

        /** 解析一帧；任何一项对不上都返回 null（多半是读错了）。 */
        fun parse(bytes: ByteArray): TransferFrame? {
            if (bytes.size < HEADER_BYTES + MIN_BLOCK) return null
            if ((bytes[0].toInt() and 0xFF) != MAGIC) return null
            val sessionId = u16(bytes, 1)
            val k = u16(bytes, 3)
            val streamLen = u32(bytes, 5)
            val seq = u32(bytes, 9)
            val blockSize = bytes.size - HEADER_BYTES
            if (k !in 1..MAX_K) return null
            if (streamLen !in MIN_STREAM.toLong()..MAX_STREAM.toLong()) return null
            if (blockCount(streamLen.toInt(), blockSize) != k) return null
            return TransferFrame(sessionId, k, streamLen.toInt(), seq, bytes.copyOfRange(HEADER_BYTES, bytes.size))
        }

        private fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

        private fun u32(b: ByteArray, at: Int): Long =
            ((u16(b, at).toLong()) shl 16) or u16(b, at + 2).toLong()

        private fun putU16(b: ByteArray, at: Int, v: Int) {
            b[at] = (v ushr 8).toByte()
            b[at + 1] = v.toByte()
        }

        private fun putU32(b: ByteArray, at: Int, v: Long) {
            b[at] = (v ushr 24).toByte()
            b[at + 1] = (v ushr 16).toByte()
            b[at + 2] = (v ushr 8).toByte()
            b[at + 3] = v.toByte()
        }
    }
}

/** 一次传输的身份：四项都相同才算同一次。 */
data class TransferHeader(val sessionId: Int, val k: Int, val streamLen: Int, val blockSize: Int)

/** 传的东西：一段文字，或一个带名字的文件。 */
sealed interface TransferContent {
    data class Text(val text: String) : TransferContent

    /** [data] 是收到 / 读到的原样字节，生成后不再改。 */
    class File(val name: String, val data: ByteArray) : TransferContent
}

/**
 * 容器（大端）：`[CRC-32 4 字节][kind 1 字节：0 文字 / 1 文件][nameLen 1 字节][name UTF-8][data]`。
 * CRC 覆盖第 4 字节起的全部，收完后用它确认整段没有解错。纯函数。
 */
object TransferContainer {
    /**
     * 5 MB，和页面上显示大小的写法一样按 1000 进位，说「最大 5 MB」时不会差出一截。
     * 约 3500 块，离 [TransferFrame.MAX_K] 还有余量；再往上调要先看这个数。
     */
    const val MAX_DATA_BYTES = 5_000_000

    /** 文字另有上限：收到后要能放进系统剪贴板，一次放将近 1 MB 会让应用崩溃。 */
    const val MAX_TEXT_BYTES = 256_000
    const val MAX_NAME_BYTES = 96
    const val FIXED_BYTES = 6
    const val FALLBACK_NAME = "received.bin"

    private const val KIND_TEXT = 0
    private const val KIND_FILE = 1

    /** 容器的总字节数；数据超过 [MAX_DATA_BYTES] 时也照算，由调用方判断。 */
    fun packedSize(nameBytes: Int, dataBytes: Int): Int = FIXED_BYTES + nameBytes + dataBytes

    /** 数据超过 [MAX_DATA_BYTES]、文字超过 [MAX_TEXT_BYTES] 时返回 null。文件名先过 [safeFileName]。 */
    fun pack(content: TransferContent): ByteArray? = packBytes(content, null)?.first

    /** 第 0 帧就是容器的头一块，末尾补零。校验仍覆盖整个文件，不为预览分配完整容器和后面几千块。 */
    internal fun firstFrame(content: TransferContent, session: Int, blockSize: Int): TransferFrame? {
        require(blockSize >= FIXED_BYTES + MAX_NAME_BYTES)
        val (bytes, length) = packBytes(content, blockSize) ?: return null
        return TransferFrame(session, TransferFrame.blockCount(length, blockSize), length, 0L, bytes)
    }

    /** 完整容器或仅第一块，以及完整容器的字节数。 */
    private fun packBytes(content: TransferContent, firstBlock: Int?): Pair<ByteArray, Int>? {
        val (kind, name, data) = when (content) {
            is TransferContent.Text -> Triple(KIND_TEXT, ByteArray(0), content.text.toByteArray(Charsets.UTF_8))
            is TransferContent.File -> Triple(KIND_FILE, safeFileName(content.name).toByteArray(Charsets.UTF_8), content.data)
        }
        if (data.size > (if (kind == KIND_TEXT) MAX_TEXT_BYTES else MAX_DATA_BYTES)) return null
        val length = packedSize(name.size, data.size)
        val out = ByteArray(firstBlock ?: length)
        out[4] = kind.toByte()
        out[5] = name.size.toByte()
        name.copyInto(out, FIXED_BYTES)
        val offset = FIXED_BYTES + name.size
        data.copyInto(out, offset, 0, minOf(data.size, out.size - offset))
        val crc = CRC32().run {
            update(out, 4, offset - 4)
            update(data)
            value
        }
        out[0] = (crc ushr 24).toByte()
        out[1] = (crc ushr 16).toByte()
        out[2] = (crc ushr 8).toByte()
        out[3] = crc.toByte()
        return out to length
    }

    /** 校验不过、种类不认识、长度对不上时返回 null。 */
    fun unpack(bytes: ByteArray): TransferContent? {
        if (bytes.size < FIXED_BYTES) return null
        val stored = ((bytes[0].toLong() and 0xFF) shl 24) or ((bytes[1].toLong() and 0xFF) shl 16) or
            ((bytes[2].toLong() and 0xFF) shl 8) or (bytes[3].toLong() and 0xFF)
        if (stored != crcOf(bytes, 4)) return null
        val kind = bytes[4].toInt() and 0xFF
        val nameLen = bytes[5].toInt() and 0xFF
        if (nameLen > MAX_NAME_BYTES || FIXED_BYTES + nameLen > bytes.size) return null
        val data = bytes.copyOfRange(FIXED_BYTES + nameLen, bytes.size)
        if (data.size > (if (kind == KIND_TEXT) MAX_TEXT_BYTES else MAX_DATA_BYTES)) return null
        return when (kind) {
            KIND_TEXT -> TransferContent.Text(String(data, Charsets.UTF_8))
            KIND_FILE -> TransferContent.File(
                safeFileName(String(bytes, FIXED_BYTES, nameLen, Charsets.UTF_8)),
                data,
            )
            else -> null
        }
    }

    fun crcOf(bytes: ByteArray, from: Int = 0): Long = CRC32().run {
        update(bytes, from, bytes.size - from)
        value
    }
}

private val unsafeNameChars = Regex("""[\p{Cntrl}<>:"/\\|?*]""")

/**
 * 文件名清理（发送前、收到后各过一次）：控制字符和 `< > : " / \ | ? *` 换成 `_`，去掉开头的点（不留隐藏文件、
 * 不留 `..`），按 UTF-8 截到 [TransferContainer.MAX_NAME_BYTES] 字节（不切开一个字），空了用 `received.bin`。
 */
fun safeFileName(name: String): String {
    val cleaned = name.replace(unsafeNameChars, "_").trimStart('.')
    if (cleaned.isEmpty()) return TransferContainer.FALLBACK_NAME
    // 一个 UTF-16 单元最多占三个字节。短名可以直接保留。
    if (cleaned.length <= TransferContainer.MAX_NAME_BYTES / 3) return cleaned
    var bytes = 0
    var i = 0
    while (i < cleaned.length) {
        val cp = cleaned.codePointAt(i)
        val size = when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp in 0xd800..0xdfff -> cleaned[i].toString().toByteArray(Charsets.UTF_8).size
            cp <= 0xffff -> 3
            else -> 4
        }
        if (bytes + size > TransferContainer.MAX_NAME_BYTES) break
        bytes += size
        i += Character.charCount(cp)
    }
    return cleaned.substring(0, i)
}
