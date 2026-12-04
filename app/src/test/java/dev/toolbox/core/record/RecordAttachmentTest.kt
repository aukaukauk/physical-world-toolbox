package dev.toolbox.core.record

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordAttachmentTest {
    @get:Rule val temp = TemporaryFolder()
    private val time = Instant.parse("2026-12-03T20:45:00Z").toEpochMilli()
    private val column = RecordColumn("n", "条数", null)
    private val rinex = RecordAttachment("rinex_obs", "obs", "RINEX 3.05 观测文件", "application/octet-stream")

    private fun RecordStore.begin(attachment: RecordAttachment? = rinex) =
        start(null, "gnss-raw", "GNSS 原始观测量", listOf(column), attachment)

    private fun sidecar(root: File, id: String) = File(root, "$id.properties")

    private fun ActiveRecording.write(text: String) = appendAttachment { it.append(text.toByteArray()) }

    @Test fun attachmentIsWrittenInOrderCountedAndDeletedWithTheRecord() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val file = requireNotNull(store.attachmentFile(id))
        assertEquals(File(File(root, RecordStore.ATTACH_DIR), "$id.obs"), file)
        assertTrue(file.isFile)
        rec.append(0, doubleArrayOf(1.0))
        rec.write("header\n")
        rec.write("> epoch 1\n")
        // 原地改写已经写下的字节，长度不变
        rec.appendAttachment { it.overwrite(0, "HEADER".toByteArray()) }
        rec.write("> epoch 2\n")
        val meta = rec.stop()
        val expected = "HEADER\n> epoch 1\n> epoch 2\n"
        assertEquals(expected, file.readText())
        assertEquals(expected.length.toLong(), meta.attachment?.bytes)
        assertEquals(RecordStopReason.USER, meta.stopReason)
        assertEquals(meta.fileBytes + expected.length, meta.totalBytes)
        // 重新读盘：附件的元数据照样在
        assertEquals(meta, RecordStore(root).records.value.single())
        val suffix = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.ROOT)
            .format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))
        assertEquals("GNSS 原始观测量_$suffix.obs", store.suggestedAttachmentName(id))
        assertEquals("GNSS 原始观测量_$suffix.csv", store.suggestedFileName(id))
        val csv = store.csvFile(id)
        store.delete(id)
        assertFalse(file.exists())
        assertFalse(csv.exists())
        assertEquals(0, File(root, RecordStore.ATTACH_DIR).listFiles()!!.size)
        assertTrue(RecordStore(root).records.value.isEmpty())
    }

    @Test fun recordsWithoutAttachmentKeepTheOldFormat() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin(attachment = null)
        // 没有附件时 appendAttachment 什么也不做
        rec.write("ignored")
        val meta = rec.stop()
        assertNull(meta.attachment)
        assertNull(store.attachmentFile(meta.id))
        assertNull(store.suggestedAttachmentName(meta.id))
        assertEquals(meta.fileBytes, meta.totalBytes)
        assertFalse(sidecar(root, meta.id).readText().contains("attachment."))
        assertEquals(0, File(root, RecordStore.ATTACH_DIR).listFiles()!!.size)
        assertEquals(meta, RecordStore(root).records.value.single())
    }

    @Test fun failedBlockIsRolledBackAndStopsWithReason() = runBlocking {
        suspend fun failing(limit: Long, block: (AttachmentSink) -> Unit, reason: RecordStopReason) {
            val store = RecordStore(temp.newFolder(), { time }, RecordingLimits(attachmentBytes = limit))
            val rec = store.begin()
            rec.append(0, doubleArrayOf(1.0))
            rec.write("12345")
            rec.appendAttachment(block)
            rec.write("never")
            val final = withTimeout(5000) { rec.meta.first { it.complete } }
            assertEquals(reason, final.stopReason)
            assertEquals(5L, final.attachment?.bytes)
            assertEquals("12345", store.attachmentFile(final.id)!!.readText())
            // CSV 照常收尾
            assertEquals(1L, final.rowCount)
            assertEquals(final, rec.stop())
        }
        // 到了上限：写了一半的这一块整块截掉
        failing(8, { it.append("ab".toByteArray()); it.append("cd".toByteArray()) }, RecordStopReason.ATTACHMENT_LIMIT)
        failing(100, { it.append("ab".toByteArray()); throw IOException("磁盘满") }, RecordStopReason.WRITE_ERROR)
        assertEquals(RecordStatus.LIMITED, RecordMeta(
            "x", null, null, "t", 0, 1, emptyList(), 0, 0, true, RecordStopReason.ATTACHMENT_LIMIT,
        ).status)
    }

    @Test fun sinkRejectsWritesPastTheEndOrLimit() = runBlocking {
        val store = RecordStore(temp.newFolder(), { time }, RecordingLimits(attachmentBytes = 4))
        val rec = store.begin()
        val errors = mutableListOf<Exception>()
        rec.appendAttachment { sink ->
            sink.append("ab".toByteArray())
            runCatching { sink.overwrite(1, "xyz".toByteArray()) }.exceptionOrNull()?.let { errors += it as Exception }
            runCatching { sink.overwrite(-1, "x".toByteArray()) }.exceptionOrNull()?.let { errors += it as Exception }
            runCatching { sink.append("abc".toByteArray()) }.exceptionOrNull()?.let { errors += it as Exception }
            sink.overwrite(0, "AB".toByteArray())
        }
        val meta = rec.stop()
        assertEquals(3, errors.size)
        assertTrue(errors.last() is AttachmentLimitException)
        assertEquals("AB", store.attachmentFile(meta.id)!!.readText())
        assertEquals(RecordStopReason.USER, meta.stopReason)
    }

    @Test fun recoveryTruncatesToLastCommittedLength() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root, { time }, RecordingLimits(flushMillis = 0))
        val rec = store.begin()
        val id = rec.meta.value.id
        rec.write("header\n")
        rec.write("> epoch 1\n")
        val committed = withTimeout(5000) { rec.meta.first { it.attachment?.bytes == 17L } }
        val crashed = sidecar(root, id).readBytes()
        assertEquals(17L, committed.attachment?.bytes)
        rec.write("> epoch 2\n")
        rec.stop()
        val file = store.attachmentFile(id)!!
        // 模拟进程被杀：旁文件停在第一个历元之后，附件后面还有写了一半的东西
        file.appendText("> epo")
        sidecar(root, id).writeBytes(crashed)
        val recovered = RecordStore(root).records.value.single()
        assertFalse(recovered.complete)
        assertEquals(RecordStopReason.INTERRUPTED, recovered.stopReason)
        assertEquals(17L, recovered.attachment?.bytes)
        assertEquals("header\n> epoch 1\n", file.readText())
        assertEquals(recovered.fileBytes + 17L, recovered.totalBytes)
        // 恢复以后再恢复一次：不变
        assertEquals(recovered, RecordStore(root).records.value.single())
    }

    @Test fun recoveryRecreatesMissingAttachmentOfUnfinishedRecord() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { time }
        val rec = store.begin()
        val id = rec.meta.value.id
        val initial = sidecar(root, id).readBytes()
        rec.write("data")
        rec.stop()
        val file = store.attachmentFile(id)!!
        assertTrue(file.delete())
        // 没正常结束：建一个空附件
        sidecar(root, id).writeBytes(initial)
        val recovered = RecordStore(root).records.value.single()
        assertEquals(0L, recovered.attachment?.bytes)
        assertArrayEquals(ByteArray(0), file.readBytes())
        // 正常结束的记录附件丢了：去掉附件，CSV 照样能用
        val other = RecordStore(root) { time }
        val done = other.begin()
        val doneId = done.meta.value.id
        done.write("x")
        done.stop()
        assertTrue(other.attachmentFile(doneId)!!.delete())
        assertNull(RecordStore(root).records.value.single { it.id == doneId }.attachment)
    }

    @Test fun overloadedAttachmentQueueStopsWithBufferLimit() = runTest {
        val store = RecordStore(
            temp.newFolder(), { time }, RecordingLimits(attachmentQueue = 2), StandardTestDispatcher(testScheduler),
        )
        val rec = store.begin()
        repeat(4) { i -> rec.write("$i") }
        val closed = rec.stop()
        assertEquals(RecordStopReason.BUFFER_LIMIT, closed.stopReason)
        assertEquals("01", store.attachmentFile(closed.id)!!.readText())
        assertEquals(2L, closed.attachment?.bytes)
    }

    @Test fun attachmentMetadataIsValidated() {
        assertThrows(IllegalArgumentException::class.java) { RecordAttachment("RINEX", "obs", "x", "y") }
        assertThrows(IllegalArgumentException::class.java) { RecordAttachment("rinex", ".obs", "x", "y") }
        assertThrows(IllegalArgumentException::class.java) { RecordAttachment("rinex", "obs", "x", "y", -1) }
    }
}
