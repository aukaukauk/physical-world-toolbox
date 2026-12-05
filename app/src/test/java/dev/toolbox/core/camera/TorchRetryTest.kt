package dev.toolbox.core.camera

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 刚离开相机工具就开手电：本 app 放掉的相机要过一会儿才真正关好，这之前系统报手电不可用、开灯报占用。
 * 这段时间里报占用要等相机关好再试一次，而不是直接告诉用户「被占用」；别的情况（别的应用占着相机等）照旧马上报。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorchRetryTest {

    // ── 本 app 的相机还要多久才算关好 ──

    @Test
    fun `nothing released means nothing is closing`() {
        assertEquals(0L, cameraClosingLeft(queued = false, closedAt = null, nowMillis = 5_000))
    }

    @Test
    fun `a camera just released counts as closing for the rest of the grace period`() {
        assertEquals(CAMERA_CLOSE_GRACE_MILLIS, cameraClosingLeft(queued = false, closedAt = 5_000, nowMillis = 5_000))
        assertEquals(CAMERA_CLOSE_GRACE_MILLIS - 300, cameraClosingLeft(queued = false, closedAt = 5_000, nowMillis = 5_300))
    }

    @Test
    fun `after the grace period an in-use report is taken at its word`() {
        assertEquals(0L, cameraClosingLeft(queued = false, closedAt = 5_000, nowMillis = 5_000 + CAMERA_CLOSE_GRACE_MILLIS))
        assertEquals(0L, cameraClosingLeft(queued = false, closedAt = 5_000, nowMillis = 60_000))
    }

    @Test
    fun `a camera still queued for release counts as closing in full`() {
        // 还没解绑：相机还开着，放掉以后才开始关，所以给满
        assertEquals(CAMERA_CLOSE_GRACE_MILLIS, cameraClosingLeft(queued = true, closedAt = null, nowMillis = 5_000))
        assertEquals(CAMERA_CLOSE_GRACE_MILLIS, cameraClosingLeft(queued = true, closedAt = 1_000, nowMillis = 60_000))
    }

    @Test
    fun `the grace period is about a second`() {
        // CameraX 关相机一般 100–300 ms：太短等不到它关好，太长则别的应用真占着相机时报得太晚
        assertTrue(CAMERA_CLOSE_GRACE_MILLIS in 500L..1_500L)
    }

    // ── 开灯报占用时等一下再试一次 ──

    private val inUse = TorchResult.Failed(TorchFailure.IN_USE)
    private val lit = TorchResult.Done(elapsedNanos = 3_000_000L)

    @Test
    fun `in use while our camera closes waits for the torch to be available then retries`() = runTest {
        val reports = MutableStateFlow(0)
        var tries = 0
        launch {
            delay(250)
            // 相机关好了，系统报手电能点
            reports.value = 1
        }
        val r = retryWhileCameraCloses(inUse, closingLeftMillis = 900, availableReports = reports, seenReports = 0) {
            tries++
            lit
        }
        assertEquals(lit, r)
        assertEquals(1, tries)
        assertEquals(250L, testScheduler.currentTime)
    }

    @Test
    fun `a report that arrived before the wait started is enough`() = runTest {
        // 开灯失败和开始等之间系统已经报了能点：马上再试
        var tries = 0
        val r = retryWhileCameraCloses(inUse, closingLeftMillis = 900, availableReports = MutableStateFlow(1), seenReports = 0) {
            tries++
            lit
        }
        assertEquals(lit, r)
        assertEquals(1, tries)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `without a report it still retries once when the close time is up`() = runTest {
        var tries = 0
        val r = retryWhileCameraCloses(inUse, closingLeftMillis = 700, availableReports = MutableStateFlow(0), seenReports = 0) {
            tries++
            inUse
        }
        // 还是不行就照实报占用，只再试这一次
        assertEquals(inUse, r)
        assertEquals(1, tries)
        assertEquals(700L, testScheduler.currentTime)
    }

    @Test
    fun `in use with no camera of ours closing is reported at once`() = runTest {
        // 别的应用占着相机：不等、不重试
        var tries = 0
        val r = retryWhileCameraCloses(inUse, closingLeftMillis = 0, availableReports = MutableStateFlow(0), seenReports = 0) {
            tries++
            lit
        }
        assertEquals(inUse, r)
        assertEquals(0, tries)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `other results come back as they are without waiting`() = runTest {
        val others = listOf(
            lit,
            TorchResult.Revoked,
            TorchResult.Failed(TorchFailure.DISABLED),
            TorchResult.Failed(TorchFailure.ERROR),
            TorchResult.Failed(TorchFailure.NO_FLASH),
        )
        for (first in others) {
            var tries = 0
            val r = retryWhileCameraCloses(first, CAMERA_CLOSE_GRACE_MILLIS, MutableStateFlow(0), seenReports = 0) {
                tries++
                lit
            }
            assertEquals(first, r)
            assertEquals(0, tries)
        }
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a retry revoked while waiting is passed back`() = runTest {
        // 等的时候页面关了灯：重试在锁里发现凭证作废，不点灯
        val r = retryWhileCameraCloses(inUse, closingLeftMillis = 500, availableReports = MutableStateFlow(1), seenReports = 0) {
            TorchResult.Revoked
        }
        assertEquals(TorchResult.Revoked, r)
    }

    @Test
    fun `cancelling while waiting never retries`() = runTest {
        // 页面停止（取消开灯的协程）时还在等：不能再去点灯
        var tries = 0
        val job = launch {
            retryWhileCameraCloses(inUse, closingLeftMillis = 900, availableReports = MutableStateFlow(0), seenReports = 0) {
                tries++
                lit
            }
        }
        delay(100)
        job.cancel()
        job.join()
        assertEquals(0, tries)
    }
}
