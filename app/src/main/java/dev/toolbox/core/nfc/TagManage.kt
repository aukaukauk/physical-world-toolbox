package dev.toolbox.core.nfc

import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import java.io.IOException

/**
 * 擦除标签上的 NDEF 内容。请在 IO 线程调用。
 *
 * 先写一条占满容量的全 0 记录，再写空消息：只写空消息的话，原来的内容还留在后面的内存里，读内存就能看到。
 */
fun eraseNdef(tag: Tag): NdefWriteResult = ndefJob {
    val ndef = Ndef.get(tag) ?: return@ndefJob NdefWriteResult.NotNdef
    val empty = NdefMessage(NdefRecord(NdefRecord.TNF_EMPTY, null, null, null))
    val capacity = ndef.maxSize
    checkNdefWrite(empty.byteArrayLength, capacity, ndef.isWritable)?.let { return@ndefJob it }
    val zeros = zeroPayloadSize(capacity)
    ndef.connect()
    ndef.use {
        if (zeros > 0) it.writeNdefMessage(NdefMessage(NdefRecord(NdefRecord.TNF_UNKNOWN, null, null, ByteArray(zeros))))
        it.writeNdefMessage(empty)
    }
    NdefWriteResult.Written
}

/** 把标签永久锁成只读。不能撤销。请在 IO 线程调用。 */
fun lockNdef(tag: Tag): NdefWriteResult = ndefJob {
    val ndef = Ndef.get(tag) ?: return@ndefJob NdefWriteResult.NotNdef
    if (!ndef.isWritable) return@ndefJob NdefWriteResult.ReadOnly
    if (!ndef.canMakeReadOnly()) return@ndefJob NdefWriteResult.Failed("这种标签不能锁定")
    ndef.connect()
    val locked = ndef.use { it.makeReadOnly() }
    if (locked) NdefWriteResult.Written else NdefWriteResult.Failed("标签没有接受锁定")
}

/**
 * 单独一条「未知类型」记录刚好占满 [capacity] 字节时，载荷有多长；放不下时为 0。
 * 记录头是 3 字节，载荷超过 255 字节时长度字段多 3 字节。
 */
internal fun zeroPayloadSize(capacity: Int): Int {
    val short = capacity - SHORT_RECORD_HEADER
    return if (short <= MAX_SHORT_PAYLOAD) short.coerceAtLeast(0) else maxOf(capacity - LONG_RECORD_HEADER, MAX_SHORT_PAYLOAD)
}

private const val SHORT_RECORD_HEADER = 3
private const val LONG_RECORD_HEADER = 6
private const val MAX_SHORT_PAYLOAD = 255

private inline fun ndefJob(block: () -> NdefWriteResult): NdefWriteResult = try {
    block()
} catch (_: TagLostException) {
    NdefWriteResult.Failed("没做完，标签已移开")
} catch (_: UnsupportedOperationException) {
    NdefWriteResult.Failed("当前设备无法使用标签报告的 NFC 技术")
} catch (_: SecurityException) {
    NdefWriteResult.Failed("系统拒绝访问标签，请重新贴卡")
} catch (_: FormatException) {
    NdefWriteResult.Failed("标签不接受这个内容")
} catch (_: IOException) {
    NdefWriteResult.Failed("标签通信失败，请重新贴卡")
}
