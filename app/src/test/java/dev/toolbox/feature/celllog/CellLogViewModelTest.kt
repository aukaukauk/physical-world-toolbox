package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.feature.celllog.CellLogFixtures.LAT0
import dev.toolbox.feature.celllog.CellLogFixtures.LON0
import dev.toolbox.feature.celllog.CellLogFixtures.bookOf
import dev.toolbox.feature.celllog.CellLogFixtures.loggedLte
import dev.toolbox.feature.celllog.CellLogFixtures.lte
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
import java.io.File
import java.io.IOException
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class CellLogViewModelTest {

    private class MemoryStore(private val result: LoadResult = LoadResult.Loaded(CellLogBook())) : CellLogStore {
        var saves = 0
        var saved: CellLogBook? = null
        var failing = false
        override fun load(): LoadResult = result
        override fun save(book: CellLogBook) {
            if (failing) throw IOException("满了")
            saves++
            saved = book
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val zone = ZoneId.of("Asia/Shanghai")

    /** 墙上时间的起点：2026-12-05 15:00 北京时间。 */
    private val wall0 = 1_796_454_000_000L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class Harness(
        val vm: CellLogViewModel,
        val cells: MutableSharedFlow<SimCellsSnapshot>,
        val fixes: MutableSharedFlow<LocationFix>,
        val store: MemoryStore,
        val approximateCalls: IntArray,
    )

    private fun TestScope.harness(
        store: MemoryStore = MemoryStore(),
        approximate: LocationFix? = null,
        present: Boolean = true,
    ): Harness {
        val cells = MutableSharedFlow<SimCellsSnapshot>(extraBufferCapacity = 8)
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 8)
        val calls = IntArray(1)
        val vm = CellLogViewModel(
            simCells = if (present) cells else null,
            fixes = fixes,
            approximate = {
                calls[0]++
                approximate
            },
            store = store,
            io = dispatcher,
            finishScope = backgroundScope,
            wallClock = { wall0 + testScheduler.currentTime },
            clockNanos = { nanos() },
            zone = { zone },
            compute = dispatcher,
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        return Harness(vm, cells, fixes, store, calls)
    }

    private fun TestScope.nanos(): Long = testScheduler.currentTime * 1_000_000

    private fun TestScope.snapshot(vararg cells: CellIdentityInfo) =
        SimCellsSnapshot(listOf(SimCells(0, 1, "中国移动", true, cells.toList(), nanos())), true, nanos())

    private fun TestScope.fix(ageMillis: Long = 0) =
        LocationFix(LAT0, LON0, null, 8f, "gps", wall0, nanos() - ageMillis * 1_000_000)

    @Test
    fun `the cell list is not subscribed before the page is active`() = runTest(dispatcher) {
        val h = harness()
        assertEquals(0, h.cells.subscriptionCount.value)
        h.vm.setActive(true)
        runCurrent()
        assertEquals(1, h.cells.subscriptionCount.value)
        h.vm.setActive(false)
        runCurrent()
        assertEquals(0, h.cells.subscriptionCount.value)
    }

    @Test
    fun `a new cell counts at once and is saved ten seconds later`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        assertEquals(1, h.vm.state.value.total)
        assertEquals(1, h.vm.state.value.sessionNew)
        assertEquals(0, h.store.saves)
        advanceTimeBy(9_999)
        assertEquals(0, h.store.saves)
        // 合并：等待期间再来的改动不另排一次
        h.cells.tryEmit(snapshot(lte(cellId = 2)))
        advanceTimeBy(2)
        assertEquals(1, h.store.saves)
        assertEquals(2, h.store.saved!!.size)
        advanceTimeBy(60_000)
        assertEquals(1, h.store.saves)
    }

    @Test
    fun `pausing saves at once and stops listening`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        h.vm.toggleCollecting()
        runCurrent()
        runCurrent()
        assertEquals(1, h.store.saves)
        assertEquals(0, h.cells.subscriptionCount.value)
        assertFalse(h.vm.state.value.collecting)
        assertFalse(h.vm.state.value.running)
        h.vm.toggleCollecting()
        runCurrent()
        assertEquals(1, h.cells.subscriptionCount.value)
    }

    @Test
    fun `nothing is saved when nothing changed`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.vm.toggleCollecting()
        h.vm.onBackground()
        advanceTimeBy(30_000)
        assertEquals(0, h.store.saves)
    }

    @Test
    fun `the position at the time is stored with the cell`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.fixes.tryEmit(fix())
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        assertEquals(1, h.vm.state.value.located)
        assertTrue(h.vm.state.value.hasFix)
    }

    @Test
    fun `an old replayed position is not used`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.fixes.tryEmit(fix(ageMillis = 40_000))
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        assertEquals(1, h.vm.state.value.total)
        assertEquals(0, h.vm.state.value.located)
        assertFalse(h.vm.state.value.hasFix)
    }

    @Test
    fun `without satellite fixes the approximate position is asked every twenty seconds`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        advanceTimeBy(19_999)
        assertEquals(0, h.approximateCalls[0])
        advanceTimeBy(2)
        assertEquals(1, h.approximateCalls[0])
        advanceTimeBy(20_000)
        assertEquals(2, h.approximateCalls[0])
    }

    @Test
    fun `recent satellite fixes skip the approximate position`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        advanceTimeBy(10_000)
        h.fixes.tryEmit(fix())
        advanceTimeBy(10_001)
        assertEquals(0, h.approximateCalls[0])
        // 卫星定位停了 15 秒以上，下一轮就问
        advanceTimeBy(20_000)
        assertEquals(1, h.approximateCalls[0])
    }

    @Test
    fun `an approximate position is used for new cells`() = runTest(dispatcher) {
        val approximate = LocationFix(LAT0, LON0, null, 900f, "network", wall0, 15_000_000_000L)
        val h = harness(approximate = approximate)
        h.vm.setActive(true)
        runCurrent()
        advanceTimeBy(20_001)
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        assertEquals(1, h.vm.state.value.located)
    }

    @Test
    fun `a book from a newer version is not recorded and the button is disabled`() = runTest(dispatcher) {
        val h = harness(store = MemoryStore(LoadResult.TooNew))
        h.vm.setActive(true)
        runCurrent()
        assertEquals(LoadPhase.TOO_NEW, h.vm.state.value.phase)
        assertFalse(h.vm.state.value.canToggle)
        assertFalse(h.vm.state.value.running)
        assertEquals(0, h.cells.subscriptionCount.value)
        h.vm.clear()
        h.vm.clear()
        h.vm.onBackground()
        assertEquals(0, h.store.saves)
        assertEquals(StorageProblem.TOO_NEW, h.vm.state.value.storageProblem)
    }

    @Test
    fun `without a cellular modem the page is unsupported and nothing runs`() = runTest(dispatcher) {
        val h = harness(present = false)
        h.vm.setActive(true)
        runCurrent()
        assertFalse(h.vm.state.value.present)
        assertFalse(h.vm.state.value.running)
    }

    @Test
    fun `clearing needs a second tap within three seconds`() = runTest(dispatcher) {
        val h = harness(store = MemoryStore(LoadResult.Loaded(bookOf(loggedLte()))))
        assertEquals(1, h.vm.state.value.total)
        h.vm.clear()
        assertTrue(h.vm.state.value.clearArmed)
        advanceTimeBy(3_001)
        assertFalse(h.vm.state.value.clearArmed)
        assertEquals(1, h.vm.state.value.total)
        h.vm.clear()
        h.vm.clear()
        assertEquals(0, h.vm.state.value.total)
        assertEquals(1, h.store.saves)
        assertEquals(0, h.store.saved!!.size)
    }

    @Test
    fun `deleting the selected cell needs a second tap and returns to the list`() = runTest(dispatcher) {
        val cell = loggedLte()
        val h = harness(store = MemoryStore(LoadResult.Loaded(bookOf(cell, loggedLte(cellId = 2)))))
        h.vm.select(cell.key)
        assertEquals(cell, h.vm.state.value.detail!!.cell)
        h.vm.deleteSelected()
        assertTrue(h.vm.state.value.deleteArmed)
        h.vm.deleteSelected()
        assertNull(h.vm.state.value.detail)
        assertEquals(1, h.vm.state.value.total)
        assertEquals(1, h.store.saves)
    }

    @Test
    fun `a failed save is shown and retried with the next change`() = runTest(dispatcher) {
        val store = MemoryStore().apply { failing = true }
        val h = harness(store = store)
        h.vm.setActive(true)
        runCurrent()
        h.cells.tryEmit(snapshot(lte()))
        advanceTimeBy(10_001)
        assertTrue(h.vm.state.value.writeFailed)
        store.failing = false
        h.vm.onBackground()
        assertFalse(h.vm.state.value.writeFailed)
        assertEquals(1, store.saves)
    }

    @Test
    fun `clearing resets the session count without a haptic`() = runTest(dispatcher) {
        val h = harness()
        h.vm.setActive(true)
        runCurrent()
        h.cells.tryEmit(snapshot(lte()))
        runCurrent()
        assertEquals(1, h.vm.state.value.sessionNew)
        h.vm.clear()
        h.vm.clear()
        assertEquals(0, h.vm.state.value.sessionNew)
        assertNull(discoveryHaptic(1, 0))
    }

    @Test
    fun `export writes a CSV and hands the file over`() = runTest(dispatcher) {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val h = harness(store = MemoryStore(LoadResult.Loaded(bookOf(loggedLte()))))
            val received = mutableListOf<File>()
            backgroundScope.launch(dispatcher) { h.vm.exports.collect { received += it } }
            h.vm.export(newFile = { File(dir, it) }, title = "基站收集簿")
            runCurrent()
            assertEquals(1, received.size)
            assertTrue(received.single().name.endsWith(".csv"))
            assertTrue(received.single().readText().contains("123456789"))
            assertEquals(ExportStatus.IDLE, h.vm.state.value.export)
        } finally {
            dir.deleteRecursively()
        }
    }
}
