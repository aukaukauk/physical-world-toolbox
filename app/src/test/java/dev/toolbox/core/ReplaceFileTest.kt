package dev.toolbox.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ReplaceFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the new content replaces the old and no temporary file stays`() {
        val file = File(folder.root, "a.txt")
        replaceFile(file) { it.write("第一版，长一些") }
        replaceFile(file) { it.write("第二版") }
        assertEquals("第二版", file.readText())
        assertArrayEquals(arrayOf("a.txt"), folder.root.list())
    }

    @Test
    fun `a failed write keeps the old content`() {
        val file = File(folder.root, "a.txt")
        replaceFile(file) { it.write("旧") }
        assertThrows(IOException::class.java) {
            replaceFile(file) {
                it.write("新")
                throw IOException("full")
            }
        }
        assertEquals("旧", file.readText())
        assertArrayEquals(arrayOf("a.txt"), folder.root.list())
    }
}
