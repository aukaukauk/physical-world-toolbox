package dev.toolbox.feature.irlibrary

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileIrLibraryStoreTest {
    @get:Rule val root = TemporaryFolder()

    @Test
    fun `missing index is empty but existing unreadable index fails`() {
        val store = FileIrLibraryStore({ root.root })
        assertEquals(LibraryIndex(), store.loadIndex())
        root.newFolder("index.txt")
        assertThrows(IOException::class.java) { store.loadIndex() }
    }

    @Test
    fun `replacement failure keeps original index and remote and cleans temporary files`() {
        val dir = File(root.root, "library")
        val original = FileIrLibraryStore({ dir })
        val index = LibraryIndex(listOf(RemoteEntry("old", "电视", "TV.ir", 1, "NEC")))
        original.saveIndex(index)
        original.writeRemote("old", "开")
        val broken = FileIrLibraryStore({ dir }) { tmp, _ ->
            check(tmp.parentFile == dir && tmp.isFile && tmp.length() > 0L)
            throw IOException("无法替换")
        }
        assertThrows(IOException::class.java) { broken.saveIndex(LibraryIndex()) }
        assertThrows(IOException::class.java) { broken.writeRemote("old", "关") }
        assertEquals(index, original.loadIndex())
        assertEquals("开", original.readRemote("old"))
        assertEquals(setOf("index.txt", "r_old.txt"), dir.list()!!.toSet())
        original.writeRemote("old", "开关")
        original.saveIndex(LibraryIndex())
        assertEquals("开关", original.readRemote("old"))
        assertEquals(LibraryIndex(), original.loadIndex())
    }
}
