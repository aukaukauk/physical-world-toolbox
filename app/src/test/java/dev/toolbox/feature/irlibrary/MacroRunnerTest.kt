package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrPattern
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MacroRunnerTest {

    /** 110 ms 的一帧（亮 1 ms，灭到 110 ms）。 */
    private val a = IrPattern(38_000, intArrayOf(1_000, 109_000))
    private val b = IrPattern(40_000, intArrayOf(2_000, 108_000))

    private val patterns = mapOf(0 to a, 1 to b)

    /** 模拟系统的 transmit：阻塞到这一段发完，记下开始时刻。 */
    private class FakeEmitter(private val scope: TestScope) {
        val starts = mutableListOf<Long>()
        val sent = mutableListOf<IrPattern>()
        suspend fun transmit(p: IrPattern) {
            starts += scope.testScheduler.currentTime
            sent += p
            delay(p.totalMicros / 1000)
        }
    }

    private val twoSteps = listOf(MacroStep(0, 2, 500), MacroStep(1, 1, 300))

    @Test
    fun `a macro expands repeats and gaps, with no wait after the last shot`() {
        val plan = planMacro(twoSteps) { patterns[it] } as MacroPlan.Ready
        assertEquals(
            listOf(MacroShot(a, REPEAT_GAP_MILLIS), MacroShot(a, 500), MacroShot(b, 0)),
            plan.shots,
        )
        assertEquals(1_030L, plan.estimatedMillis)
    }

    @Test
    fun `shots go out on time and report their progress`() = runTest {
        val plan = planMacro(twoSteps) { patterns[it] } as MacroPlan.Ready
        val emitter = FakeEmitter(this)
        val progress = mutableListOf<Int>()
        runSequence(plan.shots, emitter::transmit) { progress += it }
        assertEquals(listOf(0L, 310L, 920L), emitter.starts)
        assertEquals(listOf(a, a, b), emitter.sent)
        assertEquals(listOf(0, 1, 2), progress)
        assertEquals(1_030L, testScheduler.currentTime)
    }

    @Test
    fun `cancelling stops further shots`() = runTest {
        val plan = planMacro(twoSteps) { patterns[it] } as MacroPlan.Ready
        val emitter = FakeEmitter(this)
        val job = launch { runSequence(plan.shots, emitter::transmit) {} }
        advanceTimeBy(400)
        job.cancel()
        advanceUntilIdle()
        assertEquals(listOf(0L, 310L), emitter.starts)
    }

    @Test
    fun `a step that cannot be sent blocks the whole macro`() {
        val steps = listOf(MacroStep(0, 1, 500), MacroStep(7, 1, 500), MacroStep(1, 1, 500))
        assertEquals(MacroPlan.Blocked(1), planMacro(steps) { patterns[it] })
    }

    @Test
    fun `shotFor is asked once per shot so toggles can flip`() {
        var calls = 0
        planMacro(listOf(MacroStep(0, 3, 500), MacroStep(1, 2, 500))) {
            calls++
            patterns[it]
        }
        assertEquals(5, calls)
    }

    @Test
    fun `a draft adds steps, undoes and caps repeats`() {
        var d = MacroDraft().add(0).add(1).add(2)
        assertEquals(listOf(0, 1, 2), d.steps.map { it.signalIndex })
        assertEquals(500L, d.steps.first().gapMillis)
        d = d.undo()
        assertEquals(listOf(0, 1), d.steps.map { it.signalIndex })
        repeat(25) { d = d.stepTimes(up = true) }
        assertEquals(20, d.last?.times)
        assertEquals(1, d.steps.first().times)
        repeat(30) { d = d.stepTimes(up = false) }
        assertEquals(1, d.last?.times)
    }

    @Test
    fun `the gap of the last step walks the ladder`() {
        var d = MacroDraft().add(0)
        d = d.stepGap(up = false)
        assertEquals(300L, d.last?.gapMillis)
        d = d.stepGap(up = false)
        assertEquals(300L, d.last?.gapMillis)
        repeat(20) { d = d.stepGap(up = true) }
        assertEquals(10_000L, d.last?.gapMillis)
    }

    @Test
    fun `a draft needs a name and a step to be saved`() {
        assertFalse(MacroDraft().add(0).canSave)
        assertFalse(MacroDraft().withName("   ").add(0).canSave)
        assertFalse(MacroDraft().withName("开机").canSave)
        val d = MacroDraft().withName("  开机 ").add(0)
        assertTrue(d.canSave)
        assertEquals(Macro("开机", "r1", d.steps), d.toMacro("r1"))
        assertEquals(null, MacroDraft().toMacro("r1"))
    }

    @Test
    fun `a draft holds at most 16 steps and a 20-character name`() {
        var d = MacroDraft()
        repeat(17) { d = d.add(it) }
        assertEquals(16, d.steps.size)
        assertFalse(d.canAdd)
        assertEquals(20, MacroDraft().withName("x".repeat(30)).name.length)
    }

    @Test
    fun `gap and estimate seconds are written briefly`() {
        assertEquals("0.3", formatGapSeconds(300))
        assertEquals("0.5", formatGapSeconds(500))
        assertEquals("1", formatGapSeconds(1_000))
        assertEquals("10", formatGapSeconds(10_000))
        assertEquals("1.1", formatEstimateSeconds(1_030))
        assertEquals("1.0", formatEstimateSeconds(1_000))
        assertEquals("0.0", formatEstimateSeconds(0))
    }
}
