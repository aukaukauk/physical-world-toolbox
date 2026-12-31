package dev.toolbox.feature.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.search.SearchEntry
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 搜索页。正在输入的词只放在内存和本页的 [SavedStateHandle] 里（进程被回收后恢复用）；
 * 点开了结果或按了搜索键的词记进 [history]，只存在本机。
 *
 * 索引在 [compute] 线程上建一次（进页面就开始建，打字时多半已经建好），之后每次输入只查询。
 * 输入快时只算最新的那个词（`mapLatest`），旧的查询被取消。
 *
 * @param preferences 设置里显示哪些工具，不显示的搜不到。进页面时取一次。
 * @param entries 全部条目（`catalogSearchEntries(context::getString)`，加上 [withSensors]），在 [compute] 线程上调用一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(
    entries: () -> List<SearchEntry>,
    hardware: HardwareInventory,
    private val saved: SavedStateHandle,
    private val store: SearchHistoryStore,
    preferences: AppPreferences = AppPreferences(),
    compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    /** 进页面时（或进程恢复后）输入框里的字。 */
    val initialQuery: String = saved.get<String>(KEY_QUERY).orEmpty()

    private val query = MutableStateFlow(initialQuery)

    private val catalog = viewModelScope.async(compute) { SearchCatalog(entries(), hardware, preferences) }

    val state: StateFlow<SearchUiState> = query
        .mapLatest { q ->
            if (q.isBlank()) {
                SearchUiState(q, SearchPhase.IDLE)
            } else {
                val ready = catalog.await()
                val results = withContext(compute) { ready.search(q) }
                SearchUiState(q, if (results.isEmpty()) SearchPhase.NO_RESULTS else SearchPhase.RESULTS, results)
            }
        }
        .stateInScreen(viewModelScope, initialState(initialQuery))

    private val _history = MutableStateFlow(emptyList<String>())

    /** 搜过的词，最近的在前。 */
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val loading = viewModelScope.launch { _history.value = withContext(compute) { store.load() } }

    /** 记下现在的搜索词。 */
    fun remember() {
        val searched = query.value
        changeHistory { it.withSearched(searched) }
    }

    fun clearHistory() = changeHistory { emptyList() }

    // 等读完再改，不然会盖掉磁盘上原有的
    private fun changeHistory(change: (List<String>) -> List<String>) {
        viewModelScope.launch {
            loading.join()
            _history.value = change(_history.value)
            store.save(_history.value)
        }
    }

    fun setQuery(value: String) {
        if (value == query.value) return
        saved[KEY_QUERY] = value
        query.value = value
    }

    companion object {
        /** SavedStateHandle 里的键。搜索页的路由没有参数，不会重名。 */
        const val KEY_QUERY = "search_query"

        internal fun initialState(query: String) =
            SearchUiState(query, if (query.isBlank()) SearchPhase.IDLE else SearchPhase.SEARCHING)
    }
}
