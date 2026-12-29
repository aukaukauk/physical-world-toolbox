package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputPoseTest {

    private fun stick(x: Float, y: Float, flat: Float = 0f, hasData: Boolean = true) =
        StickView(x, y, hasData, StickTrail.EMPTY, flat, Roundness(null, 36))

    private fun trigger(value: Float) =
        TriggerView(value, AxisInfo(MotionEvent.AXIS_LTRIGGER, "LTRIGGER", 0f, 1f, 0f), null, null, null, pressed = false)

    private fun pad(left: StickView? = null, leftTrigger: TriggerView? = null, dpad: Set<Int> = emptySet()) = PadView(
        layout = GamepadLayout.from(emptySet()), left = left, right = null, leftTrigger = leftTrigger, rightTrigger = null,
        dpad = dpad, hasDpad = true, rateHz = null, axes = emptyList(), rest = null,
    )

    @Test
    fun `a small drift does not light the stick`() {
        assertFalse(padPose(pad(stick(0.05f, 0.05f)), KeysView()).left.active)
        assertTrue(padPose(pad(stick(0.3f, 0f)), KeysView()).left.active)
        // 声明的死区更大时按死区算
        assertFalse(padPose(pad(stick(0.15f, 0f, flat = 0.2f)), KeysView()).left.active)
        val thumb = KeysView(pressedCodes = setOf(KeyEvent.KEYCODE_BUTTON_THUMBL))
        assertTrue(padPose(pad(stick(0f, 0f)), thumb).left.active)
    }

    @Test
    fun `a corner position stays inside the circle`() {
        val pose = padPose(pad(stick(1f, -1f)), KeysView()).left
        assertEquals(1f, hypot(pose.x, pose.y), 1e-5f)
        assertTrue(pose.x > 0 && pose.y < 0)
        assertEquals(StickPose(), padPose(pad(stick(0.9f, 0f, hasData = false)), KeysView()).left)
    }

    @Test
    fun `triggers follow the axis and fall back to the button`() {
        val button = KeysView(pressedCodes = setOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2))
        assertEquals(0.4f, padPose(pad(leftTrigger = trigger(0.4f)), button).leftTrigger, 1e-6f)
        assertEquals(1f, padPose(pad(), button).rightTrigger, 0f)
        assertEquals(0f, padPose(pad(leftTrigger = trigger(Float.NaN)), KeysView()).leftTrigger, 0f)
    }

    @Test
    fun `the d-pad lights from the axis as well as from keys`() {
        val pose = padPose(pad(dpad = setOf(KeyEvent.KEYCODE_DPAD_UP)), KeysView(pressedCodes = setOf(KeyEvent.KEYCODE_BUTTON_A)))
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_BUTTON_A), pose.pressed)
    }

    @Test
    fun `drift shows a number only for a clean measurement`() {
        fun rest(moved: Boolean = false, noData: Boolean = false) = StickRest(RestResult(0.03f, 0f, 0.03f, 0f, moved), noData, 0f)
        assertEquals(DriftReading(offset = 0.03f), driftReading(rest(), present = true, measuring = false))
        assertEquals(DriftReading(), driftReading(rest(), present = true, measuring = true))
        assertEquals(DriftReading(), driftReading(null, present = true, measuring = false))
        assertEquals(DriftReading(note = DriftNote.MOVED), driftReading(rest(moved = true), present = true, measuring = false))
        assertEquals(DriftReading(note = DriftNote.NO_DATA), driftReading(rest(noData = true), present = true, measuring = false))
        assertEquals(DriftReading(note = DriftNote.ABSENT), driftReading(null, present = false, measuring = false))
    }

    @Test
    fun `every keyboard row is equally wide and no key is drawn twice`() {
        for (row in KeyboardLayout.rows) assertEquals(KeyboardLayout.ROW_UNITS, row.map { it.units }.sum(), 0f)
        val codes = KeyboardLayout.rows.flatten().map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.containsAll((KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z).toList()))
        assertTrue(codes.containsAll((KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9).toList()))
    }
}
