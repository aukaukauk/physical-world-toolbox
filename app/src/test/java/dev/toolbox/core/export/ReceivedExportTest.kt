package dev.toolbox.core.export

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

class ReceivedExportTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `receipts with equal names have independent lifetimes`() {
        val cache = temp.root
        val name = "光谱.bin"
        val first = Exports.receive(cache, name, byteArrayOf(8))
        val second = Exports.receive(cache, name, byteArrayOf(9, 1))
        assertNotEquals(first, second)
        assertEquals(name, first.name)
        assertEquals(name, second.name)
        assertArrayEquals(byteArrayOf(8), first.readBytes())
        assertArrayEquals(byteArrayOf(9, 1), second.readBytes())
        val old = System.currentTimeMillis() - 26L * 3600 * 1000
        assertTrue(first.setLastModified(old))
        assertTrue(first.parentFile!!.setLastModified(old))
        val legacy = File(cache, "exports/older.csv").apply { writeText("old") }
        assertTrue(legacy.setLastModified(old))
        Exports.receive(cache, name, byteArrayOf(10))
        assertFalse(first.exists())
        assertFalse(first.parentFile!!.exists())
        assertFalse(legacy.exists())
        assertArrayEquals(byteArrayOf(9, 1), second.readBytes())
    }

    @Test
    fun `multiple stores can open the same cache at the same time`() {
        val cache = temp.root
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = List(40) { i ->
                pool.submit<File> { Exports.receive(cache, "a.bin", byteArrayOf(i.toByte())) }
            }
            val files = futures.map { it.get() }
            assertEquals(files.size, files.toSet().size)
            files.forEachIndexed { i, file -> assertArrayEquals(byteArrayOf(i.toByte()), file.readBytes()) }
        } finally {
            pool.shutdownNow()
        }
    }
}
