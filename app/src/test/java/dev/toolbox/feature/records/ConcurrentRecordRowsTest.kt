package dev.toolbox.feature.records

import dev.toolbox.core.record.ActiveRows
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConcurrentRecordRowsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun nonAdjacentActiveRowsMatchPlainImmutableLists() {
        val base = List(137) { "记录 $it" }
        val indices = listOf(14, 63, 91)
        val initial = requireNotNull(ActiveRows.of(base) { base.indexOf(it) in indices })
        assertEquals(base, initial)
        var view = initial
        val expected = base.toMutableList()
        repeat(1_000) { i ->
            val position = indices[i % indices.size]
            val previous = expected[position]
            val saved = view
            expected[position] = "第 $i 次更新"
            view = requireNotNull(view.replace(expected[position]) { it == previous })
            assertEquals(previous, saved[position])
            assertNotEquals(saved, view)
            assertEquals(expected, view)
            assertEquals(view, expected)
            assertEquals(expected.hashCode(), view.hashCode())
            assertSame(base, view.base)
            assertEquals(expected.sumOf { it.length.toLong() } - base.sumOf { it.length.toLong() }, view.difference { it.length.toLong() })
        }
        assertEquals(base, initial)
        assertNull(view.replace("其他") { it == "记录 0" })
    }

    @Test fun updatesBehindTheNewestRowDoNotRemapClosedRows() = runBlocking<Unit> {
        val today = 1_800_000_000_000L
        var time = today
        val store = RecordStore(temp.newFolder()) { time }
        val columns = listOf(RecordColumn("g", "示值", null))
        val old = List(32) { i ->
            time = today - 1_000L * i
            store.start(null, "sensor", "记录 $i", columns).stop()
        }
        time = today - 10_500
        val a = store.start(null, "sensor", "甲", columns)
        val renderer = RecordingRows()
        fun render(clock: Long, ids: Set<String>, zone: ZoneOffset = ZoneOffset.UTC): RecordsTabState.Ready {
            val input = store.records.value
            val result = renderer.render(input, clock, zone, ids)
            assertEquals(RecordsModel.tab(input, clock, zone, ids), result)
            assertEquals(result, RecordsModel.tab(input, clock, zone, ids))
            return result
        }
        val first = render(today, setOf(a.meta.value.id))
        store.progress(a.meta.value.id, 30, 908)
        assertSame(first.items.first(), render(today + 1000, emptySet()).items.first())
        time = today + 2500
        val b = store.start(null, "sensor", "乙", columns)
        val ids = setOf(a.meta.value.id, b.meta.value.id)
        val pair = render(time, ids)
        assertSame(ids, RecordsModel.retainSelection(pair, ids))
        assertEquals(ids, RecordsModel.retainSelection(pair, ids + "已删除"))
        assertEquals(emptySet<String>(), RecordsModel.retainSelection(RecordsTabState.Failed, ids))
        assertEquals(emptySet<String>(), RecordsModel.retainSelection(pair, setOf("不存在")))
        repeat(72) { i ->
            val id = if (i % 2 == 0) a.meta.value.id else b.meta.value.id
            store.progress(id, 40L + i, 4_000L + i)
            val result = render(time + i * 100L, if (i % 3 == 0) ids else setOf(id))
            assertSame(pair.items[1], result.items[1])
        }
        render(time + 90_000_000, ids)
        render(time, ids, ZoneOffset.ofHours(8))
        store.rename(a.meta.value.id, "新甲")
        store.rename(old[3].id, "新的旧记录")
        render(time, ids)
        store.delete(old[4].id)
        render(time, ids)
        b.stop()
        render(time + 20_000, ids)
        a.stop()
        render(time + 30_000, emptySet())
    }
}
