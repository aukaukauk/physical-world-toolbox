package dev.toolbox.feature.search

import androidx.lifecycle.SavedStateHandle
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.search.SearchEntry
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private val entries = listOf(
        SearchEntry("tool:${ToolId.SOUND_LEVEL.name}", "声级计", "环境噪声 · 声音", listOf("分贝", "dB")),
        SearchEntry("tool:${ToolId.COMPASS.name}", "指南针", "方向 · 定位", listOf("compass")),
        SearchEntry("source:${DataSourceId.PRESSURE.name}", "气压计", "定位", listOf("barometer")),
        SearchEntry("bogus:THING", "声级怪物", null, emptyList()),
    )

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(
        saved: SavedStateHandle = SavedStateHandle(),
        hardware: HardwareInventory = HardwareInventory.EVERYTHING,
        source: () -> List<SearchEntry> = { entries },
        showUnsupported: Boolean = false,
        store: SearchHistoryStore = FakeStore(),
    ): SearchViewModel {
        val vm = SearchViewModel(source, hardware, saved, store, AppPreferences(showUnsupported = showUnsupported), compute = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        return vm
    }

    private class FakeStore(var words: List<String> = emptyList()) : SearchHistoryStore {
        override fun load() = words
        override fun save(history: List<String>) {
            words = history
        }
    }

    @Test
    fun `only remembered words enter the history and clearing empties it`() = runTest(dispatcher) {
        val store = FakeStore(listOf("lux"))
        val vm = viewModel(store = store)
        vm.setQuery("s")
        vm.setQuery("sjj")
        assertEquals(listOf("lux"), vm.history.value)
        vm.remember()
        assertEquals(listOf("sjj", "lux"), vm.history.value)
        assertEquals(listOf("sjj", "lux"), store.words)
        vm.clearHistory()
        assertEquals(emptyList<String>(), vm.history.value)
        assertEquals(emptyList<String>(), store.words)
    }

    @Test
    fun `starts idle with an empty query`() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals("", vm.initialQuery)
        assertEquals(SearchUiState("", SearchPhase.IDLE), vm.state.value)
    }

    @Test
    fun `typing shows ranked results with highlights`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setQuery("sjj")
        val state = vm.state.value
        assertEquals(SearchPhase.RESULTS, state.phase)
        assertEquals("sjj", state.query)
        val first = state.results.first()
        assertEquals(SearchTarget.Tool(ToolId.SOUND_LEVEL), first.target)
        assertEquals(listOf(0..2), first.highlights)
        assertEquals("环境噪声 · 声音", first.subtitle)
    }

    @Test
    fun `entries with unknown ids never show up`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setQuery("声级")
        assertEquals(listOf("tool:SOUND_LEVEL"), vm.state.value.results.map { it.id })
    }

    @Test
    fun `no match is reported as no results`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setQuery("xyzzy")
        assertEquals(SearchUiState("xyzzy", SearchPhase.NO_RESULTS), vm.state.value)
    }

    @Test
    fun `blank query goes back to idle`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setQuery("znz")
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase)
        vm.setQuery("   ")
        assertEquals(SearchPhase.IDLE, vm.state.value.phase)
        assertTrue(vm.state.value.results.isEmpty())
        vm.setQuery("")
        assertEquals(SearchUiState("", SearchPhase.IDLE), vm.state.value)
    }

    @Test
    fun `query is kept in the saved state handle`() = runTest(dispatcher) {
        val saved = SavedStateHandle()
        val vm = viewModel(saved)
        vm.setQuery("lux")
        assertEquals("lux", saved.get<String>(SearchViewModel.KEY_QUERY))
    }

    @Test
    fun `restored query is searched again`() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf(SearchViewModel.KEY_QUERY to "qiya"))
        val vm = viewModel(saved)
        assertEquals("qiya", vm.initialQuery)
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase)
        assertEquals(SearchTarget.Source(DataSourceId.PRESSURE), vm.state.value.results.single().target)
    }

    @Test
    fun `restored query waits for the index without flashing the idle page`() = runTest(dispatcher) {
        val saved = SavedStateHandle(mapOf(SearchViewModel.KEY_QUERY to "znz"))
        // 后台线程先不跑：索引还没建好
        val compute = StandardTestDispatcher(testScheduler)
        val vm = SearchViewModel({ entries }, HardwareInventory.EVERYTHING, saved, FakeStore(), compute = compute)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertEquals(SearchUiState("znz", SearchPhase.SEARCHING), vm.state.value)
        advanceUntilIdle()
        assertEquals(SearchPhase.RESULTS, vm.state.value.phase)
        assertEquals(SearchTarget.Tool(ToolId.COMPASS), vm.state.value.results.first().target)
    }

    @Test
    fun `results reflect what this phone can open`() = runTest(dispatcher) {
        val noBarometer = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER)
        val vm = viewModel(hardware = noBarometer, showUnsupported = true)
        vm.setQuery("qiya")
        assertEquals(SearchResultStatus.ABSENT, vm.state.value.results.single().status)
    }

    @Test
    fun `what this phone has no hardware for is not found unless shown`() = runTest(dispatcher) {
        val vm = viewModel(hardware = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER))
        vm.setQuery("qiya")
        assertEquals(SearchPhase.NO_RESULTS, vm.state.value.phase)
    }

    @Test
    fun `the index is built once`() = runTest(dispatcher) {
        var builds = 0
        val vm = viewModel(source = { builds++; entries })
        listOf("s", "sj", "sjj", "", "znz").forEach(vm::setQuery)
        assertEquals(1, builds)
    }

    @Test
    fun `setting the same query again changes nothing`() = runTest(dispatcher) {
        val saved = SavedStateHandle()
        val vm = viewModel(saved)
        vm.setQuery("")
        assertTrue(SearchViewModel.KEY_QUERY !in saved.keys())
    }
}
