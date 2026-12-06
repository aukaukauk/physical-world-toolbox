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
        nowMillis = { scheduler.currentTime },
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
        vm.tapCell(CellKey.Signal(0))
        assertTrue(vm.state.value.sending)
        assertEquals(0, vm.state.value.sendingSignal)
        advanceUntilIdle()
        assertEquals(listOf(power), emitter.patterns)
        assertFalse(vm.state.value.sending)
        assertNull(vm.state.value.sendingSignal)
    }

    @Test
    fun `an unsendable key does nothing`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapCell(CellKey.Signal(3))
        advanceUntilIdle()
        assertTrue(emitter.patterns.isEmpty())
    }

    @Test
    fun `RC5 flips its toggle bit on every press`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.tapCell(CellKey.Signal(2))
        advanceUntilIdle()
        vm.tapCell(CellKey.Signal(2))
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
        vm.tapCell(CellKey.Signal(0))
        advanceUntilIdle()
        assertEquals("红外发射器未报告对该载波频率的支持", vm.state.value.failure)
        vm.tapCell(CellKey.Signal(1))
        assertNull(vm.state.value.failure)
        advanceUntilIdle()
        assertNull(vm.state.value.failure)
    }

    /** 建一个宏：Power × 2，等 0.5 秒，再 Vol_up × 1，保存。 */
    private fun IrLibraryViewModel.saveSampleMacro() {
        selectTab(RemoteTab.MACROS)
        newMacro()
        setDraftName("开机加音量")
        tapCell(CellKey.Signal(0))
        stepDraftTimes(up = true)
        tapCell(CellKey.Signal(3)) // 发不了的键加不进去
        tapCell(CellKey.Signal(1))
        saveDraft()
    }

    @Test
    fun `a macro is edited, saved and kept in the index`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.saveSampleMacro()
        val s = vm.state.value
        assertNull(s.draft)
        val expected = Macro("开机加音量", id, listOf(MacroStep(0, 2, 500), MacroStep(1, 1, 500)))
        assertEquals(listOf(expected), s.macros)
        assertEquals(listOf(expected), store.index.macros)
        assertEquals(listOf(CellKey.Macro(0)), s.cells.map { it.key })
    }

    @Test
    fun `running a macro sends on time, reports progress and locks the other tabs`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.tapCell(CellKey.Macro(0))
        assertEquals(MacroRun(0, 0, 3), vm.state.value.macroRun)
        assertTrue(vm.state.value.keepAwake)
        assertEquals(setOf(RemoteTab.KEYS.ordinal, RemoteTab.TIMER.ordinal), vm.state.value.disabledTabs)
        vm.selectTab(RemoteTab.KEYS)
        assertEquals(RemoteTab.MACROS, vm.state.value.tab)
        advanceTimeBy(311)
        assertEquals(MacroRun(0, 1, 3), vm.state.value.macroRun)
        advanceUntilIdle()
        assertEquals(listOf(0L, 310L, 920L), emitter.starts)
        assertEquals(listOf(power, power, volUp), emitter.patterns)
        assertNull(vm.state.value.macroRun)
        assertFalse(vm.state.value.keepAwake)
    }

    @Test
    fun `stopping a macro or leaving the page stops further shots`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.tapCell(CellKey.Macro(0))
        advanceTimeBy(50)
        vm.stopMacro()
        advanceUntilIdle()
        assertEquals(listOf(0L), emitter.starts)
        assertNull(vm.state.value.macroRun)
        assertFalse(vm.state.value.sending)

        vm.tapCell(CellKey.Macro(0))
        advanceTimeBy(400)
        vm.stopAll()
        advanceUntilIdle()
        assertEquals(listOf(0L, 50L, 360L), emitter.starts)
        assertNull(vm.state.value.macroRun)
    }

    @Test
    fun `a macro that fails stops with the reason`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler, failOn = setOf(1))
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.tapCell(CellKey.Macro(0))
        advanceUntilIdle()
        assertEquals(2, emitter.starts.size)
        assertNull(vm.state.value.macroRun)
        assertEquals("红外发射器未报告对该载波频率的支持", vm.state.value.failure)
    }

    /** 选第一个键当目标、定 1 分钟。 */
    private fun IrLibraryViewModel.armTimer(target: CellKey = CellKey.Signal(0)) {
        selectTab(RemoteTab.TIMER)
        tapCell(target)
        repeat(TIMER_MINUTES_LADDER.size) { stepTimerMinutes(up = false) }
    }

    @Test
    fun `the timer counts down and sends its target at the deadline`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.armTimer()
        assertEquals(1, vm.state.value.timer.minutes)
        assertTrue(vm.state.value.canStartTimer)
        vm.toggleTimer()
        assertEquals(60_000L, vm.state.value.timer.remainingMillis)
        assertTrue(vm.state.value.keepAwake)
        // 倒计时期间点键不发、不能改分钟
        vm.stepTimerMinutes(up = true)
        assertEquals(1, vm.state.value.timer.minutes)
        advanceTimeBy(20_500)
        assertEquals(40_000L, vm.state.value.timer.remainingMillis)
        assertTrue(emitter.starts.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(60_000L), emitter.starts)
        assertEquals(listOf(power), emitter.patterns)
        assertNull(vm.state.value.timer.remainingMillis)
        assertEquals(TimerOutcome.SENT, vm.state.value.timer.outcome)
        assertFalse(vm.state.value.keepAwake)
    }

    @Test
    fun `a timer can fire a macro`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.armTimer(CellKey.Macro(0))
        vm.toggleTimer()
        advanceUntilIdle()
        assertEquals(listOf(60_000L, 60_310L, 60_920L), emitter.starts)
        assertEquals(TimerOutcome.SENT, vm.state.value.timer.outcome)
        assertNull(vm.state.value.macroRun)
    }

    @Test
    fun `stopping a macro the timer fired stops it for good`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.armTimer(CellKey.Macro(0))
        vm.toggleTimer()
        advanceTimeBy(60_100)
        assertEquals(listOf(60_000L), emitter.starts)
        assertTrue(vm.state.value.macroRun != null)
        vm.stopMacro()
        advanceUntilIdle()
        assertEquals(listOf(60_000L), emitter.starts)
        assertNull(vm.state.value.macroRun)
        assertFalse(vm.state.value.keepAwake)
        // 用户自己停的：不算发完，也不说定时被取消
        assertNull(vm.state.value.timer.outcome)
    }

    @Test
    fun `leaving the foreground while the timer's macro runs says the timer was cancelled`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.armTimer(CellKey.Macro(0))
        vm.toggleTimer()
        advanceTimeBy(60_100)
        assertFalse(vm.state.value.timer.running)
        vm.stopAll()
        advanceUntilIdle()
        assertEquals(listOf(60_000L), emitter.starts)
        assertNull(vm.state.value.macroRun)
        assertFalse(vm.state.value.keepAwake)
        assertEquals(TimerOutcome.CANCELLED, vm.state.value.timer.outcome)
    }

    @Test
    fun `leaving the foreground after the timer finished leaves its outcome alone`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.importAndOpen()
        vm.armTimer()
        vm.toggleTimer()
        advanceUntilIdle()
        vm.stopAll()
        assertEquals(TimerOutcome.SENT, vm.state.value.timer.outcome)
    }

    @Test
    fun `cancelling the timer sends nothing`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.armTimer()
        vm.toggleTimer()
        advanceTimeBy(10_000)
        vm.toggleTimer()
        advanceUntilIdle()
        assertTrue(emitter.starts.isEmpty())
        assertFalse(vm.state.value.timer.running)
        assertNull(vm.state.value.timer.outcome)
    }

    @Test
    fun `leaving the foreground cancels the timer and says so`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.armTimer()
        vm.toggleTimer()
        advanceTimeBy(10_000)
        vm.stopAll()
        advanceUntilIdle()
        assertTrue(emitter.starts.isEmpty())
        assertFalse(vm.state.value.timer.running)
        assertEquals(TimerOutcome.CANCELLED, vm.state.value.timer.outcome)
        // 打开的遥控器和选好的目标留着
        assertEquals(CellKey.Signal(0), vm.state.value.timer.target)
        assertTrue(vm.state.value.open != null)
    }

    @Test
    fun `the timer cannot start without a target`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.importAndOpen()
        vm.selectTab(RemoteTab.TIMER)
        vm.toggleTimer()
        assertFalse(vm.state.value.timer.running)
    }

    @Test
    fun `deleting a remote needs a second tap within three seconds`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(FakeEmitter(scheduler), store)
        val id = vm.importAndOpen()
        vm.saveSampleMacro()
        vm.deleteRemote()
        assertTrue(vm.state.value.deleteArmed)
        advanceTimeBy(3_001)
        assertFalse(vm.state.value.deleteArmed)
        vm.deleteRemote()
        vm.deleteRemote()
        val s = vm.state.value
        assertNull(s.open)
        assertTrue(s.remotes.isEmpty())
        assertTrue(s.index.macros.isEmpty())
        assertEquals(LibraryNotice.Deleted("TV"), s.notice)
        assertFalse(id in store.files)
        assertEquals(LibraryIndex(), store.index)
    }

    @Test
    fun `deleting a macro also clears a timer aimed at a macro`() = runTest(dispatcher) {
        val vm = viewModel(FakeEmitter(scheduler))
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.selectTab(RemoteTab.TIMER)
        vm.tapCell(CellKey.Macro(0))
        vm.selectTab(RemoteTab.MACROS)
        vm.deleteMacro(0)
        assertEquals(0, vm.state.value.macroDeleteArmed)
        vm.deleteMacro(0)
        assertTrue(vm.state.value.macros.isEmpty())
        assertNull(vm.state.value.timer.target)
    }

    @Test
    fun `a remote whose file is gone opens marked lost and can be deleted`() = runTest(dispatcher) {
        val store = MemoryStore(LibraryIndex(remotes = listOf(RemoteEntry("a", "电视", "tv.ir", 4, "NEC"))))
        val vm = viewModel(FakeEmitter(scheduler), store)
        vm.openRemote("a")
        val open = vm.state.value.open
        assertTrue(open?.lost == true)
        assertFalse(vm.state.value.canNewMacro)
        vm.deleteRemote()
        vm.deleteRemote()
        assertTrue(vm.state.value.remotes.isEmpty())
    }

    @Test
    fun `closing a remote stops what is running and drops the draft`() = runTest(dispatcher) {
        val emitter = FakeEmitter(scheduler)
        val vm = viewModel(emitter)
        vm.importAndOpen()
        vm.saveSampleMacro()
        vm.tapCell(CellKey.Macro(0))
        vm.closeRemote()
        advanceUntilIdle()
        assertEquals(1, emitter.starts.size)
        val s = vm.state.value
        assertNull(s.open)
        assertNull(s.macroRun)
        assertEquals(RemoteTab.KEYS, s.tab)
        assertFalse(s.keepAwake)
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
