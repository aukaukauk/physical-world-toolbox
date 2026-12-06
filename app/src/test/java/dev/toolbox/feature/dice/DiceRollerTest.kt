package dev.toolbox.feature.dice

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiceRollerTest {

    /** 一套测试夹具：出结果的随机数按顺序给、记下调用；乱跳的随机数一直给 0（显示成 1）。 */
    private class Rig(scope: TestScope, vararg results: Int) {
        private val queue = ArrayDeque(results.toList())
        val secureBounds = mutableListOf<Int>()
        var settledCalls = 0
        val roller = DiceRoller(
            scope = scope.backgroundScope,
            secureRandom = { bound ->
                secureBounds += bound
                queue.removeFirst()
            },
            animationRandom = { 0 },
            onSettled = { settledCalls++ },
        )
        val session: DiceSession get() = roller.session.value
    }

    @Test
    fun `button roll tumbles for the shortest time then settles`() = runTest {
        val rig = Rig(this, 3)
        rig.roller.rollNow()
        runCurrent()
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        assertEquals(listOf(1), rig.session.faces)
        assertNull(rig.session.intensity)
        assertEquals(DiceMath.MIN_TUMBLE_MILLIS, rig.session.tumbleMillis)
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS - 1)
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        assertEquals(0, rig.settledCalls)
        advanceTimeBy(2)
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(listOf(4), rig.session.faces)
        assertEquals(1, rig.session.rollCount)
        assertEquals(1, rig.settledCalls)
        assertEquals(listOf(6), rig.secureBounds)
    }

    @Test
    fun `a shake scrambles until it ends and then tumbles by its strength`() = runTest {
        val rig = Rig(this, 0, 5)
        rig.roller.selectKind(DieKind.D8)
        rig.roller.changeCount(1)
        rig.roller.onShake(ShakeEvent.Started)
        runCurrent()
        assertEquals(DicePhase.SHAKING, rig.session.phase)
        assertEquals(listOf(1, 1), rig.session.faces)
        advanceTimeBy(5_000)
        // 一直摇着就一直乱跳，不出结果
        assertEquals(DicePhase.SHAKING, rig.session.phase)
        assertEquals(0, rig.settledCalls)
        rig.roller.onShake(ShakeEvent.Ended(14f))
        runCurrent()
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        assertEquals(14f, rig.session.intensity)
        assertEquals(1800L, rig.session.tumbleMillis)
        advanceTimeBy(1799)
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        advanceTimeBy(2)
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(listOf(1, 6), rig.session.faces)
        assertEquals(listOf(8, 8), rig.secureBounds)
        assertEquals(DiceRoll(1, DieKind.D8, listOf(1, 6)), rig.session.history.single())
    }

    @Test
    fun `scrambling never draws from the secure source`() = runTest {
        val rig = Rig(this, 2)
        rig.roller.onShake(ShakeEvent.Started)
        advanceTimeBy(2_000)
        assertTrue(rig.secureBounds.isEmpty())
        rig.roller.onShake(ShakeEvent.Ended(4f))
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS + 1)
        assertEquals(listOf(6), rig.secureBounds)
        assertEquals(listOf(3), rig.session.faces)
    }

    @Test
    fun `a new shake while tumbling starts over`() = runTest {
        val rig = Rig(this, 1)
        rig.roller.rollNow()
        advanceTimeBy(300)
        rig.roller.onShake(ShakeEvent.Started)
        runCurrent()
        assertEquals(DicePhase.SHAKING, rig.session.phase)
        advanceTimeBy(2_000)
        assertEquals(0, rig.settledCalls)
        rig.roller.onShake(ShakeEvent.Ended(4f))
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS + 1)
        assertEquals(1, rig.settledCalls)
        assertEquals(1, rig.session.rollCount)
    }

    @Test
    fun `pressing the button while tumbling restarts the tumble`() = runTest {
        val rig = Rig(this, 1)
        rig.roller.rollNow()
        advanceTimeBy(400)
        rig.roller.rollNow()
        advanceTimeBy(400)
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS)
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(1, rig.settledCalls)
    }

    @Test
    fun `changing the kind mid roll cancels it and a late end is ignored`() = runTest {
        val rig = Rig(this)
        rig.roller.rollNow()
        advanceTimeBy(200)
        rig.roller.selectKind(DieKind.D20)
        assertEquals(DicePhase.IDLE, rig.session.phase)
        assertNull(rig.session.faces)
        advanceTimeBy(5_000)
        assertEquals(DicePhase.IDLE, rig.session.phase)
        assertEquals(0, rig.settledCalls)

        rig.roller.onShake(ShakeEvent.Started)
        advanceTimeBy(500)
        rig.roller.changeCount(1)
        assertEquals(DicePhase.IDLE, rig.session.phase)
        rig.roller.onShake(ShakeEvent.Ended(20f))
        advanceTimeBy(5_000)
        assertEquals(DicePhase.IDLE, rig.session.phase)
        assertEquals(0, rig.settledCalls)
    }

    @Test
    fun `a cancelled shake or a stopped sensor goes back to idle without a result`() = runTest {
        val rig = Rig(this)
        rig.roller.onShake(ShakeEvent.Started)
        advanceTimeBy(300)
        rig.roller.onShake(ShakeEvent.Cancelled)
        assertEquals(DicePhase.IDLE, rig.session.phase)
        assertNull(rig.session.faces)
        rig.roller.onShake(ShakeEvent.Started)
        advanceTimeBy(300)
        rig.roller.sensorStopped()
        assertEquals(DicePhase.IDLE, rig.session.phase)
        advanceTimeBy(5_000)
        assertEquals(0, rig.settledCalls)
    }

    @Test
    fun `a stopped sensor lets a tumble finish`() = runTest {
        val rig = Rig(this, 4)
        rig.roller.rollNow()
        advanceTimeBy(100)
        rig.roller.sensorStopped()
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS)
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(listOf(5), rig.session.faces)
    }

    @Test
    fun `reduced motion settles at once without scrambling`() = runTest {
        // 乱跳只会写出 1，上一次的结果取 3：乱跳过就看得出来
        val rig = Rig(this, 2, 1)
        rig.roller.setReducedMotion(true)
        rig.roller.rollNow()
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(listOf(3), rig.session.faces)
        assertNull(rig.session.tumbleMillis)
        assertEquals(1, rig.settledCalls)

        rig.roller.onShake(ShakeEvent.Started)
        runCurrent()
        assertEquals(DicePhase.SHAKING, rig.session.phase)
        // 不乱跳：还是上一次的结果
        advanceTimeBy(1_000)
        assertEquals(listOf(3), rig.session.faces)
        rig.roller.onShake(ShakeEvent.Ended(9f))
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(listOf(2), rig.session.faces)
        assertEquals(9f, rig.session.intensity)
        assertEquals(2, rig.session.rollCount)
    }

    @Test
    fun `with reduced motion the same face twice in a row is still something new to say`() = runTest {
        val rig = Rig(this, 0, 0)
        rig.roller.setReducedMotion(true)
        rig.roller.selectKind(DieKind.COIN)
        rig.roller.rollNow()
        val first = DiceUiState.from(rig.session, available = true, sensorFailed = false)
        rig.roller.rollNow()
        val second = DiceUiState.from(rig.session, available = true, sensorFailed = false)
        // 中间没有「滚动中」，只能靠念的话本身不一样
        assertEquals(DicePhase.SETTLED, second.phase)
        assertEquals(listOf(1), first.faces)
        assertEquals(first.faces, second.faces)
        assertEquals(1, first.spokenNumber())
        assertEquals(2, second.spokenNumber())
    }

    @Test
    fun `with reduced motion the same face right after clearing one roll is still something new to say`() = runTest {
        val rig = Rig(this, 0, 0)
        rig.roller.setReducedMotion(true)
        rig.roller.selectKind(DieKind.COIN)
        rig.roller.rollNow()
        rig.roller.clear()
        val kept = DiceUiState.from(rig.session, available = true, sensorFailed = false)
        rig.roller.rollNow()
        val next = DiceUiState.from(rig.session, available = true, sensorFailed = false)
        // 清空后下一次又是第 1 次，和清空前那个结果的编号一样；留着的结果不带编号，念的话才不一样
        assertEquals(listOf(1), kept.faces)
        assertEquals(kept.faces, next.faces)
        assertNull(kept.spokenNumber())
        assertEquals(1, next.spokenNumber())
    }

    @Test
    fun `a coin always flips one`() = runTest {
        val rig = Rig(this, 1)
        rig.roller.changeCount(2)
        rig.roller.selectKind(DieKind.COIN)
        rig.roller.changeCount(1)
        rig.roller.rollNow()
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS + 1)
        assertEquals(listOf(2), rig.session.faces)
        assertEquals(listOf(2), rig.secureBounds)
        // 选的个数留着，换回骰子时还是三个
        assertEquals(3, rig.session.count)
    }

    @Test
    fun `clearing while tumbling keeps the roll going and counts from one`() = runTest {
        val rig = Rig(this, 0, 0, 0)
        rig.roller.rollNow()
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS + 1)
        rig.roller.rollNow()
        advanceTimeBy(100)
        rig.roller.clear()
        assertEquals(0, rig.session.rollCount)
        assertEquals(DicePhase.TUMBLING, rig.session.phase)
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS)
        assertEquals(1, rig.session.rollCount)
        assertEquals(1, rig.session.history.single().number)
    }

    /** 在测试的虚拟时间里收出结果的事件，记下收到几次。 */
    private fun TestScope.collectSettled(roller: DiceRoller, into: IntArray): Job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { roller.settled.collect { into[0]++ } }

    @Test
    fun `each settle is announced once to whoever is listening`() = runTest {
        val rig = Rig(this, 3, 1, 2)
        val seen = IntArray(1)
        collectSettled(rig.roller, seen)
        rig.roller.rollNow()
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS - 1)
        assertEquals(0, seen[0])
        advanceTimeBy(2)
        assertEquals(1, seen[0])
        // 清空不算出结果
        rig.roller.clear()
        runCurrent()
        assertEquals(1, seen[0])
        // 减少动态效果时直接出结果，也发一次
        rig.roller.setReducedMotion(true)
        rig.roller.rollNow()
        runCurrent()
        assertEquals(2, seen[0])
    }

    @Test
    fun `a settle nobody heard is not replayed when the page comes back`() = runTest {
        val rig = Rig(this, 3)
        val seen = IntArray(1)
        val first = collectSettled(rig.roller, seen)
        rig.roller.rollNow()
        runCurrent()
        // 页面退到后台：不再收，滚动照常滚完
        first.cancel()
        advanceTimeBy(DiceMath.MIN_TUMBLE_MILLIS + 1)
        assertEquals(DicePhase.SETTLED, rig.session.phase)
        assertEquals(1, rig.session.rollCount)
        // 回到前台重新收：后台那次不补发
        collectSettled(rig.roller, seen)
        runCurrent()
        assertEquals(0, seen[0])
    }
}
