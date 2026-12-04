package dev.toolbox.feature.records

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.status
import dev.toolbox.core.stateInScreen
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * 首页「记录」页签。第一次取存储会读盘、修复上次中断的录制，所以在 IO 线程上取；之后跟着 [RecordStore.records] 变。
 * 有正在录制的记录时每秒重算一次（它的时长在走），否则只在记录变化时算。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordsListViewModel(
    store: () -> RecordStore,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    val state: StateFlow<RecordsTabState> = flow { emit(withContext(io) { store() }) }
        .flatMapLatest { it.records }
        .flatMapLatest { metas ->
            val zone = ZoneId.systemDefault()
            if (metas.any { it.status == RecordStatus.RECORDING }) {
                flow {
                    while (true) {
                        emit(RecordsModel.tab(metas, now(), zone))
                        delay(1_000)
                    }
                }
            } else {
                flowOf(RecordsModel.tab(metas, now(), zone))
            }
        }
        .flowOn(Dispatchers.Default)
        .catch<RecordsTabState> { emit(RecordsTabState.Failed) }
        .stateInScreen(viewModelScope, RecordsTabState.Loading)
}
