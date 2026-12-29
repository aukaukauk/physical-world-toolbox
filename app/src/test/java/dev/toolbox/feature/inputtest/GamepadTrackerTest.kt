package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadTrackerTest {

    private fun axis(id: Int, name: String, min: Float = -1f, flat: Float = 0f) = AxisInfo(id, name, min, 1f, flat)

    private val axes = listOf(
        axis(MotionEvent.AXIS_X, "X", flat = 0.0625f),
        axis(MotionEvent.AXIS_Y, "Y", flat = 0.0625f),
        axis(MotionEvent.AXIS_Z, "Z"),
        axis(MotionEvent.AXIS_RZ, "RZ"),
        axis(MotionEvent.AXIS_LTRIGGER, "LTRIGGER", min = 0f),
        axis(MotionEvent.AXIS_RTRIGGER, "RTRIGGER", min = 0f),
        axis(MotionEvent.AXIS_HAT_X, "HAT_X"),
        axis(MotionEvent.AXIS_HAT_Y, "HAT_Y"),
    )

    private fun sample(x: Float = 0f, y: Float = 0f, z: Float = 0f, rz: Float = 0f, lt: Float = 0f, rt: Float = 0f, hx: Float = 0f, hy: Float = 0f) =
        floatArrayOf(x, y, z, rz, lt, rt, hx, hy)

    @Test
    fun `samples update the current values and both sticks`() {
        val pad = GamepadTracker(axes, KeyTracker())
        pad.onSample(0, sample(x = 0.25f, y = -0.5f, z = 0.1f, rz = 0.2f, lt = 0.37f))
        assertEquals(0.25f, pad.value(MotionEvent.AXIS_X), 0f)
        assertEquals(-0.5f, pad.left!!.y, 0f)
        assertEquals(0.2f, pad.right!!.y, 0f)
        assertEquals(0.37f, pad.trigger(left = true, nowMillis = 0)!!.value, 0f)
        assertTrue(pad.value(MotionEvent.AXIS_GAS).isNaN())
        assertEquals(1L, pad.samples)
    }

    @Test
    fun `triggers remember the lowest and highest values`() {
        val pad = GamepadTracker(axes, KeyTracker())
        assertNull(pad.trigger(left = true, nowMillis = 0)!!.seenMax)
        listOf(0.05f, 0.5f, 0.91f, 0.3f, 0.05f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        val t = pad.trigger(left = true, nowMillis = 1_000)!!
        assertEquals(0.05f, t.seenMin!!, 0f)
        assertEquals(0.91f, t.seenMax!!, 0f)
        assertEquals(0.91f, t.shortOfFull!!, 0f)
        assertEquals(0.05f, t.restsAbove!!, 0f)
        assertEquals(0.05f, t.fraction, 1e-6f)
    }

    @Test
    fun `a trigger that reaches the end and comes back to zero has nothing to say`() {
        val pad = GamepadTracker(axes, KeyTracker())
        listOf(0f, 1f, 0f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(rt = v)) }
        val t = pad.trigger(left = false, nowMillis = 1_000)!!
        assertNull(t.shortOfFull)
        assertNull(t.restsAbove)
    }

    @Test
    fun `a first press says nothing about the maximum until it is let go`() {
        val pad = GamepadTracker(axes, KeyTracker())
        fun short(millis: Long, lt: Float): Float? {
            pad.onSample(millis, sample(lt = lt))
            return pad.trigger(left = true, nowMillis = millis)!!.shortOfFull
        }
        // 慢慢按到 0.9 再往回放，一路上都不说；松开以后才说
        listOf(0f, 0.3f, 0.55f, 0.8f, 0.9f, 0.6f, 0.3f).forEachIndexed { i, v -> assertNull("$v", short(i * 8L, v)) }
        assertEquals(0.9f, short(56, 0f)!!, 0f)
        // 再按：没到头时跟着见过的最大值走，到了头当时就不说
        assertEquals(0.95f, short(64, 0.95f)!!, 0f)
        assertNull(short(72, 1f))
        assertNull(short(80, 0f))
    }

    @Test
    fun `a trigger that stays up after a press is reported even if it read zero earlier`() {
        val pad = GamepadTracker(axes, KeyTracker())
        // 先推摇杆，那时扳机读数是 0；之后扳机按到底、松开，停在 0.06
        listOf(0f, 0f, 0.3f, 0.8f, 1f, 0.5f, 0.06f, 0.06f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        // 最低值在 48 ms 出现；回落刚走完时还不说，停稳以后才说
        assertNull(pad.trigger(left = true, nowMillis = 148)!!.restsAbove)
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 348)!!.restsAbove!!, 0f)
        // 再按下去、回落途中照旧说上一次的；这一次松开回到 0、停稳以后就不说了
        pad.onSample(1_000, sample(lt = 0.9f))
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 1_000)!!.restsAbove!!, 0f)
        pad.onSample(1_008, sample(lt = 0.2f))
        pad.onSample(1_016, sample(lt = 0f))
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 1_100)!!.restsAbove!!, 0f)
        assertNull(pad.trigger(left = true, nowMillis = 1_316)!!.restsAbove)
    }

    @Test
    fun `a finger holding the trigger at a third after a full press is not a rest`() {
        val pad = GamepadTracker(axes, KeyTracker())
        listOf(0f, 0f, 0.3f, 0.8f, 1f, 0.7f, 0.45f, 0.3f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        // 手指搭在三成左右不动约 500 ms
        var t = 56L
        while (t < 556L) {
            t += 8
            pad.onSample(t, sample(lt = 0.3f))
        }
        assertNull(pad.trigger(left = true, nowMillis = t)!!.restsAbove)
        // 接着再按到底：按着的时候也不该冒出半按的值
        pad.onSample(t + 8, sample(lt = 0.9f))
        pad.onSample(t + 16, sample(lt = 1f))
        assertNull(pad.trigger(left = true, nowMillis = t + 16)!!.restsAbove)
        assertNull(pad.trigger(left = true, nowMillis = t + 116)!!.restsAbove)
    }

    @Test
    fun `a release that dips low and comes back up to a light press is not a rest`() {
        val pad = GamepadTracker(axes, KeyTracker())
        listOf(0f, 1f, 0.2f, 0.35f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        assertNull(pad.trigger(left = true, nowMillis = 1_000)!!.restsAbove)
        // 之后真回到底部附近并停住，照常报出来
        pad.onSample(1_000, sample(lt = 0.06f))
        assertNull(pad.trigger(left = true, nowMillis = 1_200)!!.restsAbove)
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 1_300)!!.restsAbove!!, 0f)
    }

    @Test
    fun `a half press keeps the earlier rest instead of replacing it`() {
        val pad = GamepadTracker(axes, KeyTracker())
        listOf(0f, 1f, 0.06f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 316)!!.restsAbove!!, 0f)
        pad.onSample(1_000, sample(lt = 1f))
        pad.onSample(1_008, sample(lt = 0.3f))
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 1_600)!!.restsAbove!!, 0f)
        pad.onSample(1_700, sample(lt = 1f))
        assertEquals(0.06f, pad.trigger(left = true, nowMillis = 1_700)!!.restsAbove!!, 0f)
        // 这一次松开回到 0、停稳以后就不说了
        pad.onSample(1_708, sample(lt = 0f))
        assertNull(pad.trigger(left = true, nowMillis = 2_008)!!.restsAbove)
    }

    @Test
    fun `a trigger on its way down while still held says nothing about resting`() {
        val pad = GamepadTracker(axes, KeyTracker())
        listOf(0.15f, 0.4f, 0.7f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        assertNull(pad.trigger(left = true, nowMillis = 1_000)!!.restsAbove)
    }

    /** 没有扳机轴的手柄：Z、RZ 被推测成扳机，声明范围是 −1..1。 */
    private val guessedAxes = listOf(
        axis(MotionEvent.AXIS_X, "X"),
        axis(MotionEvent.AXIS_Y, "Y"),
        axis(MotionEvent.AXIS_Z, "Z"),
        axis(MotionEvent.AXIS_RZ, "RZ"),
        axis(MotionEvent.AXIS_RX, "RX"),
        axis(MotionEvent.AXIS_RY, "RY"),
    )

    private fun guessedSample(z: Float) = floatArrayOf(0f, 0f, z, -1f, 0f, 0f)

    @Test
    fun `a guessed trigger with a minus one to one range is judged against that range`() {
        val pad = GamepadTracker(guessedAxes, KeyTracker())
        assertTrue(pad.layout.triggersGuessed)
        listOf(-1f, 0.8f, -1f).forEachIndexed { i, v -> pad.onSample(i * 8L, guessedSample(v)) }
        val t = pad.trigger(left = true, nowMillis = 1_000)!!
        assertNull(t.restsAbove)
        assertEquals(0.8f, t.shortOfFull!!, 0f)
        assertEquals(0f, t.fraction, 0f)
        pad.onSample(24, guessedSample(1f))
        assertNull(pad.trigger(left = true, nowMillis = 1_000)!!.shortOfFull)
        assertEquals(1f, pad.trigger(left = true, nowMillis = 1_000)!!.fraction, 0f)
    }

    @Test
    fun `a trigger has no reading before the first sample`() {
        val pad = GamepadTracker(guessedAxes, KeyTracker())
        val t = pad.trigger(left = true, nowMillis = 0)!!
        // 数组初值 0 在 −1..1 的范围里是半满，不能当成读数
        assertTrue(t.value.isNaN())
        assertEquals(0f, t.fraction, 0f)
        assertNull(t.seenMin)
    }

    @Test
    fun `a guessed trigger resting above minus one is reported`() {
        val pad = GamepadTracker(guessedAxes, KeyTracker())
        listOf(-0.9f, 0.8f, -0.9f).forEachIndexed { i, v -> pad.onSample(i * 8L, guessedSample(v)) }
        val t = pad.trigger(left = true, nowMillis = 1_000)!!
        assertEquals(-0.9f, t.restsAbove!!, 0f)
        assertEquals(0.05f, t.fraction, 1e-6f)
    }

    @Test
    fun `event rate at 8 ms intervals is 125 Hz and goes away after a second of silence`() {
        val pad = GamepadTracker(axes, KeyTracker())
        for (i in 0 until 200) pad.onSample(i * 8L, sample(x = i / 200f))
        val last = 199 * 8L
        assertEquals(125f, pad.rateHz(last)!!, 1f)
        assertNotNull(pad.rateHz(last + 1_000))
        assertNull(pad.rateHz(last + 1_001))
    }

    @Test
    fun `no rate before any sample`() {
        assertNull(GamepadTracker(axes, KeyTracker()).rateHz(0))
    }

    @Test
    fun `hat axes press and release the dpad keys`() {
        val keys = KeyTracker()
        val pad = GamepadTracker(axes, keys)
        pad.onSample(0, sample(hx = -1f))
        assertTrue(keys.isPressed(KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(pad.isActive())
        pad.onSample(8, sample(hx = -1f, hy = -1f))
        assertTrue(keys.isPressed(KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(keys.isPressed(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(2, keys.maxSimultaneous)
        pad.onSample(16, sample())
        assertEquals(0, keys.pressed.size)
        assertEquals(listOf("DPAD_LEFT", "DPAD_UP"), keys.seen.map { it.name })
        assertFalse(pad.isActive())
    }

    @Test
    fun `after a reset the hat presses again`() {
        val keys = KeyTracker()
        val pad = GamepadTracker(axes, keys)
        pad.onSample(0, sample(hx = 1f))
        keys.clearPressed()
        pad.resetHat()
        pad.onSample(8, sample(hx = 1f))
        assertTrue(keys.isPressed(KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun `a small drift is not activity but a push is`() {
        val pad = GamepadTracker(axes, KeyTracker())
        pad.onSample(0, sample(x = 0.05f, y = -0.03f))
        assertFalse(pad.isActive())
        pad.onSample(8, sample(z = 0.8f))
        assertTrue(pad.isActive())
    }

    @Test
    fun `a stick that does not move keeps its trail while other axes move`() {
        val pad = GamepadTracker(axes, KeyTracker())
        val left = pad.left!!
        var t = 0L
        for (i in 0 until 100) {
            val a = i / 100.0 * 2 * Math.PI
            pad.onSample(t, sample(x = kotlin.math.cos(a).toFloat(), y = kotlin.math.sin(a).toFloat()))
            t += 8
        }
        pad.onSample(t, sample())
        val circle = left.trail()
        assertEquals(101, circle.size)
        // 接着只转右摇杆、按扳机：左摇杆一直在原点，轨迹不该被原点的重复点挤掉
        for (i in 0 until 600) {
            t += 8
            pad.onSample(t, sample(z = (i % 50) / 50f, lt = (i % 20) / 20f))
        }
        assertEquals(101, left.trailSize)
        assertEquals(circle.xs.toList(), left.trail().xs.toList())
        assertEquals(0f, left.x, 0f)
        assertTrue(left.hasData)
        assertEquals(512, pad.right!!.trailSize)
    }

    @Test
    fun `clearing trails keeps triggers and positions`() {
        val pad = GamepadTracker(axes, KeyTracker())
        pad.onSample(0, sample(x = 0.6f, lt = 0.4f))
        pad.clearTrails()
        val left = pad.left!!
        assertEquals(0, left.trailSize)
        assertEquals(0.6f, left.x, 0f)
        assertEquals(0.4f, pad.trigger(left = true, nowMillis = 0)!!.seenMax!!, 0f)
    }
}
