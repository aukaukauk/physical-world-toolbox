package dev.toolbox.feature.inputtest

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputTestModelTest {

    // ── 设备种类、吃不吃按键 ──

    @Test
    fun `gamepad sources make a gamepad even with a keyboard source`() {
        assertEquals(DeviceKind.GAMEPAD, deviceKind(InputDevice.SOURCE_GAMEPAD, InputDevice.KEYBOARD_TYPE_NONE))
        assertEquals(
            DeviceKind.GAMEPAD,
            deviceKind(
                InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC,
            ),
        )
        assertEquals(DeviceKind.GAMEPAD, deviceKind(InputDevice.SOURCE_JOYSTICK, InputDevice.KEYBOARD_TYPE_NONE))
    }

    @Test
    fun `alphabetic keyboard is a keyboard`() {
        assertEquals(DeviceKind.KEYBOARD, deviceKind(InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertEquals(
            DeviceKind.KEYBOARD,
            deviceKind(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_MOUSE, InputDevice.KEYBOARD_TYPE_ALPHABETIC),
        )
    }

    @Test
    fun `remotes and mice are not listed`() {
        assertNull(deviceKind(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC))
        assertNull(deviceKind(InputDevice.SOURCE_MOUSE, InputDevice.KEYBOARD_TYPE_NONE))
        assertNull(deviceKind(InputDevice.SOURCE_TOUCHPAD, InputDevice.KEYBOARD_TYPE_NONE))
    }

    @Test
    fun `keys from external keyboards and gamepads are consumed`() {
        assertTrue(shouldConsumeKey(external = true, virtual = false, source = InputDevice.SOURCE_KEYBOARD))
        assertTrue(shouldConsumeKey(external = true, virtual = false, source = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_KEYBOARD))
        assertTrue(shouldConsumeKey(external = true, virtual = false, source = InputDevice.SOURCE_DPAD))
    }

    @Test
    fun `built-in, virtual and mouse keys pass through`() {
        // 手机自己的音量键
        assertFalse(shouldConsumeKey(external = false, virtual = false, source = InputDevice.SOURCE_KEYBOARD))
        // 屏幕手势产生的返回
        assertFalse(shouldConsumeKey(external = false, virtual = true, source = InputDevice.SOURCE_KEYBOARD))
        assertFalse(shouldConsumeKey(external = true, virtual = true, source = InputDevice.SOURCE_KEYBOARD))
        // 鼠标右键的返回
        assertFalse(shouldConsumeKey(external = true, virtual = false, source = InputDevice.SOURCE_MOUSE))
    }

    // ── 摇杆配对 ──

    @Test
    fun `standard mapping uses Z RZ for the right stick and the trigger axes`() {
        val layout = GamepadLayout.from(
            setOf(
                MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS,
                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
            ),
        )
        assertEquals(StickAxes(MotionEvent.AXIS_X, MotionEvent.AXIS_Y), layout.left)
        assertEquals(StickAxes(MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ), layout.right)
        assertEquals(MotionEvent.AXIS_LTRIGGER, layout.leftTrigger)
        assertEquals(MotionEvent.AXIS_RTRIGGER, layout.rightTrigger)
        assertFalse(layout.triggersGuessed)
        assertEquals(StickAxes(MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y), layout.hat)
    }

    @Test
    fun `brake and gas stand in for the trigger axes`() {
        val layout = GamepadLayout.from(
            setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS),
        )
        assertEquals(MotionEvent.AXIS_BRAKE, layout.leftTrigger)
        assertEquals(MotionEvent.AXIS_GAS, layout.rightTrigger)
        assertEquals(StickAxes(MotionEvent.AXIS_RX, MotionEvent.AXIS_RY), layout.right)
        assertFalse(layout.triggersGuessed)
    }

    @Test
    fun `without trigger axes Z and RZ are guessed as triggers when RX RY exist`() {
        val layout = GamepadLayout.from(
            setOf(
                MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
            ),
        )
        assertEquals(StickAxes(MotionEvent.AXIS_RX, MotionEvent.AXIS_RY), layout.right)
        assertEquals(MotionEvent.AXIS_Z, layout.leftTrigger)
        assertEquals(MotionEvent.AXIS_RZ, layout.rightTrigger)
        assertTrue(layout.triggersGuessed)
    }

    @Test
    fun `without trigger axes a lone Z RZ pair is the right stick`() {
        val layout = GamepadLayout.from(setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ))
        assertEquals(StickAxes(MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ), layout.right)
        assertNull(layout.leftTrigger)
        assertFalse(layout.triggersGuessed)
    }

    @Test
    fun `only X and Y gives one stick`() {
        val layout = GamepadLayout.from(setOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y))
        assertEquals(StickAxes(MotionEvent.AXIS_X, MotionEvent.AXIS_Y), layout.left)
        assertNull(layout.right)
        assertNull(layout.leftTrigger)
        assertNull(layout.rightTrigger)
        assertNull(layout.hat)
        assertTrue(layout.hasSticks)
    }

    @Test
    fun `no axes gives nothing`() {
        val layout = GamepadLayout.from(emptySet())
        assertEquals(GamepadLayout(null, null, null, null, triggersGuessed = false, hat = null), layout)
        assertFalse(layout.hasSticks)
    }

    // ── 方向键轴 ──

    @Test
    fun `hat axes become dpad keys`() {
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_LEFT), hatKeys(-1f, 0f))
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN), hatKeys(1f, 1f))
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_UP), hatKeys(0f, -1f))
        assertEquals(emptySet<Int>(), hatKeys(0.2f, 0f))
    }

    @Test
    fun `standard buttons are thirteen buttons plus four directions`() {
        assertEquals(17, StandardButtons.ALL.size)
        assertEquals(17, StandardButtons.CODES.distinct().size)
        assertTrue(StandardButtons.ALL.containsAll(StandardButtons.DPAD))
        StandardButtons.ALL.forEach { assertFalse(it.name.startsWith("KEYCODE_")) }
    }

    // ── 格式 ──

    @Test
    fun `axis values carry a sign and a real minus`() {
        assertEquals("+0.012", InputTestFormat.signed3(0.012f))
        assertEquals("−0.004", InputTestFormat.signed3(-0.004f))
        assertEquals("0.000", InputTestFormat.signed3(-0.0001f))
        assertEquals("0.000", InputTestFormat.signed3(0f))
        assertEquals("+1.000", InputTestFormat.signed3(1f))
        assertEquals("—", InputTestFormat.signed3(Float.NaN))
    }

    @Test
    fun `fixed values have no plus sign`() {
        assertEquals("0.37", InputTestFormat.fixed(0.37f, 2))
        assertEquals("−1.000", InputTestFormat.fixed(-1f, 3))
        assertEquals("0.00", InputTestFormat.fixed(-0.001f, 2))
        assertEquals("4.1", InputTestFormat.percent1(0.041f))
        assertEquals("125", InputTestFormat.hz(125.3f))
    }

    @Test
    fun `vendor and product ids are four upper hex digits`() {
        assertEquals("045E", InputTestFormat.hex4(0x045E))
        assertEquals("0B13", InputTestFormat.hex4(0x0B13))
        assertEquals("0000", InputTestFormat.hex4(0))
    }
}
