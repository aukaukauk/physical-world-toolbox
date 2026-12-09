package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class IrLibraryViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scheduler: TestCoroutineScheduler get() = dispatcher.scheduler

    /** 假的发射头：阻塞到这一段发完，记下开始时刻；[failOn] 里的第几次（从 0 数）抛异常。 */
    private class FakeEmitter(
        private val scheduler: TestCoroutineScheduler,
        override val hasEmitter: Boolean = true,
        override val carrierRanges: List<IntRange> = listOf(30_000..57_000),
        private val failOn: Set<Int> = emptySet(),
    ) : LibraryEmitter {
        val starts = mutableListOf<Long>()
        val patterns = mutableListOf<IrPattern>()
        override suspend fun transmit(pattern: IrPattern) {
            val index = starts.size
            starts += scheduler.currentTime
            patterns += pattern
            delay(pattern.totalMicros / 1000)
            if (index in failOn) throw IllegalArgumentException("红外发射器未报告对该载波频率的支持")
        }
    }

    private class MemoryStore(var index: LibraryIndex = LibraryIndex()) : IrLibraryStore {
        val files = mutableMapOf<String, String>()
        var saves = 0
        override fun loadIndex() = index
        override fun saveIndex(index: LibraryIndex) {
            this.index = index
            saves++
        }
        override fun readRemote(id: String) = files[id]
        override fun writeRemote(id: String, text: String) {
            files[id] = text
        }
        override fun deleteRemote(id: String) {
            files.remove(id)
        }
    }

    private class FakeDocument(
        private val name: String?,
        private val text: String = "",
        private val bytes: ByteArray = text.toByteArray(),
        private val fail: Boolean = false,
    ) : ImportDocument {
        override fun displayName() = name
        override fun readBytes(limit: Int): ByteArray? {
            if (fail) throw IOException("gone")
            return readCapped(ByteArrayInputStream(bytes), limit)
        }
    }

    /** 四个键：两个 NEC、一个 RC5、一个这一版不会发的 JVC。 */
    private val tvFile = listOf(
        "Filetype: IR signals file",
        "Version: 1",
        "name: Power",
        "type: parsed",
        "protocol: NEC",
        "address: 04 00 00 00",
        "command: 08 00 00 00",
        "name: Vol_up",
        "type: parsed",
        "protocol: NEC",
        "address: 04 00 00 00",
        "command: 02 00 00 00",
        "name: Rc5",
        "type: parsed",
        "protocol: RC5",
        "address: 01 00 00 00",
        "command: 0C 00 00 00",
        "name: Odd",
        "type: parsed",
        "protocol: JVC",
        "address: 03 00 00 00",
        "command: 17 00 00 00",
    ).joinToString("\n")

    private val power = IrEncoder.encode(IrCode(IrProtocol.NEC, 4, 8))
    private val volUp = IrEncoder.encode(IrCode(IrProtocol.NEC, 4, 2))

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(
        emitter: LibraryEmitter,
        store: IrLibraryStore = MemoryStore(),
        io: CoroutineDispatcher = dispatcher,
    ) = IrLibraryViewModel(
        emitter = emitter,
        store = store,
        wallMillis = { 1_700_000_000_000L },
        untitled = { "遥控器 $it" },
        io = io,
    )

    /** 导入示例文件并打开它。 */
    private fun IrLibraryViewModel.importAndOpen(): String {
        import(FakeDocument("TV.ir", tvFile))
        val id = state.value.remotes.single().id
        openRemote(id)
        return id
    }

    @Test
    fun `without an emitter the page knows from the first frame`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler, hasEmitter = false, carrierRanges = emptyList()))
        assertFalse(vm.state.value.hasEmitter)
    }

    @Test
    fun `the saved index is read at start`() = runTest(dispatcher) {
        val store = MemoryStore(LibraryIndex(remotes = listOf(RemoteEntry("a", "电视", "tv.ir", 4, "NEC"))))
        val vm = viewModel(FakeEmitter(scheduler), store)
        assertTrue(vm.state.value.loaded)
        assertEquals("电视", vm.state.value.remotes.single().title)
    }

    @Test
    fun `importing a file saves it and reports what was found`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        vm.import(FakeDocument("TV.ir", tvFile))
        val s = vm.state.value
        assertFalse(s.importing)
        val entry = s.remotes.single()
        assertEquals("TV", entry.title)
        assertEquals("TV.ir", entry.fileName)
        assertEquals(4, entry.count)
        assertEquals("NEC", entry.protocol)
        assertEquals(LibraryNotice.Imported("TV", 4, 1, emptyList(), false), s.notice)
        assertEquals(tvFile, store.files[entry.id])
        assertEquals(s.index, store.index)
    }

    @Test
    fun `a file without a name gets a numbered title`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.import(FakeDocument(null, tvFile))
        assertEquals("遥控器 1", vm.state.value.remotes.single().title)
        assertEquals("", vm.state.value.remotes.single().fileName)
    }

    @Test
    fun `import failures are reported and nothing is saved`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        vm.import(FakeDocument("big.ir", bytes = ByteArray(MAX_IMPORT_BYTES + 1)))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.TOO_LARGE), vm.state.value.notice)
        vm.import(FakeDocument("x.ir", fail = true))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.UNREADABLE), vm.state.value.notice)
        vm.import(FakeDocument("x.txt", "hello"))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.NOT_RECOGNISED), vm.state.value.notice)
        vm.import(FakeDocument("x.ir", ""))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.EMPTY), vm.state.value.notice)
        vm.onPickerMissing()
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.NO_PICKER), vm.state.value.notice)
        // 同样的失败再来一次也是一条新结果（触感靠序号认）
        val seq = vm.state.value.noticeSeq
        vm.onPickerMissing()
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.NO_PICKER), vm.state.value.notice)
        assertEquals(seq + 1, vm.state.value.noticeSeq)
        assertTrue(vm.state.value.remotes.isEmpty())
        assertEquals(0, store.saves)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a full library refuses another import`() = runTest(dispatcher) {
        val full = LibraryIndex(remotes = List(MAX_REMOTES) { RemoteEntry("r$it", "t$it", "f", 1, null) })
        val vm = viewModel(FakeEmitter(scheduler), MemoryStore(full))
        vm.import(FakeDocument("TV.ir", tvFile))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.FULL), vm.state.value.notice)
        assertEquals(MAX_REMOTES, vm.state.value.remotes.size)
    }

    @Test
    fun `a file picked before the index is read is imported once it is`() = runTest(dispatcher) {
        // 页面重建后，系统选择器的结果比读索引先到，而且只送这一次
        val store = MemoryStore(LibraryIndex(remotes = listOf(RemoteEntry("a", "电视", "tv.ir", 4, "NEC"))))
        val vm = viewModel(FakeEmitter(scheduler), store, io = StandardTestDispatcher(scheduler))
        assertFalse(vm.state.value.loaded)
        vm.import(FakeDocument("TV.ir", tvFile))
        assertTrue(vm.state.value.importing)
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.loaded)
        assertFalse(s.importing)
        assertEquals(listOf("电视", "TV"), s.remotes.map { it.title })
        assertEquals(LibraryNotice.Imported("TV", 4, 1, emptyList(), false), s.notice)
        assertEquals(s.index, store.index)
    }

    @Test
    fun `a file picked before a full index is read is refused as full`() = runTest(dispatcher) {
        val full = LibraryIndex(remotes = List(MAX_REMOTES) { RemoteEntry("r$it", "t$it", "f", 1, null) })
        val store = MemoryStore(full)
        val vm = viewModel(FakeEmitter(scheduler), store, io = StandardTestDispatcher(scheduler))
        vm.import(FakeDocument("TV.ir", tvFile))
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.importing)
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.FULL), s.notice)
        assertEquals(MAX_REMOTES, s.remotes.size)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `tapping a key sends it once and marks that cell while sending`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        assertEquals(4, vm.state.value.open?.signals?.size)
        vm.tapSignal(0)
        assertEquals(0, vm.state.value.sendingSignal)
        assertEquals("Power", vm.state.value.lastSent?.signal?.name)
        advanceUntilIdle()
        assertEquals(listOf(power), emitter.patterns)
        assertNull(vm.state.value.sendingSignal)
        // 发完了、回到列表，主读数区还留着刚发的键；删掉这个遥控器才清掉
        vm.closeRemote()
        assertEquals("TV", vm.state.value.lastSent?.remoteTitle)
        vm.openRemote(vm.state.value.remotes.single().id)
        vm.deleteRemote()
        vm.deleteRemote()
        assertNull(vm.state.value.lastSent)
    }

    @Test
    fun `an unsendable key does nothing`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapSignal(3)
        advanceUntilIdle()
        assertTrue(emitter.patterns.isEmpty())
    }

    @Test
    fun `RC5 flips its toggle bit on every press`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapSignal(2)
        advanceUntilIdle()
        vm.tapSignal(2)
        advanceUntilIdle()
        assertEquals(2, emitter.patterns.size)
        assertNotEquals(emitter.patterns[0], emitter.patterns[1])
        assertEquals(36_000, emitter.patterns[0].carrierHz)
    }

    @Test
    fun `a failed send shows the reason and the next one clears it`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, failOn = setOf(0))
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapSignal(0)
        advanceUntilIdle()
        assertEquals("红外发射器未报告对该载波频率的支持", vm.state.value.failure)
        vm.tapSignal(1)
        assertNull(vm.state.value.failure)
        advanceUntilIdle()
        assertNull(vm.state.value.failure)
    }

    @Test
    fun `deleting a remote needs a second tap within three seconds`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.deleteRemote()
        assertTrue(vm.state.value.deleteArmed)
        advanceTimeBy(3_001)
        assertFalse(vm.state.value.deleteArmed)
        vm.deleteRemote()
        vm.deleteRemote()
        val s = vm.state.value
        assertNull(s.open)
        assertTrue(s.remotes.isEmpty())
        assertEquals(LibraryNotice.Deleted("TV"), s.notice)
        assertFalse(id in store.files)
        assertEquals(LibraryIndex(), store.index)
    }

    @Test
    fun `a remote whose file is gone opens marked lost and can be deleted`() = runTest(dispatcher) {
        val store = MemoryStore(LibraryIndex(remotes = listOf(RemoteEntry("a", "电视", "tv.ir", 4, "NEC"))))
        val vm = viewModel(FakeEmitter(scheduler), store)
        vm.openRemote("a")
        val open = vm.state.value.open
        assertTrue(open?.lost == true)
        vm.deleteRemote()
        vm.deleteRemote()
        assertTrue(vm.state.value.remotes.isEmpty())
    }

    @Test
    fun `closing a remote stops what is queued`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapSignal(0)
        vm.tapSignal(1)
        vm.closeRemote()
        advanceUntilIdle()
        assertEquals(1, emitter.starts.size)
        val s = vm.state.value
        assertNull(s.open)
        assertNull(s.sendingSignal)
    }

    @Test
    fun `reading stops as soon as a file is too large`() {
        assertEquals(null, readCapped(ByteArrayInputStream(ByteArray(20_000)), 10_000))
        assertEquals(10_000, readCapped(ByteArrayInputStream(ByteArray(10_000)), 10_000)?.size)
        assertEquals(0, readCapped(ByteArrayInputStream(ByteArray(0)), 10)?.size)
    }

    @Test
    fun `readImport decodes UTF-8 and maps parse errors`() {
        val ok = readImport(FakeDocument("电视.ir", tvFile.replace("Power", "电源")))
        assertTrue(ok is ImportRead.Ok)
        assertEquals("电源", (ok as ImportRead.Ok).remote.signals.first().name)
        assertEquals("电视.ir", ok.displayName)
        assertEquals(
            ImportRead.Failed(ImportFailure.NO_SIGNALS),
            readImport(FakeDocument("x.ir", "Filetype: IR signals file\nVersion: 1\n")),
        )
    }
}
