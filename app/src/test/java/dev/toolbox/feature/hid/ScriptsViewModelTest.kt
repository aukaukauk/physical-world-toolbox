package dev.toolbox.feature.hid

import dev.toolbox.feature.irlibrary.ImportDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ScriptsViewModelTest {

    private class MemoryStore(vararg scripts: StoredScript) : ScriptStore {
        val saved = scripts.toMutableList()
        var fails = false

        override fun load() = saved.toList()

        override fun write(script: StoredScript, replacing: String?) {
            if (fails) throw IOException()
            val at = saved.indexOfFirst { it.name == replacing }
            if (at >= 0) saved[at] = script else saved.add(0, script)
        }

        override fun delete(name: String) {
            saved.removeAll { it.name == name }
        }
    }

    private class Doc(private val name: String?, private val bytes: ByteArray?) : ImportDocument {
        override fun displayName() = name
        override fun readBytes(limit: Int) = bytes?.takeIf { it.size <= limit }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val store = MemoryStore(StoredScript("one", "GUI l"), StoredScript("two", "ENTER"))
    private fun viewModel() = ScriptsViewModel(store, "未命名", dispatcher)
    private val ScriptsViewModel.names get() = state.value.scripts.map { it.name }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the first one is selected after loading`() {
        val vm = viewModel()
        assertEquals("one", vm.state.value.current?.name)
        vm.select("two")
        assertEquals("ENTER", vm.state.value.current?.text)
    }

    @Test
    fun `editing saves in place and follows a rename`() {
        val vm = viewModel()
        vm.select("two")
        vm.editCurrent()
        vm.setDraftName("three")
        vm.setDraftText("TAB")
        vm.finishEditing()
        assertEquals(listOf("one", "three"), vm.names)
        assertEquals("three", vm.state.value.selected)
        assertNull(vm.state.value.editing)
        assertEquals(listOf(StoredScript("one", "GUI l"), StoredScript("three", "TAB")), store.saved)
    }

    @Test
    fun `an empty new script leaves nothing behind`() {
        val vm = viewModel()
        vm.startNew()
        vm.setDraftName("x")
        vm.finishEditing()
        assertEquals(listOf("one", "two"), vm.names)
    }

    @Test
    fun `saving in the background keeps editing the same script`() {
        val vm = viewModel()
        vm.startNew()
        vm.setDraftText("TAB")
        vm.saveDraft()
        vm.setDraftText("SPACE")
        vm.finishEditing()
        assertEquals(listOf("未命名", "one", "two"), vm.names)
        assertEquals(StoredScript("未命名", "SPACE"), store.saved.first())
    }

    @Test
    fun `a taken name gets a number and an emptied name keeps the old one`() {
        val vm = viewModel()
        vm.startNew()
        vm.setDraftName("ONE")
        vm.setDraftText("TAB")
        vm.finishEditing()
        assertEquals("ONE 2", vm.state.value.selected)
        vm.editCurrent()
        vm.setDraftName(" ")
        vm.finishEditing()
        assertEquals("ONE 2", vm.state.value.selected)
    }

    @Test
    fun `deleting moves the selection to a neighbour`() {
        val vm = viewModel()
        vm.select("two")
        vm.editCurrent()
        vm.deleteDraft()
        assertEquals("one", vm.state.value.selected)
        vm.editCurrent()
        vm.deleteDraft()
        assertNull(vm.state.value.current)
        assertEquals(0, store.saved.size)
        // 一份都没有时，点纸面就是写新的
        vm.editCurrent()
        assertEquals(ScriptDraft(null, "", ""), vm.state.value.editing?.copy(id = 0))
    }

    @Test
    fun `imports take the file name and are selected`() {
        val vm = viewModel()
        vm.import(Doc("two.txt", "GUI r".toByteArray()))
        assertEquals("two 2", vm.state.value.selected)
        assertEquals("GUI r", vm.state.value.current?.text)
        vm.import(Doc(null, "TAB".toByteArray()))
        assertEquals("未命名", vm.state.value.selected)
    }

    @Test
    fun `imports that fail say why`() {
        val vm = viewModel()
        vm.import(Doc("a", byteArrayOf(0)))
        assertEquals(ScriptNotice.NOT_TEXT, vm.state.value.notice)
        vm.import(Doc("a", ByteArray(MAX_SCRIPT_BYTES + 1) { 65 }))
        assertEquals(ScriptNotice.TOO_BIG, vm.state.value.notice)
        vm.import(object : ImportDocument {
            override fun displayName(): String? = null
            override fun readBytes(limit: Int): ByteArray = throw SecurityException()
        })
        assertEquals(ScriptNotice.UNREADABLE, vm.state.value.notice)
        vm.select("one")
        assertNull(vm.state.value.notice)
        assertEquals(2, vm.names.size)
    }

    @Test
    fun `a failed save is reported`() {
        val vm = viewModel()
        store.fails = true
        vm.editCurrent()
        vm.setDraftText("TAB")
        vm.finishEditing()
        assertEquals(ScriptNotice.NOT_SAVED, vm.state.value.notice)
    }

    @Test
    fun `export writes what is on screen`() {
        val vm = viewModel()
        vm.editCurrent()
        vm.setDraftText("STRING 你好")
        val out = ByteArrayOutputStream()
        vm.export { out }
        assertEquals("STRING 你好", out.toString("UTF-8"))
        vm.export { null }
        assertEquals(ScriptNotice.NOT_EXPORTED, vm.state.value.notice)
    }
}
