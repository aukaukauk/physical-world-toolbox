package dev.toolbox.feature.pairrange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * 直接喂事件测定时应答的状态机。约定：录音时刻 recNow 秒时已渲染到第 recNow × 48000 帧，
 * 本机第 f 帧在录音里的落点是 f / 48000 + [OFFSET]（放音比录音晚 0.15 s 出来）。
 */
class PairProtocolTest {

    private val rate = 48_000
    private val chirpFrames = 960
    private val seed = 42

    private fun protocol() = PairProtocol(rate, chirpFrames, Random(seed))

    private fun frames(seconds: Double): Long = (seconds * rate).roundToLong()

    private fun PairProtocol.at(
        recNow: Double,
        vararg events: ChirpEvent,
        rendered: Long = frames(recNow),
        dropped: Long = -1L,
    ): ProtocolStep = step(events.toList(), recNow, rendered, dropped)

    private fun own(t: Double, amplitude: Double = 0.3) = ChirpEvent(t, amplitude, 40.0)
    private fun partner(t: Double) = ChirpEvent(t, 0.01, 25.0)

    /** 落点：第 [frame] 帧在录音里出现的时刻。 */
    private fun landing(frame: Long, offset: Double = OFFSET) = frame.toDouble() / rate + offset

    /** 自举完：本机那一声落在 0.35 s，偏移 [OFFSET]。 */
    private fun booted(): PairProtocol {
        val p = protocol()
        val boot = p.at(0.0)
        assertEquals(frames(PairMath.BOOT_LEAD_SECONDS), boot.emitAtFrame)
        assertTrue(boot.booting)
        p.at(0.45, own(landing(boot.emitAtFrame!!)))
        val settled = p.at(1.06)
        assertFalse(settled.booting)
        assertNull(settled.emitAtFrame)
        return p
    }

    @Test
    fun `boot measures the offset used to time replies`() {
        val p = booted()
        val t = 1.2
        val step = p.at(1.25, partner(t))
        assertEquals(((t + PairMath.REPLY_SECONDS - OFFSET) * rate).roundToLong(), step.emitAtFrame)
        // 0.35 s 的自己和 1.2 s 的对方隔得太远，不算测量
        assertTrue(step.measurements.isEmpty())
    }

    @Test
    fun `events before the boot was armed are not boot candidates`() {
        // 自举窗从排这一声时的 recNow 算起：更早的强事件不当候选
        val p3 = protocol()
        p3.reset(0)
        val quiet = frames(PairMath.RESET_QUIET_SECONDS)
        val scheduled = p3.at(0.3, rendered = quiet)
        val frame = scheduled.emitAtFrame!!
        p3.at(0.5, own(0.29, amplitude = 1.0), own(landing(frame)), rendered = quiet + frames(0.2) + chirpFrames)
        assertFalse(p3.at(1.2, rendered = quiet + frames(0.9)).booting)
        // 偏移来自真正的那一声：对方 2.0 s 的一声按它排应答
        val reply = p3.at(2.05, partner(2.0), rendered = frames(2.0))
        assertEquals(((2.0 + PairMath.REPLY_SECONDS - OFFSET) * rate).roundToLong(), reply.emitAtFrame)
    }

    @Test
    fun `nothing within 0_4 s after our own sound counts as the partner`() {
        val p = booted()
        val step = p.at(0.8, partner(0.35 + 0.39))
        assertNull(step.emitAtFrame)
        assertTrue(step.measurements.isEmpty())
    }

    @Test
    fun `a reply inside the range window is a measurement, outside is not`() {
        val p = booted()
        val inside = p.at(0.9, partner(0.35 + PairMath.REPLY_SECONDS + 0.01))
        assertEquals(1, inside.measurements.size)
        assertEquals(0.01, inside.measurements.single().x, 1e-12)
        assertEquals(25.0, inside.measurements.single().snrDb, 0.0)

        val q = booted()
        val outside = q.at(1.1, partner(0.35 + PairMath.REPLY_SECONDS + 0.2))
        assertTrue(outside.measurements.isEmpty())
        assertNotNull(outside.emitAtFrame)
    }

    @Test
    fun `our reply landing on time reports a tiny reply error`() {
        val p = booted()
        val frame = p.at(1.25, partner(1.2)).emitAtFrame!!
        val step = p.at(1.8, own(landing(frame)))
        assertEquals(landing(frame) - 1.2 - PairMath.REPLY_SECONDS, step.replyErrorSeconds!!, 1e-12)
        assertFalse(step.relocked)
    }

    @Test
    fun `three missed sounds in a row start a new boot`() {
        val p = booted()
        val first = p.at(1.25, partner(1.2)).emitAtFrame
        assertNotNull(first)
        var emitted = 1
        var t = 1.25
        var rebooted = false
        while (t < 20.0) {
            t += 0.01
            val step = p.at(t)
            if (step.booting) {
                rebooted = true
                assertNotNull("重新自举时立刻排一声", step.emitAtFrame)
                break
            }
            if (step.emitAtFrame != null) emitted++
        }
        assertTrue(rebooted)
        // 应答一声、探测两声，三声都没等到
        assertEquals(3, emitted)
    }

    @Test
    fun `a reply that cannot be scheduled in time counts as late, a later one played resets the streak`() {
        val p = booted()
        val t = 1.2
        val tooLate = frames(t + PairMath.REPLY_SECONDS - OFFSET) - 900
        val late = p.at(1.25, partner(t), rendered = tooLate)
        assertNull(late.emitAtFrame)
        assertEquals(1, late.lateStreak)

        // 排上了还不算数：生成器可能来不及放而丢掉它，放出去落了地才清零
        val ok = p.at(2.25, partner(2.2), rendered = frames(2.2))
        val frame = ok.emitAtFrame!!
        assertEquals(1, ok.lateStreak)
        assertEquals(0, p.at(2.8, own(landing(frame))).lateStreak)
    }

    @Test
    fun `a reply the generator dropped counts as late and frees the next partner sound`() {
        val p = booted()
        for ((i, t) in listOf(1.07, 1.48, 1.89).withIndex()) {
            val frame = p.at(t + 0.01, partner(t)).emitAtFrame
            assertNotNull("$t 的对方一声要排应答", frame)
            assertEquals(i + 1, p.at(t + 0.03, dropped = frame!!).lateStreak)
        }
        // 丢掉的应答不算没等到：过了最后一声的预期落点也不重新自举
        val after = p.at(1.89 + PairMath.REPLY_SECONDS + PairMath.MISS_SECONDS + 0.01)
        assertFalse(after.booting)
        assertEquals(3, after.lateStreak)
    }

    @Test
    fun `late replies before and after a dropped one keep adding up`() {
        val p = booted()
        // 协议自己判来不及
        assertEquals(1, p.at(1.08, partner(1.07), rendered = frames(5.0)).lateStreak)
        // 排上了，又被生成器丢掉
        val frame = p.at(1.49, partner(1.48)).emitAtFrame!!
        assertEquals(2, p.at(1.5, dropped = frame).lateStreak)
        // 又来不及：连着三次，页面换成「当不了应答的一方」
        val third = p.at(1.9, partner(1.89), rendered = frames(5.0))
        assertEquals(3, third.lateStreak)
        assertFalse(third.booting)
    }

    @Test
    fun `a reflection right after a late partner sound is not measured again`() {
        val p = booted()
        val t = 0.35 + PairMath.REPLY_SECONDS + 0.01
        val late = p.at(t + 0.05, partner(t), rendered = frames(5.0))
        assertNull(late.emitAtFrame)
        assertEquals(1, late.measurements.size)
        val echo = p.at(t + 0.1, partner(t + 0.03), rendered = frames(5.0))
        assertTrue(echo.measurements.isEmpty())
        assertNull(echo.emitAtFrame)
    }

    @Test
    fun `probe only after the random idle time`() {
        val idle = Random(seed).let {
            PairMath.PROBE_IDLE_MIN_SECONDS + it.nextDouble() * (PairMath.PROBE_IDLE_MAX_SECONDS - PairMath.PROBE_IDLE_MIN_SECONDS)
        }
        val p = booted()
        var t = 1.06
        var probedAt: Double? = null
        while (t < 6.0) {
            t += 0.01
            val step = p.at(t)
            if (step.emitAtFrame != null) {
                probedAt = t
                assertEquals(frames(t) + frames(PairMath.PROBE_LEAD_SECONDS), step.emitAtFrame)
                break
            }
        }
        assertNotNull(probedAt)
        val lastEmit = 0.35
        assertTrue("$probedAt 应在 ${lastEmit + idle} 之后", probedAt!! - lastEmit > idle)
        assertTrue("$probedAt 应在 ${lastEmit + idle} 后一步之内", probedAt - lastEmit <= idle + 0.011)
    }

    @Test
    fun `a sound landing 5 ms late with full strength is relocked`() {
        val p = booted()
        val frame = p.at(1.25, partner(1.2)).emitAtFrame!!
        val step = p.at(1.8, own(landing(frame) + 0.005))
        assertTrue(step.relocked)
        assertEquals(0.005, step.replyErrorSeconds!!, 1e-9)
        assertFalse(step.booting)
        // 偏移改了 5 ms：下一次应答按新偏移排
        val next = p.at(2.75, partner(2.7))
        assertEquals(((2.7 + PairMath.REPLY_SECONDS - OFFSET - 0.005) * rate).roundToLong(), next.emitAtFrame)
    }

    /**
     * 两次没等到之后来一声晚 5 ms 的自己（[full] 为满幅、会被重新锁定；否则幅度只有 0.1 倍、不认），返回那之后的一步。
     * 每次没等到：对方一声排出应答，不喂自己的落点，过了预期落点 + 0.25 s。
     */
    private fun PairProtocol.twoMissesThenLateOwn(full: Boolean): ProtocolStep {
        for (t in listOf(1.2, 2.2)) {
            assertNotNull(at(t + 0.05, partner(t)).emitAtFrame)
            assertFalse(at(t + PairMath.REPLY_SECONDS + PairMath.MISS_SECONDS + 0.01).booting)
        }
        val frame = at(3.25, partner(3.2)).emitAtFrame!!
        val late = at(3.8, own(landing(frame) + 0.005, amplitude = if (full) 0.3 else 0.03))
        assertEquals(full, late.relocked)
        return at(3.2 + PairMath.REPLY_SECONDS + PairMath.MISS_SECONDS + 0.01)
    }

    @Test
    fun `relocking clears the missed count like an on-time landing`() {
        val p = booted()
        assertFalse(p.twoMissesThenLateOwn(full = true).booting)
        // 重新锁定清过没等到的计数：再没等到两声也还不到三次
        for (t in listOf(4.2, 5.2)) {
            assertNotNull(p.at(t + 0.05, partner(t)).emitAtFrame)
            assertFalse("$t 那一声没等到后不该重新自举", p.at(t + PairMath.REPLY_SECONDS + PairMath.MISS_SECONDS + 0.01).booting)
        }
    }

    @Test
    fun `without the relock the third missed sound starts a new boot`() {
        val p = booted()
        assertTrue(p.twoMissesThenLateOwn(full = false).booting)
    }

    @Test
    fun `a sound landing 5 ms late but much weaker is not ours`() {
        val p = booted()
        val frame = p.at(1.25, partner(1.2)).emitAtFrame!!
        val weak = p.at(1.8, own(landing(frame) + 0.005, amplitude = 0.03))
        assertNull(weak.replyErrorSeconds)
        // 过了等待时间算没等到：上一声自己的落点作废，偏移不变
        p.at(2.0)
        val next = p.at(2.25, partner(landing(frame) + PairMath.REPLY_SECONDS + 0.01))
        assertTrue(next.measurements.isEmpty())
        val t = landing(frame) + PairMath.REPLY_SECONDS + 0.01
        assertEquals(((t + PairMath.REPLY_SECONDS - OFFSET) * rate).roundToLong(), next.emitAtFrame)
    }

    @Test
    fun `after a reset nothing is scheduled until the last sound has played and a quiet gap passed`() {
        val p = booted()
        val reply = p.at(1.25, partner(1.2)).emitAtFrame!!
        val rendered = frames(1.3)
        p.reset(rendered)
        val quietUntil = reply + chirpFrames + frames(PairMath.RESET_QUIET_SECONDS)
        val waiting = p.step(emptyList(), 0.05, quietUntil - 1, -1L)
        assertNull(waiting.emitAtFrame)
        assertTrue(waiting.booting)
        val boot = p.step(emptyList(), 0.06, quietUntil, -1L)
        assertEquals(quietUntil + frames(PairMath.BOOT_LEAD_SECONDS), boot.emitAtFrame)
    }

    @Test
    fun `a failed boot counts once and a successful one clears it`() {
        val p = protocol()
        val first = p.at(0.0).emitAtFrame!!
        p.at(0.45)
        val failed = p.at(1.06)
        assertEquals(1, failed.bootFailures)
        assertTrue(failed.booting)
        val second = failed.emitAtFrame
        assertNotNull("没听到就马上再排一声", second)
        assertTrue(second!! > first)
        p.at(1.5, own(landing(second)))
        val ok = p.at(2.11)
        assertEquals(0, ok.bootFailures)
        assertFalse(ok.booting)
    }

    private companion object {
        const val OFFSET = 0.15
    }
}
