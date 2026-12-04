package dev.toolbox.core.record

import java.io.IOException
import java.io.RandomAccessFile

/**
 * 录制中的附件文件，交给 `Recorder.appendAttachment { sink -> … }` 的代码块，只在写盘协程上用。
 *
 * - [append] 写到文件尾。超过附件的大小上限时抛 [AttachmentLimitException]，录制随之停止（原因 `ATTACHMENT_LIMIT`）。
 * - [overwrite] 原地改已经写下的字节（例如 RINEX 头部里预留的观测码表），不能越过文件尾。
 *
 * 一个代码块是一个完整单元：块里抛出任何异常，文件长度都截回块开始时的长度（已经 [overwrite] 的字节改不回来，
 * 所以先改头部、再追加正文）。块正常结束后的长度就是「已经写完的部分」，崩溃恢复时以它为准。
 */
interface AttachmentSink {
    val size: Long
    fun append(bytes: ByteArray)
    fun overwrite(position: Long, bytes: ByteArray)
}

/** 附件达到大小上限。 */
class AttachmentLimitException : IOException("附件达到大小上限")

/** 写盘协程用的实现：直接写文件（不经缓冲，进程被杀时已经写下的就在系统里）。 */
internal class FileAttachmentSink(private val file: RandomAccessFile, private val limit: Long) : AttachmentSink {
    override var size: Long = file.length()
        private set

    override fun append(bytes: ByteArray) {
        if (bytes.size > limit - size) throw AttachmentLimitException()
        file.seek(size)
        file.write(bytes)
        size += bytes.size
    }

    override fun overwrite(position: Long, bytes: ByteArray) {
        require(position >= 0 && position + bytes.size <= size) { "只能改已经写下的部分" }
        file.seek(position)
        file.write(bytes)
    }

    /** 截回 [length]（代码块失败时）。 */
    fun truncate(length: Long) {
        file.setLength(length)
        size = length
    }
}
