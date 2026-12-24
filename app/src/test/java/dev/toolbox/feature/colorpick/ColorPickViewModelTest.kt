package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.Rgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ColorPickViewModelTest {

    /** 记在内存里的假存储，记下每次存了什么。 */
    private class FakeStore(var stored: List<Rgb> = emptyList()) : ColorHistoryStore {
        val saves = mutableListOf<List<Rgb>>()
        override fun load(): List<Rgb> = stored

        override fun save(history: List<Rgb>) {
            stored = history
            saves += history
        }
    }

    private val main = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val saved = listOf(Rgb(0x5E, 0x8D, 0xB5), Rgb(0xC9, 0xA4, 0x6B))

    @Test
    fun savedHistoryComesBackWhenThePageOpens() = runTest(main) {
        val store = FakeStore(saved)
        val vm = ColorPickViewModel(store, ioDispatcher = main)
        val job = launch { vm.state.collect {} }
        assertEquals(saved, vm.state.value.history)
        // 只是读出来，不回写
        assertTrue(store.saves.isEmpty())
        job.cancel()
    }

    @Test
    fun clearingEmptiesTheStoredHistory() = runTest(main) {
        val store = FakeStore(saved)
        val vm = ColorPickViewModel(store, ioDispatcher = main)
        val job = launch { vm.state.collect {} }
        vm.pickHistory(1)
        vm.clearHistory()
        assertEquals(emptyList<Rgb>(), vm.state.value.history)
        assertEquals(emptyList<Rgb>(), store.stored)
        // 正看着的历史颜色不受影响
        assertEquals(saved[1], vm.state.value.color)
        assertTrue(vm.state.value.frozen)
        job.cancel()
    }

    @Test
    fun colorsMeasuredOnTheScreenShareTheHistory() = runTest(main) {
        val store = FakeStore(saved)
        val vm = ColorPickViewModel(store, ioDispatcher = main)
        val job = launch { vm.state.collect {} }
        vm.record(Rgb(1, 2, 3))
        assertEquals(listOf(Rgb(1, 2, 3)) + saved, vm.state.value.history)
        assertEquals(vm.state.value.history, store.stored)
        // 相机那边照旧，没有被锁定
        assertEquals(false, vm.state.value.frozen)
        job.cancel()
    }

    @Test
    fun historyShowsUpOnceTheBackgroundReadFinishes() = runTest(main) {
        val io = StandardTestDispatcher(testScheduler)
        val store = FakeStore(saved)
        val vm = ColorPickViewModel(store, ioDispatcher = io)
        val job = launch { vm.state.collect {} }
        // 还没读完：历史是空的，清空按钮不可用
        assertEquals(emptyList<Rgb>(), vm.state.value.history)
        runCurrent()
        assertEquals(saved, vm.state.value.history)
        job.cancel()
    }
}
