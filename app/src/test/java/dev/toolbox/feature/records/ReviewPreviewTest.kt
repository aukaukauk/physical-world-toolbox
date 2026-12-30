package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.csvHeader
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewPreviewTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun independentSnapshotsStillSurviveMutation() {
        val sampler = PreviewDownsampler(8, 1)
        sampler.add(3_600.0, doubleArrayOf(-4.0))
        val original = sampler.result()
        sampler.add(3_600.0, doubleArrayOf(5.0))
        assertEquals(-4.0 to -4.0, original.range(0))
        assertEquals(-4.0 to 5.0, sampler.takeResult().range(0))
    }

    @Test fun replacementAndDeletionInvalidateThePreview() = runBlocking {
        val store = RecordStore(temp.newFolder())
        val columns = listOf(RecordColumn("v", "值", null))
        val meta = store.start(null, null, "记录", columns).stop()
        val file = store.csvFile(meta.id)
        val chunk = "0.000000,1\r\n".repeat(4096).toByteArray()
        file.outputStream().buffered().use { stream ->
            stream.write(csvHeader(columns))
            repeat(350) { stream.write(chunk) }
        }
        val closed = meta.copy(fileBytes = file.length(), rowCount = 350L * 4096)
        val p = RecentPreview.read(file, closed)
        assertEquals(1.0 to 1.0, p.range(0))
        val oldTime = file.lastModified()
        RandomAccessFile(file, "rw").use { f ->
            f.seek(file.length() - 3)
            f.write('7'.code)
        }
        assertTrue(file.setLastModified(oldTime + 5000))
        val updated = RecentPreview.read(file, closed)
        assertEquals(1.0 to 7.0, updated.range(0))
        RecentPreview.forget(meta.id)
        assertNotSame(updated, RecentPreview.read(file, closed))
        file.appendText("1.000000,9\r\n")
        assertEquals(1.0 to 9.0, RecentPreview.read(file, closed).range(0))
        RecentPreview.forget(meta.id)
    }
}
