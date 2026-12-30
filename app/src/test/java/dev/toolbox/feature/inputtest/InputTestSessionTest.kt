package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputTestSessionTest {

    private fun axis(id: Int, name: String, min: Float = -1f, flat: Float = 0f) = AxisInfo(id, name, min, 1f, flat)

    private val padAxes = listOf(
        axis(MotionEvent.AXIS_X, "X", flat = 0.0625f),
        axis(MotionEvent.AXIS_Y, "Y", flat = 0.0625f),
        axis(MotionEvent.AXIS_Z, "Z"),
        axis(MotionEvent.AXIS_RZ, "RZ"),
        axis(MotionEvent.AXIS_HAT_X, "HAT_X"),
        axis(MotionEvent.AXIS_HAT_Y, "HAT_Y"),
    )

    private fun pad(id: Int, axes: List<AxisInfo> = padAxes, declared: List<KeyRef> = StandardButtons.ALL.take(4)) =
        InputDeviceInfo(id, "Pad $id", 0x045E, 0x0B13, DeviceKind.GAMEPAD, 1, axes, declared, hasVibrator = true, batteryPercent = null)

    private fun keyboard(id: Int) =
        InputDeviceInfo(id, "Keyboard $id", 0x046D, 0xC31C, DeviceKind.KEYBOARD, 0, emptyList(), emptyList(), hasVibrator = false, batteryPercent = null)

    /** 按 [padAxes] 的顺序：X、Y、Z、RZ、HAT_X、HAT_Y。 */
    private fun sample(x: Float = 0f, y: Float = 0f, z: Float = 0f, rz: Float = 0f, hx: Float = 0f, hy: Float = 0f) =
        floatArrayOf(x, y, z, rz, hx, hy)

    // ── 选中哪台 ──

    @Test
    fun `no devices means waiting`() {
        val s = InputTestSession()
        s.setDevices(emptyList(), 0)
        val ui = s.snapshot(0)
        assertNull(ui.selected)
        assertNull(ui.pad)
        assertFalse(ui.restMeasuring)
    }

    @Test
    fun `the first gamepad is selected even when a keyboard is listed first`() {
        val s = InputTestSession()
        s.setDevices(listOf(keyboard(1), pad(2)), 0)
        assertEquals(2, s.selected)
        assertNotNull(s.snapshot(0).pad)
    }

    @Test
    fun `without a gamepad the first keyboard is selected`() {
        val s = InputTestSession()
        s.setDevices(listOf(keyboard(1), keyboard(3)), 0)
        assertEquals(1, s.selected)
        assertNull(s.snapshot(0).pad)
    }

    @Test
    fun `a key press on another device moves the selection until the user picks one`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), keyboard(1)), 0)
        s.onKey(1, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        assertEquals(1, s.selected)
        s.select(2)
        s.onKey(1, down = true, code = KeyEvent.KEYCODE_S, scanCode = 31, name = "S")
        assertEquals(2, s.selected)
        // 没选中的设备的按键照样记着，切过去能看到
        s.select(1)
        assertEquals(2, s.snapshot(0).keys.seenCount)
    }

    @Test
    fun `stick drift does not steal the selection but a push does`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), pad(5)), 0)
        assertEquals(2, s.selected)
        s.onMotionSample(5, 0, sample(x = 0.04f))
        assertEquals(2, s.selected)
        s.onMotionSample(5, 8, sample(x = 0.9f))
        assertEquals(5, s.selected)
    }

    @Test
    fun `removing the selected device returns to the default and forgets its stats`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), keyboard(1)), 0)
        s.select(1)
        s.onKey(1, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        s.setDevices(listOf(pad(2)), 100)
        assertEquals(2, s.selected)
        // 拔掉以后同一个 id 又插上：是新设备，之前的统计没了
        s.setDevices(listOf(pad(2), keyboard(1)), 200)
        s.select(1)
        assertEquals(0, s.snapshot(200).keys.seenCount)
    }

    @Test
    fun `after the manual pick is unplugged events move the selection again`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), pad(5), keyboard(1)), 0)
        s.select(5)
        s.setDevices(listOf(pad(2), keyboard(1)), 10)
        assertEquals(2, s.selected)
        s.onKey(1, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        assertEquals(1, s.selected)
    }

    @Test
    fun `events from unlisted devices are ignored`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        assertFalse(s.isListed(9))
        assertNull(s.axesOf(9))
        s.onKey(9, down = true, code = KeyEvent.KEYCODE_A, scanCode = 30, name = "A")
        s.onMotionSample(9, 0, sample(x = 1f))
        assertEquals(2, s.selected)
        assertEquals(IdleHint.WAITING, s.snapshot(0).idle)
    }

    @Test
    fun `axes of a gamepad come in the declared order and keyboards have none`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), keyboard(1)), 0)
        assertArrayEquals(padAxes.map { it.axis }.toIntArray(), s.axesOf(2))
        assertNull(s.axesOf(1))
    }

    @Test
    fun `refreshing the list keeps the stats of a device that stays`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        s.onMotionSample(2, 0, sample(x = 0.3f))
        s.setDevices(listOf(pad(2).copy(batteryPercent = 70)), 100)
        val ui = s.snapshot(100)
        assertEquals(70, ui.selected!!.batteryPercent)
        assertEquals(0.3f, ui.pad!!.left!!.x, 0f)
    }

    // ── 「连上了但没有事件」 ──

    @Test
    fun `idle hint turns slow after ten seconds without events`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 1_000)
        assertEquals(IdleHint.WAITING, s.snapshot(10_999).idle)
        assertEquals(IdleHint.SLOW, s.snapshot(11_000).idle)
        s.onKey(2, down = true, code = KeyEvent.KEYCODE_BUTTON_A, scanCode = 304, name = "BUTTON_A")
        assertEquals(IdleHint.NONE, s.snapshot(11_000).idle)
    }

    @Test
    fun `a keyboard gets no idle hint because both lines talk about sticks and gamepad modes`() {
        val s = InputTestSession()
        s.setDevices(listOf(keyboard(1)), 1_000)
        assertEquals(IdleHint.NONE, s.snapshot(1_000).idle)
        assertEquals(IdleHint.NONE, s.snapshot(20_000).idle)
    }

    // ── 重列 ──

    @Test
    fun `an unlisted device is relisted once until the list changes`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        assertFalse(s.shouldRelist(2))
        assertTrue(s.shouldRelist(9))
        s.setDevices(listOf(pad(2)), 10)
        s.markUnlisted(9)
        assertFalse(s.shouldRelist(9))
        assertFalse(s.shouldRelist(9))
        // 别的设备照样能重列一次
        assertTrue(s.shouldRelist(11))
        // 列表变了（比如这台设备换了模式重新连上）就再给一次机会
        s.setDevices(listOf(pad(2)), 20)
        assertTrue(s.shouldRelist(9))
    }

    // ── 方向键 ──

    @Test
    fun `the dpad row knows whether the device has a dpad at all`() {
        val noHat = padAxes.take(4)
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), pad(3, axes = noHat, declared = emptyList()), pad(4, axes = noHat, declared = StandardButtons.ALL)), 0)
        assertTrue(s.snapshot(0).pad!!.hasDpad)
        s.select(3)
        assertFalse(s.snapshot(0).pad!!.hasDpad)
        s.select(4)
        assertTrue(s.snapshot(0).pad!!.hasDpad)
    }

    // ── 按键胶囊 ──

    @Test
    fun `declared keys come first and the count only counts them`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2, declared = StandardButtons.ALL.take(4))), 0)
        s.onKey(2, true, KeyEvent.KEYCODE_BUTTON_A, 304, "BUTTON_A")
        s.onKey(2, false, KeyEvent.KEYCODE_BUTTON_A, 304, "")
        s.onKey(2, true, KeyEvent.KEYCODE_BUTTON_B, 305, "BUTTON_B")
        s.onKey(2, true, KeyEvent.KEYCODE_BUTTON_C, 306, "BUTTON_C")
        val keys = s.snapshot(0).keys
        // 声明的 4 个 + 方向键轴补上的 4 个方向，再接上声明之外的 BUTTON_C
        assertEquals(8, keys.declaredTotal)
        assertEquals(2, keys.declaredSeen)
        assertEquals(
            listOf("BUTTON_A", "BUTTON_B", "BUTTON_X", "BUTTON_Y", "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "BUTTON_C"),
            keys.chips.map { it.name },
        )
        assertEquals(
            listOf(ChipState.SEEN, ChipState.PRESSED, ChipState.IDLE),
            keys.chips.take(3).map { it.state },
        )
        assertEquals(ChipState.PRESSED, keys.chips.last().state)
    }

    @Test
    fun `hat dpad lights the same chips as dpad keys`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        s.onMotionSample(2, 0, sample(hx = -1f))
        val ui = s.snapshot(0)
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_LEFT), ui.pad!!.dpad)
        assertEquals(ChipState.PRESSED, ui.keys.chips.first { it.name == "DPAD_LEFT" }.state)
        assertEquals(1, ui.keys.chips.count { it.name == "DPAD_LEFT" })
    }

    @Test
    fun `a gamepad without hat axes only lists its declared keys`() {
        val axes = padAxes.take(4)
        val s = InputTestSession()
        s.setDevices(listOf(pad(2, axes = axes, declared = emptyList())), 0)
        val keys = s.snapshot(0).keys
        assertEquals(0, keys.declaredTotal)
        assertTrue(keys.chips.isEmpty())
    }

    @Test
    fun `keyboard chips are the keys seen`() {
        val s = InputTestSession()
        s.setDevices(listOf(keyboard(1)), 0)
        s.onKey(1, true, KeyEvent.KEYCODE_A, 30, "A")
        s.onKey(1, true, KeyEvent.KEYCODE_UNKNOWN, 123, "")
        s.onKey(1, false, KeyEvent.KEYCODE_A, 30, "")
        val keys = s.snapshot(0).keys
        assertEquals(listOf(KeyChip("A", 30, ChipState.SEEN), KeyChip("", 123, ChipState.PRESSED)), keys.chips)
        assertEquals(1, keys.pressedCount)
        assertEquals(2, keys.maxSimultaneous)
        assertEquals(3, keys.log.size)
        s.clearKeys()
        val cleared = s.snapshot(0).keys
        assertEquals(1, cleared.seenCount)
        assertEquals(1, cleared.maxSimultaneous)
        assertTrue(cleared.log.isEmpty())
    }

    @Test
    fun `pause releases held keys and the hat`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), keyboard(1)), 0)
        s.onMotionSample(2, 0, sample(hx = 1f))
        s.onKey(1, true, KeyEvent.KEYCODE_A, 30, "A")
        s.pause()
        assertEquals(0, s.snapshot(0).keys.pressedCount)
        s.select(2)
        assertTrue(s.snapshot(0).pad!!.dpad.isEmpty())
        // 回来以后方向键轴还按着，下一个采样重新点亮
        s.onMotionSample(2, 8, sample(hx = 1f))
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_RIGHT), s.snapshot(8).pad!!.dpad)
    }

    // ── 静止偏移 ──

    private fun SessionClock.runRest(s: InputTestSession, frameMillis: Long = 16): Int {
        var frames = 0
        while (s.restTick(now)) {
            now += frameMillis
            frames++
        }
        return frames
    }

    private class SessionClock(var now: Long)

    @Test
    fun `rest takes two seconds and averages the latest values every frame`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        s.onMotionSample(2, 0, sample(x = 0.03f, y = -0.04f, z = 0.01f))
        val clock = SessionClock(100)
        assertTrue(s.startRest(clock.now))
        assertTrue(s.snapshot(clock.now).restMeasuring)
        val frames = clock.runRest(s)
        assertTrue("帧数 $frames", frames in 120..130)
        val ui = s.snapshot(clock.now)
        assertFalse(ui.restMeasuring)
        val rest = ui.pad!!.rest!!
        val left = rest.left!!
        assertEquals(0.05f, left.result.offset, 1e-5f)
        assertFalse(left.noData)
        assertEquals(0.0625f, left.flat, 0f)
        assertEquals(0.01f, rest.right!!.result.offset, 1e-5f)
        assertEquals(RestVerdict.INSIDE_DEADZONE to 0.0625f, restVerdict(rest))
    }

    @Test
    fun `a stick that never reported is flagged`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        assertTrue(s.startRest(0))
        SessionClock(0).runRest(s)
        val rest = s.snapshot(3_000).pad!!.rest!!
        val left = rest.left!!
        assertTrue(left.noData)
        assertEquals(0f, left.result.offset, 0f)
    }

    @Test
    fun `a push while measuring is reported as moved`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        assertTrue(s.startRest(0))
        s.restTick(0)
        s.onMotionSample(2, 16, sample(x = 0.9f))
        s.restTick(16)
        s.onMotionSample(2, 32, sample())
        SessionClock(32).runRest(s)
        val rest = s.snapshot(3_000).pad!!.rest!!
        assertTrue(rest.left!!.result.moved)
        assertEquals(RestVerdict.MOVED, restVerdict(rest).first)
    }

    @Test
    fun `same id with new axes cancels drift instead of averaging two layouts`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        s.onMotionSample(2, 0, sample(x = 0.3f))
        assertTrue(s.startRest(0))
        repeat(60) { s.restTick(it * 16L) }
        s.setDevices(listOf(pad(2, padAxes.take(2))), 1_000)
        assertFalse(s.restMeasuring)
        s.onMotionSample(2, 1_000, floatArrayOf(0f, 0f))
        assertFalse(s.restTick(2_000))
        assertNull(s.snapshot(2_000).pad!!.rest)
    }

    @Test
    fun `keys and axes follow relisting hat history and pause without changing older snapshots`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(1, declared = emptyList())), 0)
        val idle = s.snapshot(0)
        s.onMotionSample(1, 1, sample(hx = -1f, hy = 1f))
        s.onKey(1, true, KeyEvent.KEYCODE_BUTTON_A, 22, "A")
        val held = s.snapshot(1)
        assertEquals(3, held.keys.pressedCount)
        val diagonal = checkNotNull(held.pad)
        assertEquals(setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN), diagonal.dpad)
        assertEquals(held.keys, s.snapshot(2).keys)
        s.setDevices(listOf(pad(1)), 3)
        val declared = s.snapshot(3)
        assertEquals(4, idle.keys.declaredTotal)
        assertTrue(declared.keys.declaredTotal > held.keys.declaredTotal)
        s.clearKeys()
        assertTrue(s.snapshot(4).keys.log.isEmpty())
        assertTrue(held.keys.log.isNotEmpty())
        s.pause()
        assertTrue(s.snapshot(5).pad!!.dpad.isEmpty())
        assertEquals(0, s.snapshot(5).keys.pressedCount)
        assertEquals(0f, idle.pad!!.axes[4].second)
        assertEquals(-1f, diagonal.axes[4].second)
    }

    @Test
    fun `rest is cancelled by pause, by switching device and by unplugging`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), pad(5)), 0)

        assertTrue(s.startRest(0))
        s.pause()
        assertFalse(s.restTick(16))
        assertNull(s.snapshot(16).pad!!.rest)

        assertTrue(s.startRest(0))
        s.onMotionSample(5, 16, sample(x = 0.9f))
        assertEquals(5, s.selected)
        assertFalse(s.restMeasuring)

        assertTrue(s.startRest(0))
        s.setDevices(listOf(pad(2)), 50)
        assertFalse(s.restMeasuring)
        assertFalse(s.restTick(60))
    }

    @Test
    fun `cancelling a rest measurement leaves no result`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        assertTrue(s.startRest(0))
        s.restTick(0)
        s.cancelRest()
        assertFalse(s.restTick(2_100))
        assertNull(s.snapshot(2_100).pad!!.rest)
    }

    @Test
    fun `rest needs a gamepad with sticks`() {
        val s = InputTestSession()
        s.setDevices(listOf(keyboard(1)), 0)
        assertFalse(s.startRest(0))
        s.setDevices(listOf(pad(2, axes = emptyList())), 0)
        assertFalse(s.startRest(0))
        assertFalse(s.snapshot(0).pad!!.layout.hasSticks)
    }

    @Test
    fun `verdict without a declared deadzone or outside it`() {
        fun stick(offset: Float, flat: Float) = StickRest(RestResult(offset, 0f, offset, 0f, moved = false), noData = false, flat = flat)
        assertEquals(RestVerdict.NO_DEADZONE, restVerdict(RestOutcome(stick(0.2f, 0f), null)).first)
        assertEquals(RestVerdict.OUTSIDE_DEADZONE to 0.05f, restVerdict(RestOutcome(stick(0.02f, 0.05f), stick(0.08f, 0.05f))))
        assertEquals(RestVerdict.INSIDE_DEADZONE to 0.1f, restVerdict(RestOutcome(stick(0.02f, 0.05f), stick(0.08f, 0.1f))))
    }

    // ── 轨迹、轴 ──

    @Test
    fun `clearing the trail only touches the selected gamepad`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2), pad(5)), 0)
        s.onMotionSample(2, 0, sample(x = 0.1f))
        s.onMotionSample(5, 0, sample(x = 0.1f))
        s.clearTrails()
        assertEquals(0, s.snapshot(0).pad!!.left!!.trail.size)
        s.select(5)
        assertEquals(1, s.snapshot(0).pad!!.left!!.trail.size)
    }

    @Test
    fun `all axes are listed with their current values`() {
        val s = InputTestSession()
        s.setDevices(listOf(pad(2)), 0)
        s.onMotionSample(2, 0, sample(x = 0.5f, rz = -0.25f))
        val axes = s.snapshot(0).pad!!.axes
        assertEquals(padAxes, axes.map { it.first })
        assertEquals(listOf(0.5f, 0f, 0f, -0.25f, 0f, 0f), axes.map { it.second })
    }
}
