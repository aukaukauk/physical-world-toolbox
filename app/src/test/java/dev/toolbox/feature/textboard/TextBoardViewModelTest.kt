package dev.toolbox.feature.textboard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TextBoardViewModelTest {

    /** 记在内存里的假存储，记下每次存了什么。 */
    private class FakeStore(var stored: List<String>? = null, var palette: String? = null) : TextBoardStore {
        val saves = mutableListOf<List<String>>()
        override fun loadPhrases(): List<String>? = stored

        override fun savePhrases(phrases: List<String>) {
            stored = phrases
            saves += phrases
        }

        override fun loadPalette(): String? = palette

        override fun savePalette(name: String) {
            palette = name
        }
    }

    private val main = UnconfinedTestDispatcher()
    private val defaults = listOf("谢谢", "请稍等")

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(store: TextBoardStore = FakeStore()) = TextBoardViewModel(store, defaults, ioDispatcher = main)

    @Test
    fun `defaults show until the list is changed once, an emptied list stays empty`() = runTest(main) {
        val store = FakeStore()
        val vm = viewModel(store)
        assertEquals(defaults, vm.state.value.phrases)
        // 只是读出来，不回写
        assertTrue(store.saves.isEmpty())
        defaults.forEach(vm::deletePhrase)
        assertEquals(emptyList<String>(), store.stored)
        assertEquals(emptyList<String>(), viewModel(store).state.value.phrases)
    }

    @Test
    fun `a saved phrase goes first, blanks and repeats are ignored`() = runTest(main) {
        val store = FakeStore(listOf("你好"))
        val vm = viewModel(store)
        vm.savePhrase("  这个多少钱？ ")
        vm.savePhrase("你好")
        vm.savePhrase("   ")
        assertEquals(listOf("这个多少钱？", "你好"), vm.state.value.phrases)
        assertEquals(1, store.saves.size)
    }

    @Test
    fun `saving before the stored list is read does not overwrite it`() = runTest(main) {
        val store = FakeStore(listOf("你好"))
        val io = StandardTestDispatcher(testScheduler)
        val vm = TextBoardViewModel(store, defaults, ioDispatcher = io)
        vm.savePhrase("谢谢")
        assertTrue(store.saves.isEmpty())
        runCurrent()
        assertEquals(listOf("你好"), vm.state.value.phrases)
    }

    @Test
    fun `deleting the last phrase leaves edit mode`() = runTest(main) {
        val vm = viewModel(FakeStore(listOf("你好")))
        vm.setEditing(true)
        assertTrue(vm.state.value.editingPhrases)
        vm.deletePhrase("你好")
        assertFalse(vm.state.value.editingPhrases)
        vm.setEditing(true)
        assertFalse(vm.state.value.editingPhrases)
    }

    @Test
    fun `clear can be undone once within five seconds`() = runTest(main) {
        val vm = viewModel()
        vm.onCleared("我想问一下")
        assertTrue(vm.state.value.canUndo)
        assertEquals("我想问一下", vm.undoClear())
        assertFalse(vm.state.value.canUndo)
        assertNull(vm.undoClear())

        vm.onCleared("第二句")
        advanceTimeBy(TextBoardViewModel.UNDO_MILLIS + 1)
        assertFalse(vm.state.value.canUndo)
        assertNull(vm.undoClear())
    }

    @Test
    fun `a second clear restarts the undo time`() = runTest(main) {
        val vm = viewModel()
        vm.onCleared("一")
        advanceTimeBy(TextBoardViewModel.UNDO_MILLIS - 1_000)
        vm.onCleared("二")
        advanceTimeBy(TextBoardViewModel.UNDO_MILLIS - 1_000)
        assertEquals("二", vm.undoClear())
    }

    @Test
    fun `four turns come back upright and the direction survives leaving`() = runTest(main) {
        val vm = viewModel()
        vm.show(" 你好 ")
        assertEquals("你好", vm.state.value.shown)
        vm.turn()
        vm.exitToTyping()
        vm.show("再见")
        assertEquals(1, vm.state.value.turns)
        repeat(3) { vm.turn() }
        assertEquals(0, vm.state.value.turns)
    }

    @Test
    fun `blank text is not shown`() = runTest(main) {
        val vm = viewModel()
        vm.show(" \n ")
        assertFalse(vm.state.value.showing)
    }

    @Test
    fun `back leaves the shown text first, then the phrase list, then the tool`() = runTest(main) {
        val vm = viewModel()
        vm.show("谢谢")
        assertTrue(vm.back())
        assertFalse(vm.state.value.showing)
        vm.openPhrases()
        vm.setEditing(true)
        assertTrue(vm.back())
        assertEquals(BoardPage.TYPE, vm.state.value.page)
        assertFalse(vm.state.value.editingPhrases)
        assertFalse(vm.back())
    }

    @Test
    fun `the chosen palette is remembered, an unknown stored name falls back to the default`() = runTest(main) {
        val store = FakeStore()
        val vm = viewModel(store)
        assertEquals(BoardPalette.PAPER, vm.state.value.palette)
        vm.setPalette(BoardPalette.DARK_YELLOW)
        assertEquals("DARK_YELLOW", store.palette)
        assertEquals(BoardPalette.DARK_YELLOW, viewModel(store).state.value.palette)

        assertEquals(BoardPalette.PAPER, viewModel(FakeStore(palette = "NEON")).state.value.palette)
    }

    @Test
    fun `picking a palette closes the choices, a tap on the text closes them before leaving`() = runTest(main) {
        val store = FakeStore()
        val vm = viewModel(store)
        vm.show("谢谢")
        vm.choosePalette()
        vm.setPalette(BoardPalette.DARK)
        assertFalse(vm.state.value.choosingPalette)

        // 点现在这套：只收起，不重复存
        store.palette = null
        vm.choosePalette()
        vm.setPalette(BoardPalette.DARK)
        assertFalse(vm.state.value.choosingPalette)
        assertNull(store.palette)

        vm.choosePalette()
        vm.exitToTyping()
        assertTrue(vm.state.value.showing)
        assertFalse(vm.state.value.choosingPalette)
        vm.exitToTyping()
        assertFalse(vm.state.value.showing)

        // 返回键直接离开展示；下次展示时是收起的
        vm.show("谢谢")
        vm.choosePalette()
        assertTrue(vm.back())
        assertFalse(vm.state.value.showing)
        vm.show("再见")
        assertFalse(vm.state.value.choosingPalette)
    }

    @Test
    fun `a palette picked before the stored one is read wins`() = runTest(main) {
        val store = FakeStore(palette = "DARK")
        val vm = TextBoardViewModel(store, defaults, ioDispatcher = StandardTestDispatcher(testScheduler))
        vm.setPalette(BoardPalette.YELLOW)
        runCurrent()
        assertEquals(BoardPalette.YELLOW, vm.state.value.palette)
        assertEquals("YELLOW", store.palette)
    }

    @Test
    fun `phrases survive encoding with line breaks and backslashes`() {
        val phrases = listOf("第一行\n第二行", "C:\\new", "结尾\\", "普通一句")
        assertEquals(phrases, PhraseCodec.decode(PhraseCodec.encode(phrases)))
        assertEquals(emptyList<String>(), PhraseCodec.decode(PhraseCodec.encode(emptyList())))
        assertEquals(listOf("一", "二"), PhraseCodec.decode("一\n\n二"))
    }
}
