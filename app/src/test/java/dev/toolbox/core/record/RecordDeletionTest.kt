package dev.toolbox.core.record

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordDeletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val columns = listOf(RecordColumn("a", "长度", "m"))
    private val attachment = RecordAttachment("obs", "obs", "观测文件", "text/plain")

    @Test fun `unreadable directory is not empty and a retry removes every attachment`() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val closed = store.start(null, null, "甲", columns, attachment).stop()
        val file = store.attachmentFile(closed.id)!!
        val csv = store.csvFile(closed.id)
        val dir = file.parentFile!!
        val away = File(root, "hidden")
        check(dir.renameTo(away))
        dir.writeText("读不到目录")
        val ids = setOf(closed.id)
        assertThrows(IOException::class.java) { store.delete(closed.id) }
        assertEquals(ids, store.deleteSelected(ids))
        assertTrue(csv.isFile)
        assertEquals(listOf(closed), store.records.value)
        check(dir.delete() && away.renameTo(dir))
        assertEquals(listOf(closed), RecordStore(root).records.value)
        val other = File(dir, closed.id + ".extra.tmp").apply { writeText("同一记录") }
        val keep = File(dir, closed.id + "1.obs").apply { writeText("其他记录") }
        assertTrue(store.deleteSelected(ids).isEmpty())
        assertFalse(file.exists())
        assertFalse(csv.exists())
        assertFalse(other.exists())
        assertTrue(keep.exists())
        assertTrue(RecordStore(root).records.value.isEmpty())
    }

    @Test fun `one blocked attachment leaves a marker and no duplicate sidecar while others proceed`() = runBlocking {
        val root = temp.newFolder()
        val store = RecordStore(root)
        val closed = store.start(null, null, "甲", columns, attachment).stop()
        val other = store.start(null, null, "乙", columns, attachment).stop()
        val active = store.start(null, null, "丙", columns, attachment)
        val live = active.meta.value.id
        val id = closed.id
        val csv = store.csvFile(id)
        val keep = store.attachmentFile(live)!!
        val file = store.attachmentFile(id)!!
        check(file.delete() && file.mkdir())
        val block = File(file, "block").apply { writeText("非空目录") }
        val before = store.records.value
        assertEquals(setOf(live, id), store.deleteSelected(setOf(id, live, "已删除", other.id)))
        assertEquals(3, before.size)
        assertEquals(listOf(live, id), store.records.value.map { it.id })
        assertTrue(keep.isFile)
        assertTrue(csv.isFile)
        assertThrows(IOException::class.java) { store.rename(id, "改名") }
        val marker = File(root, "$id.deleting")
        assertTrue(marker.isFile)
        assertFalse(File(root, "$id.properties").exists())
        val final = active.stop()
        // 旧标记要保留到所有文件都删除成功。其他记录能正常恢复。
        assertEquals(listOf(final), RecordStore(root).records.value)
        assertTrue(marker.isFile)
        check(block.delete() && file.delete())
        file.writeText("恢复为文件")
        assertEquals(listOf(final), RecordStore(root).records.value)
        assertFalse(marker.exists())
        assertFalse(csv.exists())
        assertFalse(file.exists())
    }

    @Test fun `subscribers may reenter between batches without dropping a rename or a live row`() = runBlocking {
        val store = RecordStore(temp.newFolder())
        val keep = store.start(null, null, "甲", columns, attachment).stop().id
        val ids = List(66) { store.start(null, null, "测试", columns).stop().id }.toSet()
        val active = store.start(null, null, "丙", columns)
        val id = active.meta.value.id
        val old = store.records.value
        val reader = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            store.records.drop(1).first()
            store.rename(keep, "新名字")
            store.rename(id, "运行中")
        }
        withTimeout(10_000) {
            val work = async(Dispatchers.IO) { store.deleteSelected(ids) }
            repeat(300) { active.append(it * 10_000_000L, doubleArrayOf(it * 1.0)) }
            assertTrue(work.await().isEmpty())
            reader.join()
        }
        val done = active.stop()
        assertEquals(300L, done.rowCount)
        assertEquals("运行中", done.title)
        assertEquals("新名字", store.get(keep).title)
        assertEquals(68, old.size)
        assertEquals(listOf(done, store.get(keep)), store.records.value)
        assertTrue(store.deleteSelected(ids).isEmpty())
    }
}
