package dev.toolbox.feature.torch

import dev.toolbox.core.camera.TorchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

/**
 * 刚从相机工具回来就开手电、马上连点几段亮度：开灯请求要等相机关好再试，这期间点的新档位不能被它盖掉。
 * 测试调度器一次只跑一个协程，和页面用的单线程调度器一样：挂起的协程让出线程，排在后面的先跑。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SteadyTorchRequestsTest {

    private val lit = TorchResult.Done(elapsedNanos = 0L)

    /** 假的闪光灯：相机关好以前开灯要等（TorchController.setOn 报占用后等相机关好、用同一档再试一次），之后马上点亮。 */
    private class FakeTorch {
        val cameraClosed = CompletableDeferred<Unit>()
        val applied = mutableListOf<Int>()
        var busy = 0
        var maxBusy = 0

        suspend fun turnOn(level: Int): TorchResult {
            busy++
            maxBusy = maxOf(maxBusy, busy)
            if (!cameraClosed.isCompleted) cameraClosed.await()
            applied += level
            busy--
            return TorchResult.Done(elapsedNanos = 0L)
        }
    }

    private fun TestScope.requests(torch: FakeTorch, level: () -> Int) =
        SteadyTorchRequests(this, EmptyCoroutineContext, level) { lv, _ -> torch.turnOn(lv) }

    @Test
    fun `a request still waiting for the camera does not override a newer level`() = runTest {
        val torch = FakeTorch()
        var level = 100
        val results = mutableListOf<TorchResult>()
        val requests = requests(torch) { level }
        // 打开手电：相机还在关，开灯请求挂起等它
        requests.submit(claim = 0L) { results += it }
        runCurrent()
        // 马上点了第 2 段；点的那一刻相机正好关好
        level = 40
        requests.submit(claim = 0L) { results += it }
        torch.cameraClosed.complete(Unit)
        advanceUntilIdle()
        assertEquals(40, torch.applied.last())
        assertEquals(listOf(lit, lit), results)
    }

    @Test
    fun `rapid taps while waiting end on the last one`() = runTest {
        val torch = FakeTorch()
        var level = 100
        val requests = requests(torch) { level }
        requests.submit(claim = 0L) {}
        runCurrent()
        for (next in listOf(20, 60, 80, 40)) {
            level = next
            requests.submit(claim = 0L) {}
            runCurrent()
        }
        torch.cameraClosed.complete(Unit)
        advanceUntilIdle()
        assertEquals(40, torch.applied.last())
        // 一次只点一下灯：后一个请求等前一个连同等待、重试一起做完
        assertEquals(1, torch.maxBusy)
    }

    @Test
    fun `each request reads the level when it runs`() = runTest {
        val torch = FakeTorch().apply { cameraClosed.complete(Unit) }
        var level = 60
        val requests = requests(torch) { level }
        requests.submit(claim = 0L) {}
        level = 80
        requests.submit(claim = 0L) {}
        advanceUntilIdle()
        // 两个请求都在档位改成 80 以后才开始执行
        assertEquals(listOf(80, 80), torch.applied)
    }
}
