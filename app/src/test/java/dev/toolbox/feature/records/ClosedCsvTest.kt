package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.checkClosedCsv
import dev.toolbox.core.record.csvHeader
import dev.toolbox.core.record.csvRow
import dev.toolbox.core.record.status
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClosedCsvTest {
    @get:Rule val temp = TemporaryFolder()

    private val columns = listOf(RecordColumn("value", "列名\r\n也能换行", "米"))

    @Test fun reopeningAndRenamingNeverRewriteTheTailOrForgetTheOriginalLength() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val active = store.start(null, "x", "测量", columns)
        active.append(0, doubleArrayOf(1.0))
        active.append(1_000_000_000L, doubleArrayOf(798.0))
        val meta = active.stop()
        val file = store.csvFile(meta.id)
        val original = file.readBytes()
        // 最后一行截成碰巧也能解析的 79。
        val truncated = original.copyOf(original.size - 3)
        file.writeBytes(truncated)
        val first = RecordStore(root)
        first.rename(meta.id, "保留原件")
        val second = RecordStore(root)
        val observed = second.records.value.single()
        assertEquals(RecordStatus.FILE_CHANGED, observed.status)
        assertEquals(EndReason.FILE_CHANGED, RecordDetails.endReason(observed))
        assertEquals(1L, observed.rowCount)
        assertEquals(file.length(), observed.fileBytes)
        assertEquals(1.0 to 1.0, RecentPreview.read(file, observed).range(0))
        assertArrayEquals(truncated, second.csvFile(meta.id).readBytes())
        file.writeBytes(original)
        assertEquals(meta.copy(title = "保留原件", customTitle = true), RecordStore(root).records.value.single())
    }

    @Test fun explicitDateSurvivesRenameDuringRecordingAndAReopen() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root) { 1_800_000_000_000L }
        val stamp = " 12月3日 14:20"
        val active = store.start(null, "x", "测量$stamp", columns)
        val zone = java.time.ZoneOffset.UTC
        val default = active.meta.value
        assertEquals("测量", RecordsModel.item(default, default.startedAtEpochMillis, zone).name)
        assertEquals("测量", RecordDetails.of(default, default.startedAtEpochMillis, zone).name)
        val custom = "试车$stamp"
        store.rename(default.id, custom)
        active.append(1_000_000_000, doubleArrayOf(1.0))
        active.stop()
        val reopened = RecordStore(root).records.value.single()
        assertEquals(custom, reopened.title)
        assertEquals(custom, RecordsModel.item(reopened, reopened.startedAtEpochMillis, zone).name)
        assertEquals(custom, RecordDetails.of(reopened, reopened.startedAtEpochMillis, zone).name)
    }

    @Test fun everyTruncationPointAndAppendedRowsOnlyShowClosedLines() = runBlocking {
        val store = RecordStore(temp.newFolder())
        val active = store.start(null, "x", "测量", columns)
        val ends = mutableListOf<Long>()
        var end = csvHeader(columns).size.toLong()
        repeat(6) { i ->
            val time = i * 1_000_000_000L
            val values = doubleArrayOf((i * 120).toDouble())
            active.append(time, values)
            end += csvRow(time, values).size
            ends.add(end)
        }
        val meta = active.stop()
        val file = store.csvFile(meta.id)
        val original = file.readBytes()
        assertEquals(original.size.toLong(), end)
        assertNull(checkClosedCsv(file, meta).csvChange)
        val extended = original + "9.000000,9999\r\n".toByteArray()
        for (n in 0..extended.size) {
            if (n == original.size) continue
            file.writeBytes(extended.copyOf(n))
            val checked = checkClosedCsv(file, meta)
            assertEquals(RecordStatus.FILE_CHANGED, checked.status)
            val count = ends.count { it <= n }.toLong()
            assertEquals(count, checked.rowCount)
            val preview = CsvPreviewReader.read(file, columns, 128, 3, 4, checked.csvChange!!.previewBytes)
            assertEquals("长度 $n", count, preview.rows)
            assertEquals(n.toLong(), file.length())
        }
        extended[0] = 0
        file.writeBytes(extended)
        val wrongHeader = checkClosedCsv(file, meta)
        assertEquals(0, wrongHeader.rowCount)
        assertEquals(0, RecentPreview.read(file, wrongHeader).rows)
        assertArrayEquals(extended, file.readBytes())
    }
}
