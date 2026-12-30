package dev.toolbox.ui.components

import androidx.compose.runtime.BroadcastFrameClock
import dev.toolbox.ui.theme.FrameShare
import dev.toolbox.ui.theme.ToolboxMotion
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PanelMotionTest {
    private val motion = ToolboxMotion(reduced = false)

    @Test
    fun `turning round keeps the speed and does not stall`() = runTest {
        val clock = BroadcastFrameClock()
        val panel = PanelMotion(open = false)
        val scope: CoroutineScope = backgroundScope + clock
        var now = 0L
        fun frame(): Float {
            runCurrent()
            now += FRAME_NANOS
            clock.sendFrame(now)
            runCurrent()
            return panel.value.width
        }
        // 和 LaunchedEffect 换键时一样：先取消旧的，再开新的
        var job: Job = scope.launch { panel.run(true, motion.panelOpen()) }
        fun turn(open: Boolean) {
            job.cancel()
            job = scope.launch { panel.run(open, if (open) motion.panelOpen() else motion.panelClose()) }
        }

        // 头两帧站着不动，从开动算起
        repeat(2) { assertEquals(0f, frame()) }
        for (open in listOf(false, true, false)) {
            var before = panel.value.width
            var step = 0f
            repeat(8) {
                val at = frame()
                step = at - before
                before = at
            }
            assertTrue("$open $step", abs(step) > 0.01f)
            turn(open)
            // 掉头后的第一帧还朝原来的方向走，只是慢下来：没有停住，也没有跳
            val first = frame() - before
            assertTrue("$step then $first", first * step > 0f && abs(first) < abs(step))
            assertTrue(panel.moving)
        }
        repeat(120) { frame() }
        assertEquals(FrameShare.Closed, panel.value)
        assertFalse(panel.moving)
    }

    private companion object {
        const val FRAME_NANOS = 8_333_333L
    }
}
