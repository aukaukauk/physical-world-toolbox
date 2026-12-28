package dev.toolbox.ui.components

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshots.Snapshot
import dev.toolbox.core.source.FrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 图形跟着目标走：每一拍都在动，走到了就歇着。 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlideTest {

    /** 每 [periodMillis] 一帧，数一数要了几帧。 */
    private class Frames(private val scope: TestScope, private val periodMillis: Long) : FrameClock {
        var asked = 0
        override suspend fun awaitFrame(): Long {
            asked++
            delay(periodMillis - scope.testScheduler.currentTime % periodMillis)
            // glide 起步的时刻取的是真实时钟，帧时间接在它后面
            return BASE + scope.testScheduler.currentTime * 1_000_000
        }
    }

    private class Needle {
        var at = 0f
        val path = mutableListOf<Float>()
        fun approach(target: Float, share: Float): Boolean {
            at += (target - at) * share
            path += at
            if (abs(target - at) >= 0.001f) return true
            at = target
            return false
        }
    }

    @Test
    fun `share of the way does not depend on how often it is asked`() {
        assertEquals(0f, glideShare(0), 0f)
        assertEquals(0f, glideShare(-5_000_000), 0f)
        // 90 ms 走掉约六成三
        assertEquals(0.632f, glideShare(90_000_000), 1e-3f)
        fun left(step: Long) = generateSequence(1f) { it * (1 - glideShare(step)) }.elementAt((240_000_000 / step).toInt())
        assertEquals(left(16_000_000), left(8_000_000), 1e-4f)
    }

    @Test
    fun `follows targets that keep changing, then rests until the next one`() = runTest {
        val target = mutableFloatStateOf(0f)
        val needle = Needle()
        val frames = Frames(this, periodMillis = 16)
        backgroundScope.launch { glide({ target.floatValue }, instant = false, frames = frames, step = needle::approach) }
        runCurrent()
        assertEquals(0, frames.asked)
        // 每 20 ms 换一个目标，换了 40 次：一直在往上走，没有停在原地的帧
        repeat(40) {
            target.floatValue += 1f
            Snapshot.sendApplyNotifications()
            advanceTimeBy(20)
        }
        val moving = needle.path.drop(3)
        assertTrue(moving.zipWithNext().all { (a, b) -> b > a })
        assertTrue(needle.at > 30f)
        // 不换了：走到就停，不再要帧
        advanceTimeBy(3_000)
        assertEquals(40f, needle.at, 0f)
        val asked = frames.asked
        advanceTimeBy(5_000)
        assertEquals(asked, frames.asked)
        // 又来一个
        target.floatValue = 10f
        Snapshot.sendApplyNotifications()
        advanceTimeBy(3_000)
        assertEquals(10f, needle.at, 0f)
    }

    @Test
    fun `arrives in one step when animations are reduced`() = runTest {
        val target = mutableFloatStateOf(0f)
        val needle = Needle()
        backgroundScope.launch { glide({ target.floatValue }, instant = true, frames = Frames(this@runTest, 16), step = needle::approach) }
        runCurrent()
        target.floatValue = 5f
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertEquals(5f, needle.at, 0f)
    }

    private companion object {
        val BASE = System.nanoTime()
    }
}
