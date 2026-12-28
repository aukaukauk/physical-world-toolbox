package dev.toolbox.feature.level

import dev.toolbox.core.measure.Trajectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/** 气泡的惯性：跟手、停下时只过头一点、很快停稳、不出仪表区。 */
class BubbleMotionTest {

    private val units = LevelMath.BUBBLE_UNITS_PER_DEGREE

    /** 从 0 秒起每 [fps] 分之一秒走一步，目标由 [degrees]（秒 → 左右倾角）给。 */
    private fun run(seconds: Double, fps: Int = 120, degrees: (Double) -> Float): List<Pair<Double, BubblePose>> {
        val motion = BubbleMotion()
        return (0..(seconds * fps).toInt()).map { i ->
            val t = i.toDouble() / fps
            t to motion.step(START + (t * 1e9).toLong(), LevelBubble(degrees(t), 0f, true))
        }
    }

    @Test
    fun `starts on the reading and stays there`() {
        run(0.5) { 1f }.forEach { (_, p) ->
            assertEquals(units, p.x, 1e-3f)
            assertEquals(0f, p.stretch, 1e-3f)
        }
    }

    @Test
    fun `does not trail behind a steady tilt`() {
        // 每秒 8°：跟稳以后落后不到 20 ms
        val speed = 8f
        run(0.45) { (speed * it).toFloat() }.filter { it.first > 0.35 }.forEach { (t, p) ->
            assertTrue("$t", abs(speed * t - p.x / units) / speed < 0.02)
        }
    }

    @Test
    fun `overshoots a little and settles within half a second`() {
        // 手很快地倾斜 3° 停住，和平滑后的读数一样指数靠近
        for (fps in listOf(60, 90, 120)) {
            val path = run(2.0, fps) { (3 * (1 - exp(-it / 0.08))).toFloat() }
            val peak = path.maxOf { it.second.x } / units
            assertTrue("$fps: $peak", peak in 3.03f..3.2f)
            path.filter { it.first > 0.6 }.forEach { (t, p) -> assertEquals("$fps @$t", 3f, p.x / units, 0.06f) }
            assertEquals(3f, path.last().second.x / units, 0.005f)
        }
    }

    @Test
    fun `stretches while moving only`() {
        val path = run(2.0) { (3 * (1 - exp(-it / 0.08))).toFloat() }
        assertTrue(path.maxOf { it.second.stretch } > 0.03f)
        assertTrue(path.all { it.second.stretch <= BubblePose.MAX_STRETCH })
        assertEquals(0f, path.last().second.stretch, 0.002f)
    }

    @Test
    fun `never leaves the stage`() {
        run(1.0) { if (it < 0.3) -20f else 20f }.forEach { (_, p) ->
            assertTrue(hypot(p.x, p.y) <= LevelMath.BUBBLE_MAX_RADIUS + 5.01f)
        }
    }

    @Test
    fun `comes to rest and wakes up again`() {
        val motion = BubbleMotion()
        assertTrue(motion.atRest)
        motion.step(START, LevelBubble(0f, 0f, true))
        assertTrue(motion.atRest)
        motion.step(START + FRAME, LevelBubble(1f, 1f, true))
        assertFalse(motion.atRest)
        var n = START + FRAME
        repeat(240) { n += FRAME; motion.step(n, LevelBubble(1f, 1f, true)) }
        assertTrue(motion.atRest)
        assertEquals(BubblePose.at(LevelBubble(1f, 1f, true)), motion.step(n + FRAME, LevelBubble(1f, 1f, true)))
    }

    /** 抖动只有零点几个像素时，几帧就停稳，不会为它一直走下去。 */
    @Test
    fun `sensor noise settles within a few frames`() {
        val motion = BubbleMotion()
        var n = START
        motion.step(n, LevelBubble(1f, 0f, true))
        for (noise in listOf(0.2f, -0.2f, 0.25f)) {
            val target = LevelBubble(1f + noise / units, 0f, true)
            var frames = 0
            do {
                n += FRAME
                motion.step(n, target)
                frames++
            } while (!motion.atRest)
            assertTrue("$noise: $frames", frames <= 24)
        }
    }

    @Test
    fun `reappears on the reading instead of flying in`() {
        val motion = BubbleMotion()
        motion.step(START, LevelBubble(3f, 0f, true))
        assertFalse(motion.step(START + FRAME, LevelBubble.Hidden).visible)
        assertEquals(-2 * units, motion.step(START + 2 * FRAME, LevelBubble(-2f, 0f, true)).x, 1e-3f)
        // 切走一会儿再回来也一样
        motion.forget(null)
        assertEquals(2 * units, motion.step(START + 3_000_000_000L, LevelBubble(2f, 0f, true)).x, 1e-3f)
        // 跑到一半画面停了很久
        motion.step(START + 3_000_000_000L + FRAME, LevelBubble(1f, 0f, true))
        assertFalse(motion.atRest)
        assertEquals(0f, motion.step(START + 5_000_000_000L, LevelBubble(0f, 0f, true)).x, 1e-3f)
    }

    /** 切走再回来，传感器重新打开之前手里还是旧读数：不管隔多久，真读数一到就停过去，之后照常有惯性。 */
    @Test
    fun `waits on the old reading and then appears on the first new one`() {
        for (wait in listOf(FRAME, 30_000_000L, 90_000_000L, 300_000_000L)) {
            val motion = BubbleMotion()
            val before = Trajectory.constant(LevelBubble(4f, 0f, true))
            motion.step(START, before)
            motion.forget(before)
            val back = START + 5_000_000_000L
            assertEquals(4 * units, motion.step(back, before).x, 1e-3f)
            assertEquals(4 * units, motion.step(back + FRAME, before).x, 1e-3f)
            assertTrue(motion.atRest)
            val landed = motion.step(back + FRAME + wait, Trajectory.constant(LevelBubble(0f, 0f, true)))
            assertEquals(0f, landed.x, 1e-3f)
            assertEquals(0f, landed.stretch, 1e-3f)
            val next = motion.step(back + 2 * FRAME + wait, Trajectory.constant(LevelBubble(3f, 0f, true)))
            assertTrue(next.x > 0f && next.x < 2 * units)
        }
    }

    /** 停稳以后界面不再按帧走；这时置零、从平放换成立着，落点突然变了，气泡照样滑过去，和一直按帧走时一样。 */
    @Test
    fun `springs to a target that jumps after a long rest`() {
        for (target in listOf(LevelBubble(0f, 0f, true), LevelBubble.upright(3f))) {
            val (rested, busy) = listOf(3_000_000_000L, FRAME * 2).map { pause ->
                val motion = BubbleMotion()
                motion.step(START, LevelBubble(2f, 0f, true))
                motion.step(START + FRAME, LevelBubble(2f, 0f, true))
                List(120) { i -> motion.step(START + FRAME + pause + i * FRAME, target) }
            }
            rested.zip(busy).forEach { (a, b) ->
                assertEquals(b.x, a.x, 1e-3f)
                assertEquals(b.y, a.y, 1e-3f)
            }
            val (x, y) = target.offset()
            val (fromX, fromY) = LevelBubble(2f, 0f, true).offset()
            val whole = hypot(x - fromX, y - fromY)
            assertTrue(hypot(rested[0].x - fromX, rested[0].y - fromY) < whole * 0.4f)
            assertEquals(x, rested.last().x, 0.1f)
            assertEquals(y, rested.last().y, 0.1f)
        }
    }

    @Test
    fun `only visible changes count as a new pose`() {
        val at = BubblePose(10f, 10f, 0f, 0f, true)
        assertTrue(at.copy(x = 10.1f, vy = 5f).looksLike(at))
        assertFalse(at.copy(x = 10.2f).looksLike(at))
        assertFalse(at.copy(vx = 300f).looksLike(at))
        assertFalse(at.copy(visible = false).looksLike(at))
    }

    private companion object {
        const val START = 5_000_000_000L
        const val FRAME = 8_333_333L
    }
}
