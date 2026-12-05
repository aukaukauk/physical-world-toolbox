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
        assertEquals(0.37f, pad.trigger(left = true)!!.value, 0f)
        assertTrue(pad.value(MotionEvent.AXIS_GAS).isNaN())
        assertEquals(1L, pad.samples)
    }

    @Test
    fun `triggers remember the lowest and highest values`() {
        val pad = GamepadTracker(axes, KeyTracker())
        assertNull(pad.trigger(left = true)!!.seenMax)
        listOf(0.05f, 0.5f, 0.91f, 0.3f, 0.05f).forEachIndexed { i, v -> pad.onSample(i * 8L, sample(lt = v)) }
        val t = pad.trigger(left = true)!!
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
        val t = pad.trigger(left = false)!!
        assertNull(t.shortOfFull)
        assertNull(t.restsAbove)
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
        val t = pad.trigger(left = true)!!
        assertNull(t.restsAbove)
        assertEquals(0.8f, t.shortOfFull!!, 0f)
        assertEquals(0f, t.fraction, 0f)
        pad.onSample(24, guessedSample(1f))
        assertNull(pad.trigger(left = true)!!.shortOfFull)
        assertEquals(1f, pad.trigger(left = true)!!.fraction, 0f)
    }

    @Test
    fun `a guessed trigger resting above minus one is reported`() {
        val pad = GamepadTracker(guessedAxes, KeyTracker())
        listOf(-0.9f, -0.9f).forEachIndexed { i, v -> pad.onSample(i * 8L, guessedSample(v)) }
        val t = pad.trigger(left = true)!!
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
    fun `clearing trails keeps triggers and positions`() {
        val pad = GamepadTracker(axes, KeyTracker())
        pad.onSample(0, sample(x = 0.6f, lt = 0.4f))
        pad.clearTrails()
        val left = pad.left!!
        assertEquals(0, left.trailSize)
        assertEquals(0.6f, left.x, 0f)
        assertEquals(0.4f, pad.trigger(left = true)!!.seenMax!!, 0f)
    }
}
