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
    fun `an older folder gets only the starters it has not had`() {
        dir.mkdirs()
        store().write(StoredScript("mine", "GUI l"), null)
        store().write(StoredScript("Win 打开项目主页", "mine too"), null)
        assertEquals(listOf("Mac 打开项目主页", "Win 打开项目主页", "mine"), names())
        assertEquals("mine too", store().load()[1].text)
        store().delete("Mac 打开项目主页")
        assertEquals(listOf("Win 打开项目主页", "mine"), names())
    }

    @Test
    fun `a renamed starter follows only when its text was not changed`() {
        val text = STARTER_SCRIPTS.first { it.name == "Win 打开项目主页" }.text
        for ((saved, expected) in listOf(text to "Win 打开项目主页", "GUI l" to "打开项目主页")) {
            dir.deleteRecursively()
            dir.mkdirs()
            File(dir, "starters").writeText("$STARTER_BATCH")
            store().write(StoredScript("打开项目主页", saved), null)
            store().write(StoredScript("mine", "GUI l"), null)
            File(dir, "starters").writeText("2")
            assertEquals(listOf("mine", expected), names())
            assertEquals(saved, store().load()[1].text)
        }
    }

    @Test
    fun `every windows starter is renamed in place`() {
        val old = STARTER_SCRIPTS.map { it.copy(name = if (it.name == "Win 打开项目主页") it.name else it.name.removePrefix("Win ")) }
        dir.mkdirs()
        File(dir, "starters").writeText("$STARTER_BATCH")
        old.asReversed().forEach { store().write(it, null) }
        assertEquals(old, store().load())
        File(dir, "starters").writeText("3")
        assertEquals(STARTER_SCRIPTS, store().load())
        assertTrue(STARTER_SCRIPTS.all { it.name.startsWith("Win ") || it.name.startsWith("Mac ") })
    }

    @Test
    fun `new ones go first and a rename keeps its place`() {
        dir.mkdirs()
        File(dir, "starters").writeText("$STARTER_BATCH")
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
