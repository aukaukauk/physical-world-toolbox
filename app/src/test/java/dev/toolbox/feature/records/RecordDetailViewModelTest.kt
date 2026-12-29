package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingLimits
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 正在录的时长怎么走，「保存到…」之后那一句提示什么时候出现、什么时候收起。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordDetailViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(store: () -> RecordStore = { RecordStore(temp.newFolder()) }) = RecordDetailViewModel("a", store, io = dispatcher)

    /** 隔一分钟记一次的，元数据很久才变，时长照样每秒走；录完就停在那里。 */
    @Test fun theDurationOfARunningRecordingKeepsCounting() = runTest(dispatcher) {
        val store = RecordStore(temp.newFolder(), { 0L }, RecordingLimits(), writerDispatcher = dispatcher)
        val active = store.start(null, null, "声级计", listOf(RecordColumn("v", "读数", null)))
        val vm = RecordDetailViewModel(store.records.value.single().id, { store }, io = dispatcher, now = { testScheduler.currentTime })
        val seen = mutableListOf<DetailMeta>()
        val page = launch { vm.meta.collect { seen += it } }
        advanceTimeBy(3_500)
        assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L), seen.filterIsInstance<DetailMeta.Present>().map { it.seenAtMillis })
        active.stop()
        runCurrent()
        val after = seen.size
        advanceTimeBy(5_000)
        assertEquals(after, seen.size)
        page.cancel()
    }

    /** 后台在录别的，清单每秒都换新：早就录完的这一条没变，页面不跟着重算。切走再回来才重新看一次现在是哪天。 */
    @Test fun aFinishedRecordStaysStillWhileAnotherIsRunning() = runTest(dispatcher) {
        val clock = { testScheduler.currentTime }
        // 进度按真实时间登记，这里的时间是假的：写一行就登记一次
        val store = RecordStore(temp.newFolder(), clock, RecordingLimits(flushMillis = 0), writerDispatcher = dispatcher)
        val columns = listOf(RecordColumn("v", "读数", null))
        store.start(null, null, "声级计", columns).stop()
        val vm = RecordDetailViewModel(store.records.value.single().id, { store }, io = dispatcher, now = clock)
        val seen = mutableListOf<DetailMeta>()
        val page = launch { vm.meta.collect { seen += it } }
        runCurrent()
        val before = seen.size
        var lists = 0
        val list = launch { store.records.collect { lists++ } }
        val other = store.start(null, null, "照度计", columns)
        repeat(5) {
            other.append(it * 1_000_000_000L, doubleArrayOf(1.0))
            advanceTimeBy(1_100)
        }
        assertTrue("清单换了 $lists 次", lists > 3)
        assertEquals(before, seen.size)
        page.cancel()
        advanceTimeBy(60_000)
        val back = launch { vm.meta.collect { seen += it } }
        runCurrent()
        assertEquals(testScheduler.currentTime, (seen.last() as DetailMeta.Present).seenAtMillis)
        other.stop()
        list.cancel()
        back.cancel()
    }

    /** 页面看得见：订阅着那一句。 */
    private fun TestScope.look(vm: RecordDetailViewModel): Job = launch { vm.message.collect {} }

    @Test fun theResultStaysUntilSomeoneHasSeenIt() = runTest(dispatcher) {
        val vm = viewModel()
        vm.save {}
        // 存完的时候锁着屏：多久都留着
        advanceTimeBy(600_000)
        assertEquals(DetailMessage.SAVED, vm.message.value)
        // 看了 3 秒又切走：回来重新计时
        val first = look(vm)
        advanceTimeBy(3_000)
        first.cancel()
        advanceTimeBy(60_000)
        assertEquals(DetailMessage.SAVED, vm.message.value)
        val second = look(vm)
        advanceTimeBy(3_900)
        assertEquals(DetailMessage.SAVED, vm.message.value)
        advanceTimeBy(200)
        assertNull(vm.message.value)
        second.cancel()
    }

    @Test fun aQuickSaveDoesNotFlashAndASlowOneSaysSo() = runTest(dispatcher) {
        val vm = viewModel()
        val page = look(vm)
        val gate = CompletableDeferred<Unit>()
        vm.save { gate.await() }
        advanceTimeBy(400)
        assertNull(vm.message.value)
        advanceTimeBy(200)
        assertEquals(DetailMessage.SAVING, vm.message.value)
        // 存多久就说多久
        advanceTimeBy(60_000)
        assertEquals(DetailMessage.SAVING, vm.message.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(DetailMessage.SAVED, vm.message.value)
        advanceTimeBy(4_100)
        assertNull(vm.message.value)
        page.cancel()
    }

    /** CSV 还在存，附件先存完了：说完「已保存」接着说还在存，直到 CSV 也有了结果。 */
    @Test fun aFileSavedFirstDoesNotHideTheOneStillBeingSaved() = runTest(dispatcher) {
        val vm = viewModel()
        val page = look(vm)
        val gate = CompletableDeferred<Unit>()
        vm.save {
            gate.await()
            throw IOException("写不下了")
        }
        advanceTimeBy(1_000)
        vm.save {}
        runCurrent()
        assertEquals(DetailMessage.SAVED, vm.message.value)
        advanceTimeBy(4_100)
        assertEquals(DetailMessage.SAVING, vm.message.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(DetailMessage.SAVE_FAILED, vm.message.value)
        advanceTimeBy(4_100)
        assertNull(vm.message.value)
        page.cancel()
    }

    /** 附件没存成的那句要让人看够，CSV 的结果等它收起来再说；同一个文件重新存过的，直接换成新的结果。 */
    @Test fun aFailureIsNotHiddenByTheOtherFile() = runTest(dispatcher) {
        val vm = viewModel()
        suspend fun full(): Unit = throw IOException("写不下了")
        // 去给 CSV 选位置的时候，附件写不下了：没人看着，留着
        vm.save(DetailMessage.ATTACHMENT_SAVE_FAILED) { full() }
        advanceTimeBy(60_000)
        assertEquals(DetailMessage.ATTACHMENT_SAVE_FAILED, vm.message.value)
        val page = look(vm)
        val gate = CompletableDeferred<Unit>()
        vm.save { gate.await() }
        // 存得久也不换成「正在保存」
        advanceTimeBy(1_000)
        assertEquals(DetailMessage.ATTACHMENT_SAVE_FAILED, vm.message.value)
        gate.complete(Unit)
        advanceTimeBy(2_900)
        assertEquals(DetailMessage.ATTACHMENT_SAVE_FAILED, vm.message.value)
        advanceTimeBy(200)
        assertEquals(DetailMessage.SAVED, vm.message.value)
        advanceTimeBy(4_100)
        assertNull(vm.message.value)
        // 两个都没存成：先后各说一遍
        vm.save { full() }
        runCurrent()
        vm.save(DetailMessage.ATTACHMENT_SAVE_FAILED) { full() }
        advanceTimeBy(3_900)
        assertEquals(DetailMessage.SAVE_FAILED, vm.message.value)
        advanceTimeBy(200)
        assertEquals(DetailMessage.ATTACHMENT_SAVE_FAILED, vm.message.value)
        // 换个位置再存附件，这次成了
        vm.save(DetailMessage.ATTACHMENT_SAVE_FAILED) {}
        runCurrent()
        assertEquals(DetailMessage.SAVED, vm.message.value)
        page.cancel()
    }

    /** 手机上主线程里的协程当场就接着跑，不像上面几条那样排队：没存成的也一句句说够，不会一出现就被盖掉。 */
    @Test fun everyFailureIsSeenWhenCoroutinesRunOnTheSpot() = runTest(dispatcher) {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        suspend fun full(): Unit = throw IOException("写不下了")
        fun play(steps: RecordDetailViewModel.() -> Unit): List<Pair<Long, DetailMessage?>> {
            val vm = viewModel()
            val began = testScheduler.currentTime
            val seen = mutableListOf<Pair<Long, DetailMessage?>>()
            val page = launch(UnconfinedTestDispatcher(testScheduler)) { vm.message.collect { seen += testScheduler.currentTime - began to it } }
            vm.steps()
            advanceTimeBy(20_000)
            page.cancel()
            return seen
        }
        val csv = DetailMessage.SAVE_FAILED
        val attachment = DetailMessage.ATTACHMENT_SAVE_FAILED
        // 附件那句还没轮到，CSV 又存了一遍，成了：接着说附件的，再说 CSV 存好了
        assertEquals(
            listOf(0L to null, 0L to csv, 1_500L to attachment, 5_500L to DetailMessage.SAVED, 9_500L to null),
            play {
                save(csv) { full() }
                advanceTimeBy(500)
                save(attachment) { full() }
                advanceTimeBy(1_000)
                save(csv) {}
            },
        )
        // 又没成：两句都看得到，各看够 4 秒
        assertEquals(
            listOf(0L to null, 0L to attachment, 1_500L to csv, 5_500L to attachment, 9_500L to null),
            play {
                save(attachment) { full() }
                advanceTimeBy(500)
                save(csv) { full() }
                advanceTimeBy(1_000)
                save(attachment) { full() }
            },
        )
        // 前面的计时不会留下来，把后面的提前收掉
        assertEquals(
            listOf(0L to null, 0L to csv, 1_500L to attachment, 5_500L to DetailMessage.SAVED, 6_000L to csv, 10_000L to null),
            play {
                save(csv) { full() }
                advanceTimeBy(500)
                save(attachment) { full() }
                advanceTimeBy(1_000)
                save(csv) {}
                advanceTimeBy(4_500)
                save(csv) { full() }
            },
        )
    }

    /** 选保存位置时应用被系统收走过，回来时存储还没打开：等它打开了再存；打不开就说没存成。 */
    @Test fun savingWaitsForTheStore() = runTest(dispatcher) {
        val vm = viewModel()
        var copied = 0
        vm.save { copied++ }
        assertEquals(0, copied)
        runCurrent()
        assertEquals(1, copied)
        assertEquals(DetailMessage.SAVED, vm.message.value)
        val broken = viewModel { throw IOException("读不了记录目录") }
        broken.save { copied++ }
        runCurrent()
        assertEquals(1, copied)
        assertEquals(DetailMessage.SAVE_FAILED, broken.message.value)
    }
}
