package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewRowsTest {
    @get:Rule val temp = TemporaryFolder()
    private val start = Instant.parse("2026-12-31T23:59:55Z").toEpochMilli()
    private val columns = listOf(RecordColumn("v", "值", null))

    @Test fun immutableHistorySurvivesRenamesDeletionAndTimeChanges() = runBlocking<Unit> {
        val store = RecordStore(temp.newFolder()) { start }
        val history = List(4) { store.start(null, null, "旧记录 $it", columns).stop() }
        val latest = store.start(null, null, "新录制", columns)
        val id = latest.meta.value.id
        val renderer = RecordingRows()
        fun checkRows(now: Long, zone: ZoneId = ZoneOffset.UTC, live: Set<String> = setOf(id)): RecordsTabState.Ready {
            val all = store.records.value
            val got = renderer.render(all, now, zone, live)
            assertEquals(RecordsModel.tab(all, now, zone, live), got)
            return got
        }
        val original = store.records.value
        val first = checkRows(start)
        repeat(128) {
            store.progress(id, it + 1L, it * 50L + 100)
            val rows = checkRows(start + it * 20, live = if (it % 2 == 0) emptySet() else setOf(id))
            assertSame(first.items[1], rows.items[1])
        }
        assertEquals(0L, original.first().rowCount)
        assertEquals("0", first.items.first().rowsText)
        checkRows(start + 10_000)
        checkRows(start + 10_000, ZoneId.of("America/New_York"))
        store.rename(history[1].id, "改名")
        checkRows(start)
        store.delete(history[2].id)
        checkRows(start)
        val other = store.start(null, null, "另一条", columns)
        checkRows(start + 44_000)
        store.progress(id, 129, 7000)
        checkRows(start + 99_000)
        other.stop()
        checkRows(start + 109_000)
        latest.stop()
        checkRows(start + 115_000)
    }

    @Test fun reentrantUpdateSeesTheOtherCompletedSession() = runBlocking<Unit> {
        val store = RecordStore(temp.newFolder()) { start }
        val older = store.start(null, null, "另一条", columns)
        val newest = store.start(null, null, "新录制", columns)
        val observed = async(Dispatchers.Unconfined) {
            older.meta.first { it.complete }
            store.rename(newest.meta.value.id, "改名")
            assertTrue(store.records.value.last().complete)
            assertEquals("改名", store.records.value.first().title)
        }
        older.stop()
        observed.await()
        newest.stop()
    }
}
