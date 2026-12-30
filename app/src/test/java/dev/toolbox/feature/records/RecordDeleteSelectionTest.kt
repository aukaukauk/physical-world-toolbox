package dev.toolbox.feature.records

import androidx.lifecycle.viewModelScope
import dev.toolbox.core.record.BackgroundRecorder
import dev.toolbox.core.record.LiveRecordings
import dev.toolbox.core.record.RecordAttachment
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.source.SourceGate
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RecordDeleteSelectionTest {
    @get:Rule val temp = TemporaryFolder()
    @Before fun setup() = Dispatchers.setMain(Dispatchers.Unconfined)
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun `only rows that could not be deleted show the failure and retry clears it`() = runBlocking {
        val store = RecordStore(temp.newFolder())
        val columns = listOf(RecordColumn("a", "长度", "m"))
        val attachment = RecordAttachment("obs", "obs", "观测文件", "text/plain")
        val blocked = store.start(null, null, "甲", columns, attachment).stop().id
        val other = store.start(null, null, "乙", columns).stop().id
        val keep = store.start(null, null, "丙", columns).stop().id
        val file = store.attachmentFile(blocked)!!
        check(file.delete() && file.mkdir())
        val lock = File(file, "block").apply { writeText("非空目录") }
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val live = LiveRecordings(SourceGate(MutableStateFlow(true), scope))
        val vm = RecordsListViewModel({ store }, live, BackgroundRecorder({ store }, scope, live))
        fun RecordsUi.ids() = (tab as? RecordsTabState.Ready)?.items?.map { it.id }
        try {
            withTimeout(10_000) {
                vm.state.first { it.ids()?.size == 3 }
                vm.toggle(blocked)
                vm.toggle(other)
                vm.state.first { it.selected.size == 2 }
                vm.deleteSelected()
                val state = vm.state.first { it.ids()?.size == 2 && it.failedDeletes.isNotEmpty() }
                assertEquals(listOf(keep, blocked), state.ids())
                assertEquals(setOf(blocked), state.failedDeletes)
                check(lock.delete() && file.delete())
                vm.toggle(blocked)
                vm.state.first { it.selected == setOf(blocked) }
                vm.deleteSelected()
                vm.state.first { it.ids() == listOf(keep) && it.failedDeletes.isEmpty() }
                assertEquals(1, store.records.value.size)
            }
        } finally {
            // 等 flowOn 里的子协程收尾完再恢复测试主线程，避免取消回调跑进下一个测试。
            vm.viewModelScope.coroutineContext.job.cancelAndJoin()
            scope.coroutineContext.job.cancelAndJoin()
        }
    }
}
