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
        var indexFails = false
        var remoteFails = false
        override fun loadIndex() = index
        override fun saveIndex(index: LibraryIndex) {
            if (indexFails) throw IOException("清单写满")
            this.index = index
            saves++
        }
        override fun readRemote(id: String) = files[id]
        override fun writeRemote(id: String, text: String) {
            if (remoteFails) throw IOException("写入原文失败")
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
    fun `a failed read never becomes a new empty library even with a pending picker result`() = runTest(dispatcher) {
        for (failure in listOf(IOException("busy"), IllegalStateException("closed"))) {
            val old = RemoteEntry("old", "客厅", "客厅.ir", 4, "NEC")
            val data = MemoryStore(LibraryIndex(listOf(old)))
            data.files["old"] = tvFile
            var failed = true
            val store = object : IrLibraryStore by data {
                override fun loadIndex(): LibraryIndex = if (failed) throw failure else data.loadIndex()
            }
            val vm = viewModel(FakeEmitter(scheduler), store, StandardTestDispatcher(scheduler))
            val key = LibrarySignal("电源", SignalBody.Parsed("NEC", 4, 8))
            vm.import(FakeDocument("TV.ir", tvFile))
            vm.saveSignal(key, SaveTarget.New("电视")) { error("不应报告保存成功") }
            advanceUntilIdle()
            assertFalse(vm.state.value.loaded || vm.state.value.canImport || vm.state.value.importing)
            assertTrue(vm.state.value.loadFailed)
            assertEquals(SaveNotice.Failed(SaveFailure.LOAD_FAILED), vm.state.value.saveNotice)
            assertEquals(0, data.saves)
            assertEquals(mapOf("old" to tvFile), data.files)
            failed = false
            vm.retryLoad()
            vm.retryLoad()
            vm.saveSignal(key, SaveTarget.New("电视"))
            advanceUntilIdle()
            assertFalse(vm.state.value.loadFailed)
            assertTrue(vm.state.value.loaded)
            assertEquals(listOf("客厅", "电视"), data.index.remotes.map { it.title })
            vm.openRemote("old")
            advanceUntilIdle()
            assertEquals(4, vm.state.value.open?.signals?.size)
        }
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

    // ── 编辑 ──

    @Test
    fun `while editing a tap selects the key instead of sending`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.startEditing()
        assertTrue(vm.state.value.editing)
        assertEquals(0, vm.state.value.selectedKey)
        vm.tapSignal(3)
        advanceUntilIdle()
        assertEquals(3, vm.state.value.selectedKey)
        assertEquals("Odd", vm.state.value.shown?.name)
        assertTrue(emitter.starts.isEmpty())
        vm.finishEditing()
        vm.tapSignal(0)
        advanceUntilIdle()
        assertEquals(1, emitter.starts.size)
    }

    @Test
    fun `renaming the file updates the list and the index on disk`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.startEditing()
        vm.renameRemote("  客厅电视 ")
        vm.renameRemote("   ")
        advanceUntilIdle()
        assertEquals("客厅电视", vm.state.value.open?.title)
        assertEquals("客厅电视", store.index.remote(id)?.title)
    }

    @Test
    fun `renaming a key is written once typing settles`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        val original = store.files.getValue(id)
        vm.startEditing()
        vm.renameSignal(0, "电")
        vm.renameSignal(0, "电源")
        advanceTimeBy(RENAME_SETTLE_MILLIS / 2)
        assertEquals(original, store.files.getValue(id))
        advanceTimeBy(RENAME_SETTLE_MILLIS)
        val saved = (parseRemoteFile(store.files.getValue(id)) as ParseResult.Ok).remote.signals
        assertEquals(listOf("电源", "Vol_up", "Rc5", "Odd"), saved.map { it.name })
        assertEquals("电源", vm.state.value.open?.signals?.first()?.name)
    }

    @Test
    fun `finishing the edit writes a pending rename at once`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.startEditing()
        vm.renameSignal(1, "音量加")
        vm.finishEditing()
        advanceTimeBy(1)
        val saved = (parseRemoteFile(store.files.getValue(id)) as ParseResult.Ok).remote.signals
        assertEquals("音量加", saved[1].name)
        assertFalse(vm.state.value.editing)
    }

    @Test
    fun `deleting a key needs a second tap and keeps at least one key`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.startEditing()
        vm.tapSignal(1)
        vm.deleteSelectedKey()
        assertTrue(vm.state.value.keyDeleteArmed)
        assertEquals(4, vm.state.value.open?.signals?.size)
        vm.deleteSelectedKey()
        advanceTimeBy(1)
        assertEquals(listOf("Power", "Rc5", "Odd"), vm.state.value.open?.signals?.map { it.name })
        assertEquals(1, vm.state.value.selectedKey)
        assertEquals(3, store.index.remote(id)?.count)
        val saved = (parseRemoteFile(store.files.getValue(id)) as ParseResult.Ok).remote.signals
        assertEquals(3, saved.size)

        // 等确认过期，第二次点不删
        vm.deleteSelectedKey()
        advanceTimeBy(DELETE_CONFIRM_MILLIS + 1)
        assertFalse(vm.state.value.keyDeleteArmed)
        vm.deleteSelectedKey()
        assertEquals(3, vm.state.value.open?.signals?.size)

        // 删到只剩一个就不能再删
        repeat(2) {
            vm.deleteSelectedKey()
            vm.deleteSelectedKey()
        }
        vm.deleteSelectedKey()
        vm.deleteSelectedKey()
        assertEquals(1, vm.state.value.open?.signals?.size)
        assertFalse(vm.state.value.keyDeleteArmed)
    }

    // ── 从「手动」存键 ──

    @Test
    fun `new remote and import only succeed after both files are committed`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val key = LibrarySignal("开", SignalBody.Parsed("NEC", 4, 8))
        store.indexFails = true
        vm.saveSignal(key, SaveTarget.New("电视")) { error("尚未写入索引") }
        assertEquals(SaveNotice.Failed(SaveFailure.SAVE_FAILED), vm.state.value.saveNotice)
        vm.import(FakeDocument("TV.ir", tvFile))
        assertEquals(LibraryNotice.ImportFailed(ImportFailure.SAVE_FAILED), vm.state.value.notice)
        assertTrue(store.files.isEmpty() && vm.state.value.remotes.isEmpty())
        store.indexFails = false
        vm.saveSignal(key, SaveTarget.New("电视")) { id -> assertEquals(id, store.index.remotes.single().id) }
        assertEquals(1, store.files.size)
    }

    @Test
    fun `failed append leaves the original keys and count intact for retry`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        val key = LibrarySignal("开", SignalBody.Parsed("NEC", 4, 8))
        for (failIndex in listOf(true, false)) {
            store.indexFails = failIndex
            store.remoteFails = !failIndex
            vm.saveSignal(key, SaveTarget.Existing(id)) { error("未写入") }
            assertEquals(SaveNotice.Failed(SaveFailure.SAVE_FAILED), vm.state.value.saveNotice)
            assertEquals(tvFile, store.files[id])
            assertEquals(4, store.index.remote(id)?.count)
            assertEquals(4, vm.state.value.open?.signals?.size)
        }
        store.remoteFails = false
        vm.saveSignal(key, SaveTarget.Existing(id))
        assertEquals(5, store.index.remote(id)?.count)
        assertEquals(5, vm.state.value.open?.signals?.size)
    }

    @Test
    fun `an index failure on delete keeps the original remote available`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        store.indexFails = true
        repeat(2) { vm.deleteRemote() }
        assertEquals(LibraryNotice.DeleteFailed, vm.state.value.notice)
        assertEquals(id, vm.state.value.remotes.single().id)
        assertEquals(tvFile, store.files[id])
        val reopened = viewModel(FakeEmitter(scheduler), store)
        reopened.openRemote(id)
        assertEquals(4, reopened.state.value.open?.signals?.size)
    }

    @Test
    fun `picker and manual save at the same clock instant cannot claim one ID`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store, StandardTestDispatcher(scheduler))
        advanceUntilIdle()
        vm.import(FakeDocument("电视.ir", tvFile))
        vm.saveSignal(LibrarySignal("开", SignalBody.Parsed("NEC", 4, 8)), SaveTarget.New("空调"))
        advanceUntilIdle()
        assertEquals(setOf("电视", "空调"), store.index.remotes.map { it.title }.toSet())
        assertEquals(2, store.files.size)
        for (entry in vm.state.value.remotes) {
            val remote = (parseRemoteFile(store.files.getValue(entry.id)) as ParseResult.Ok).remote
            assertEquals(entry.count, remote.signals.size)
        }
    }

    @Test
    fun `finishing a rename during append persists the merged keys and title once`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store, StandardTestDispatcher(scheduler))
        vm.import(FakeDocument("电视.ir", tvFile))
        advanceUntilIdle()
        val id = store.index.remotes.single().id
        vm.openRemote(id)
        advanceUntilIdle()
        vm.saveSignal(LibrarySignal("开", SignalBody.Parsed("NEC", 4, 8)), SaveTarget.Existing(id))
        vm.startEditing()
        repeat(30) { vm.renameRemote("客厅 $it") }
        vm.renameSignal(0, "回放")
        vm.finishEditing()
        vm.closeRemote()
        vm.openRemote(id)
        advanceUntilIdle()
        assertEquals(3, store.saves)
        assertEquals("客厅 29", store.index.remote(id)?.title)
        assertEquals(5, store.index.remote(id)?.count)
        val signals = vm.state.value.open!!.signals
        assertEquals("回放", signals.first().name)
        assertEquals("开", signals.last().name)
        assertEquals(signals.map { it.signal }, (parseRemoteFile(store.files.getValue(id)) as ParseResult.Ok).remote.signals)
    }

    @Test
    fun `failed edit is retained and retried on leaving the editor`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.startEditing()
        store.remoteFails = true
        vm.renameRemote("书房")
        vm.renameSignal(0, "电源")
        advanceUntilIdle()
        assertTrue(vm.state.value.writeFailed)
        assertEquals("TV", store.index.remote(id)?.title)
        assertEquals(tvFile, store.files[id])
        store.remoteFails = false
        vm.finishEditing()
        advanceUntilIdle()
        assertFalse(vm.state.value.writeFailed)
        assertEquals("书房", store.index.remote(id)?.title)
        assertTrue(store.files.getValue(id).contains("name: 电源"))
    }

    @Test
    fun `saving to a new file creates a one-key file`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        var savedTo: String? = null
        vm.saveSignal(LibrarySignal("NEC 04/08", SignalBody.Parsed("NEC", 4, 8)), SaveTarget.New("  "), onSaved = { savedTo = it })
        advanceUntilIdle()
        val entry = vm.state.value.remotes.single()
        assertEquals(entry.id, savedTo)
        assertEquals("遥控器 1", entry.title)
        assertEquals(1, entry.count)
        assertEquals("NEC", entry.protocol)
        assertEquals(SaveNotice.Saved(entry.id, "遥控器 1", "NEC 04/08"), vm.state.value.saveNotice)
        assertEquals(1, vm.state.value.saveSeq)
        assertEquals(entry, store.index.remotes.single())
        val saved = (parseRemoteFile(store.files.getValue(entry.id)) as ParseResult.Ok).remote.signals
        assertEquals(listOf(LibrarySignal("NEC 04/08", SignalBody.Parsed("NEC", 4, 8))), saved)
    }

    @Test
    fun `saving to an existing file appends a key`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        vm.import(FakeDocument("TV.ir", tvFile))
        advanceUntilIdle()
        val id = vm.state.value.remotes.single().id
        vm.saveSignal(LibrarySignal("Mute", SignalBody.Parsed("NEC", 4, 9)), SaveTarget.Existing(id))
        advanceUntilIdle()
        assertEquals(5, store.index.remote(id)?.count)
        val saved = (parseRemoteFile(store.files.getValue(id)) as ParseResult.Ok).remote.signals
        assertEquals("Mute", saved.last().name)

        // 打开着的文件跟着多一个键
        vm.openRemote(id)
        vm.saveSignal(LibrarySignal("Mute2", SignalBody.Parsed("NEC", 4, 10)), SaveTarget.Existing(id))
        advanceUntilIdle()
        assertEquals(6, vm.state.value.open?.signals?.size)
    }

    @Test
    fun `saving fails cleanly when the list is full or the file is gone`() = runTest(dispatcher) {
        val full = LibraryIndex((1..MAX_REMOTES).map { RemoteEntry("r$it", "R$it", "", 1, "NEC") })
        val vm = viewModel(FakeEmitter(scheduler), MemoryStore(full))
        advanceUntilIdle()
        val key = LibrarySignal("k", SignalBody.Parsed("NEC", 1, 2))
        vm.saveSignal(key, SaveTarget.New("x"))
        advanceUntilIdle()
        assertEquals(SaveNotice.Failed(SaveFailure.FULL), vm.state.value.saveNotice)
        // 索引里有、原文没了
        vm.saveSignal(key, SaveTarget.Existing("r1"))
        advanceUntilIdle()
        assertEquals(SaveNotice.Failed(SaveFailure.LOST), vm.state.value.saveNotice)
        assertEquals(2, vm.state.value.saveSeq)
        assertFalse(vm.state.value.saving)
    }
}
