package dev.toolbox.core.record

import java.io.File
import java.util.Properties
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewCheckpointTest {
    @get:Rule val temp = TemporaryFolder()
    private val cols = List(12) { RecordColumn("c$it", "多行\r\n列$it", null) }

    @Test fun flushedProgressSurvivesRestartWithPartialTail() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root, System::currentTimeMillis, RecordingLimits(queueRows = 10_000, flushMillis = 20, checkpointBytes = 1024L * 1024))
        val active = store.start(null, null, "记录", cols)
        val id = active.meta.value.id
        val side = File(root, "$id.properties")
        val row = DoubleArray(cols.size) { 12345.6789 + it }
        repeat(8500) { active.append(it * 10_000_000L, row) }
        withTimeout(10_000) { active.meta.first { it.rowCount == 8500L } }
        val checkpoint = loadMeta(side)
        assertTrue(checkpoint.fileBytes >= 1024 * 1024)
        assertTrue(checkpoint.rowCount in 1..8500)
        active.append(85_000_000_000L, row)
        val done = active.stop()
        val file = store.csvFile(id)
        val full = file.readBytes()
        saveMeta(side, checkpoint)
        file.appendText("85.010000,3\r")
        val meta = RecordStore(root).records.value.single()
        assertEquals(8501L, meta.rowCount)
        assertEquals(done.fileBytes, meta.fileBytes)
        assertEquals(RecordStopReason.INTERRUPTED, meta.stopReason)
        assertArrayEquals(full, file.readBytes())
    }

    @Test fun defaultIntervalSavesOnlyOnCrossingAndStillPublishesEveryFlush() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val writer = store.start(null, null, "记录", cols)
        val id = writer.meta.value.id
        val side = File(root, "$id.properties")
        val interval = RecordingLimits().checkpointBytes
        assertEquals(16L * 1024 * 1024, interval)
        store.progress(id, 111, interval - 1)
        assertEquals(0L, loadMeta(side).rowCount)
        assertEquals(111L, writer.meta.value.rowCount)
        store.progress(id, 112, interval)
        assertEquals(112L, loadMeta(side).rowCount)
        store.progress(id, 113, interval + 129)
        assertEquals(112L, loadMeta(side).rowCount)
        assertEquals(113L, writer.meta.value.rowCount)
        store.progress(id, 114, 3L * interval + 300)
        assertEquals(114L, loadMeta(side).rowCount)
        assertEquals(RecordStopReason.USER, writer.stop().stopReason)
    }

    @Test fun everyPrefixOfAnInterruptedAppendLeavesThePreviousCheckpointReadable() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val writer = store.start(null, "列\n\\", "带中文、换行\n和=号", cols)
        val initial = writer.meta.value
        val side = File(root, "${initial.id}.properties")
        val interval = RecordingLimits().checkpointBytes
        store.progress(initial.id, 4201, interval)
        val previous = side.readBytes()
        val before = writer.meta.value
        store.progress(initial.id, 82_010, 10 * interval)
        val full = side.readBytes()
        val after = writer.meta.value
        assertArrayEquals(previous, full.copyOf(previous.size))
        assertTrue(full.size > previous.size + 1)
        // 末尾的换行只作分隔。再少一个字节，就要使用上一条完整的进度。
        for (cut in previous.size..full.size) {
            side.writeBytes(full.copyOf(cut))
            val expected = if (cut >= full.size - 1) after else before
            assertEquals("截到 $cut", expected, loadMeta(side))
            saveProgress(side, after.copy(rowCount = 99_999, fileBytes = 11 * interval))
            assertEquals(99_999L, loadMeta(side).rowCount)
        }
        val legacy = Properties().apply { side.bufferedReader().use(::load) }
        assertEquals(initial.id, legacy.getProperty("id"))
        assertEquals(initial.title, legacy.getProperty("title"))
        assertEquals(initial.fileBytes.toString(), legacy.getProperty("fileBytes"))
        assertEquals("0", legacy.getProperty("rowCount"))
        writer.stop()
        Unit
    }

    @Test fun replacingMetadataCompactsCheckpointsAndRetainsTheNewTitleAndGaps() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val writer = store.start(null, null, "记录", cols)
        val id = writer.meta.value.id
        val side = File(root, "$id.properties")
        val interval = RecordingLimits().checkpointBytes
        val starting = store.records.value
        store.progress(id, 60, interval)
        val first = store.records.value
        val title = "新名\nflushed.222/333.known=222/333\\"
        store.rename(id, title)
        assertEquals(writer.meta.value, loadMeta(side))
        assertTrue(!side.readText().contains("\nflushed."))
        store.progress(id, 130, 2 * interval)
        assertEquals(title, loadMeta(side).title)
        writer.setGaps(listOf(RecordGap(1, 20)))
        store.progress(id, 200, 3 * interval)
        assertEquals(writer.meta.value, loadMeta(side))
        assertEquals(0L, starting.single().rowCount)
        assertEquals(60L, first.single().rowCount)
        assertEquals("记录", first.single().title)
        assertEquals(writer.stop(), loadMeta(side))
        assertTrue(!side.readText().contains("\nflushed."))
    }

    @Test fun attachmentCheckpointsAndMissingSidecarsUseTheWholeRecord() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val interval = RecordingLimits().checkpointBytes
        val attached = RecordAttachment("data", "bin", "附件", "application/octet-stream")
        val writer = store.start(null, null, "记录", cols, attached)
        val id = writer.meta.value.id
        val side = File(root, "$id.properties")
        store.attachmentProgress(id, 33, persist = false)
        store.progress(id, 240, interval)
        assertEquals(writer.meta.value, loadMeta(side))
        writer.stop()
        val bare = store.start(null, null, "新记录", cols)
        val file = File(root, "${bare.meta.value.id}.properties")
        assertTrue(file.delete())
        store.progress(bare.meta.value.id, 130, interval)
        assertEquals(bare.meta.value, loadMeta(file))
        bare.stop()
        Unit
    }

    @Test fun mismatchingProgressAndOldTailCannotChangeAnEndedRecord() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val writer = store.start(null, null, "记录", cols)
        val id = writer.meta.value.id
        val file = File(root, "$id.properties")
        file.appendText("\nflushed.9999/321.known=9999/320\nflushed.-1/90.known=-1/90\n")
        assertEquals(writer.meta.value, loadMeta(file))
        val closed = writer.stop()
        file.appendText("\nflushed.9999/333.known=9999/333\n")
        assertEquals(closed, loadMeta(file))
    }

    @Test fun invalidCheckpointsFallBackToFullScan() = runBlocking {
        val store = RecordStore(temp.newFolder())
        val active = store.start(null, null, "记录", cols)
        val start = active.meta.value
        val file = store.csvFile(start.id)
        repeat(50) { active.append(it * 10_000_000L, DoubleArray(cols.size) { 1.0 }) }
        val end = active.stop()
        val full = file.readBytes()
        for (bad in listOf(
            start.copy(rowCount = 99, fileBytes = end.fileBytes - 1),
            start.copy(rowCount = 99, fileBytes = end.fileBytes + 44),
            start.copy(rowCount = Long.MAX_VALUE, fileBytes = end.fileBytes),
            start.copy(rowCount = 99, fileBytes = 1),
            start.copy(rowCount = 99, fileBytes = end.fileBytes, stopReason = RecordStopReason.INTERRUPTED),
        )) {
            file.appendText("0.500000,")
            assertEquals(50L, recoverCsv(file, bad, checkpoint = true).rowCount)
            assertArrayEquals(full, file.readBytes())
        }
    }

    @Test fun checkpointFailureDoesNotStopTheWriter() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root, System::currentTimeMillis, RecordingLimits(checkpointBytes = 1024L * 1024))
        val active = store.start(null, null, "记录", cols)
        val id = active.meta.value.id
        val blocker = File(root, "$id.properties.tmp")
        assertTrue(blocker.mkdir())
        File(blocker, "x").writeText("x")
        store.progress(id, 8500, 1_100_000)
        assertEquals(8500L, active.meta.value.rowCount)
        assertEquals(0L, loadMeta(File(root, "$id.properties")).rowCount)
        assertTrue(blocker.deleteRecursively())
        active.append(0, DoubleArray(cols.size))
        assertEquals(RecordStopReason.USER, active.stop().stopReason)
    }
}
