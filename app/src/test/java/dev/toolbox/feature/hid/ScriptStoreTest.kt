package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ScriptStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dir by lazy { File(folder.root, "scripts") }
    private fun store() = FileScriptStore(dir)
    private fun names() = store().load().map { it.name }

    @Test
    fun `starter scripts come once and all of them can run`() {
        assertEquals(STARTER_SCRIPTS, store().load())
        STARTER_SCRIPTS.forEach { assertTrue(it.name, canRun(parseDucky(it.text))) }
        STARTER_SCRIPTS.forEach { store().delete(it.name) }
        assertEquals(emptyList<StoredScript>(), store().load())
    }

    @Test
    fun `a folder without the mark gets the starters and keeps what is there`() {
        dir.mkdirs()
        store().write(StoredScript("mine", "GUI l"), null)
        store().write(StoredScript("Win 打开项目主页", "mine too"), null)
        assertEquals(STARTER_SCRIPTS.map { it.name }.toSet() + "mine", names().toSet())
        assertEquals("mine too", store().load().first { it.name == "Win 打开项目主页" }.text)
        store().delete("Mac 打开项目主页")
        assertEquals(STARTER_SCRIPTS.map { it.name }.toSet() + "mine" - "Mac 打开项目主页", names().toSet())
    }

    @Test
    fun `any mark of an older version counts as placed`() {
        for (mark in listOf("1", "2", "3", "4", "")) {
            dir.deleteRecursively()
            dir.mkdirs()
            File(dir, "starters").writeText(mark)
            store().write(StoredScript("mine", "GUI l"), null)
            assertEquals(mark, listOf("mine"), names())
        }
    }

    @Test
    fun `new ones go first and a rename keeps its place`() {
        dir.mkdirs()
        File(dir, "starters").writeText("1")
        for (n in listOf("a", "b", "c")) store().write(StoredScript(n, n), null)
        assertEquals(listOf("c", "b", "a"), names())
        store().write(StoredScript("z", "zz"), replacing = "b")
        assertEquals(listOf("c", "z", "a"), names())
        store().write(StoredScript("z", "again"), replacing = "z")
        assertEquals(StoredScript("z", "again"), store().load()[1])
        store().delete("c")
        assertEquals(listOf("z", "a"), names())
        assertEquals(setOf("z.txt", "a.txt", "order", "starters"), dir.list().orEmpty().toSet())
    }

    @Test
    fun `names are safe as file names and never collide`() {
        assertEquals("abc", cleanScriptName(" ../a:b*c. "))
        assertEquals("", cleanScriptName("///"))
        assertEquals(MAX_SCRIPT_NAME, cleanScriptName("x".repeat(100)).length)
        // 不把表情切成两半：半个字符不能做文件名
        assertEquals("x".repeat(MAX_SCRIPT_NAME - 1), cleanScriptName("x".repeat(MAX_SCRIPT_NAME - 1) + "\uD83D\uDE00"))
        assertEquals("锁屏", freeScriptName("锁屏", listOf("截图")))
        assertEquals("Lock 3", freeScriptName("Lock", listOf("lock", "Lock 2")))
        assertEquals(MAX_SCRIPT_NAME, freeScriptName("x".repeat(40), listOf("x".repeat(40))).length)
    }

    @Test
    fun `only text is accepted`() {
        assertEquals("GUI r", decodeScript("\uFEFFGUI r".toByteArray()))
        assertNull(decodeScript(byteArrayOf(65, 0, 66)))
        assertNull(decodeScript(byteArrayOf(0xC3.toByte(), 0x28)))
    }
}
