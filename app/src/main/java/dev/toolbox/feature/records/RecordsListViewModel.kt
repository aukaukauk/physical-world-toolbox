package dev.toolbox.feature.records

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.record.BackgroundRecorder
import dev.toolbox.core.record.LiveRecordings
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.shareIntent
import dev.toolbox.core.record.status
import dev.toolbox.core.stateInScreen
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首页「记录」页签。第一次取存储会读盘、修复上次中断的录制，所以在 IO 线程上取；之后跟着 [RecordStore.records] 变。
 * 有正在录制的记录时每秒重算一次（它的时长在走），否则只在记录变化时算。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordsListViewModel(
    private val store: () -> RecordStore,
    private val live: LiveRecordings,
    background: BackgroundRecorder,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val rows = RecordingRows()
    private val picked = MutableStateFlow<Set<String>>(emptySet())
    private val failedDeletes = MutableStateFlow<Set<String>>(emptySet())

    private val tab: Flow<RecordsTabState> = combine(
        flow { emit(withContext(io) { store() }) }.flatMapLatest { it.records },
        live.state,
        ::Pair,
    )
        .flatMapLatest { (metas, running) ->
            val ids = running.mapNotNullTo(HashSet()) { it.recordId }
            val zone = ZoneId.systemDefault()
            if (metas.any { it.status == RecordStatus.RECORDING }) {
                flow {
                    while (true) {
                        emit(rows.render(metas, now(), zone, ids))
                        delay(1_000)
                    }
                }
            } else {
                flowOf(rows.render(metas, now(), zone, emptySet()))
            }
        }
        .flowOn(Dispatchers.Default)
        .catch<RecordsTabState> { emit(RecordsTabState.Failed) }

    val state: StateFlow<RecordsUi> = combine(tab, picked, background.state, failedDeletes) { tab, selected, current, failed ->
        // 选中之后被删掉的不算
        val remaining = RecordsModel.retainSelection(tab, selected)
        RecordsUi(tab, remaining, recording = current != null, failedDeletes = failed)
    }.stateInScreen(viewModelScope, RecordsUi())

    fun toggle(id: String) = picked.update { if (id in it) it - id else it + id }

    fun clearSelection() {
        picked.value = emptySet()
    }

    fun deleteSelected() {
        val ids = state.value.selected
        clearSelection()
        viewModelScope.launch(io) {
            val failed = runCatching { store().deleteSelected(ids) }.getOrElse { ids }
            ids.forEach { id -> if (id !in failed) RecentPreview.forget(id) }
            failedDeletes.update { old -> if (old.isEmpty()) failed else (old - ids) + failed }
        }
    }

    /** 分享选中的，顺序和列表一样；准备不了时为 null。 */
    fun shareIntent(context: Context): Intent? {
        val ui = state.value
        val ids = (ui.tab as? RecordsTabState.Ready)?.items.orEmpty().mapNotNull { item -> item.id.takeIf { it in ui.selected } }
        return runCatching { store().shareIntent(context, ids) }.getOrNull()
    }

    fun stop(id: String) = live.stop(id)
}
