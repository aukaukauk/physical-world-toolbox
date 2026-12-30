package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadGesturesTest {

    /** 把动作记成一串文字；移动、滚动、缩放只累计总量。 */
    private class Log : TouchpadSink {
        val events = mutableListOf<String>()
        var movedX = 0f
        var movedY = 0f
        var scrolledX = 0f
        var scrolledY = 0f
        var zoomed = 0f
        override fun move(dx: Float, dy: Float) {
            movedX += dx
            movedY += dy
        }

        override fun button(mask: Int, pressed: Boolean) {
            events += (if (pressed) "down" else "up") + mask
        }

        override fun click(mask: Int) {
            events += "click$mask"
        }

        override fun scroll(dx: Float, dy: Float) {
            scrolledX += dx
            scrolledY += dy
        }

        override fun zoom(spread: Float) {
            zoomed += spread
        }

        override fun swipe(fingers: Int, direction: SwipeDirection) {
            events += "swipe$fingers$direction"
        }

        override fun release() = Unit
    }

    private val log = Log()
    private val pad = TouchpadGestures(log)
    private var now = 1_000L

    /** 几根手指横着排开，间隔 [gap]，一起从原点走到 (dx, dy)。 */
    private fun fingers(count: Int, dx: Float = 0f, dy: Float = 0f, gap: Float = 60f) =
        List(count) { TouchPoint(it.toLong(), 100f + it * gap + dx, 100f + dy) }

    private fun touch(points: List<TouchPoint>, after: Long = 10) {
        now += after
        pad.onTouch(points, now)
    }

    private fun lift(after: Long = 10) = touch(emptyList(), after)

    private fun drag(count: Int, dx: Float, dy: Float) {
        touch(fingers(count))
        for (i in 1..10) touch(fingers(count, dx * i / 10, dy * i / 10))
    }

    private fun tap(count: Int) {
        touch(fingers(count))
        lift(80)
    }

    @Test
    fun `one finger moves the cursor`() {
        drag(1, 100f, -50f)
        lift(500)
        assertEquals(90f, log.movedX, 0.1f)
        assertEquals(-45f, log.movedY, 0.1f)
        assertTrue(log.events.isEmpty())
    }

    @Test
    fun `a tap presses and lets go after the wait`() {
        tap(1)
        assertEquals(listOf("down1"), log.events)
        assertTrue(pad.waiting)
        pad.settle()
        assertEquals(listOf("down1", "up1"), log.events)
        assertFalse(pad.waiting)
    }

    @Test
    fun `slow or long touches are not taps`() {
        touch(fingers(1))
        lift(TAP_MAX_MILLIS)
        touch(fingers(1))
        touch(fingers(1, TAP_MAX_DP))
        lift()
        assertTrue(log.events.isEmpty())
    }

    @Test
    fun `short movement sent to the cursor must not also click on lift`() {
        touch(fingers(1))
        touch(fingers(1, 3f))
        touch(fingers(1, 7f))
        lift()
        assertEquals(4f, log.movedX, 0f)
        assertTrue(log.events.isEmpty())
        assertFalse(pad.waiting)
    }

    @Test
    fun `a short drag releases the button without a second click`() {
        tap(1)
        touch(fingers(1))
        touch(fingers(1, 3f))
        touch(fingers(1, 7f))
        lift()
        assertEquals(4f, log.movedX, 0f)
        assertEquals(listOf("down1", "up1"), log.events)
        assertFalse(pad.waiting)
    }

    @Test
    fun `a stationary sample after crossing slop still allows a tap`() {
        touch(fingers(1))
        touch(fingers(1, 3f))
        touch(fingers(1, 3f))
        lift()
        assertTrue(pad.waiting)
        pad.settle()
        assertEquals(listOf("down1", "up1"), log.events)
    }

    @Test
    fun `two taps make a double click`() {
        tap(1)
        tap(1)
        assertEquals(listOf("down1", "up1", "click1"), log.events)
        assertFalse(pad.waiting)
    }

    @Test
    fun `a tap followed by a drag keeps the button down`() {
        tap(1)
        drag(1, 80f, 0f)
        assertEquals(listOf("down1"), log.events)
        assertTrue(log.movedX > 60f)
        lift(500)
        assertEquals(listOf("down1", "up1"), log.events)
    }

    @Test
    fun `two and three finger taps`() {
        tap(2)
        tap(3)
        tap(4)
        assertEquals(listOf("click2", "click4"), log.events)
    }

    @Test
    fun `fingers may land and lift one after another in a tap`() {
        touch(fingers(1))
        touch(fingers(2), 30)
        touch(fingers(1), 60)
        lift(20)
        assertEquals(listOf("click2"), log.events)
    }

    @Test
    fun `two fingers scroll along one axis`() {
        touch(fingers(2))
        for (i in 1..10) touch(fingers(2, dx = i * 1f, dy = i * 10f))
        lift()
        assertEquals(90f, log.scrolledY, 0.1f)
        assertEquals(0f, log.scrolledX, 0f)
        assertEquals(0f, log.movedY, 0f)
        assertTrue(log.events.isEmpty())
    }

    @Test
    fun `lifting one finger after scrolling does not move the cursor`() {
        drag(2, 0f, 60f)
        touch(fingers(1, 0f, 60f))
        touch(fingers(1, 0f, 120f))
        lift()
        assertEquals(0f, log.movedY, 0f)
    }

    @Test
    fun `spreading two fingers zooms`() {
        for (i in 0..10) touch(fingers(2, dx = -i * 3f, gap = 60f + i * 6f))
        lift()
        assertTrue(log.zoomed > 40f)
        assertEquals(0f, log.scrolledX, 0f)
    }

    @Test
    fun `three and four finger swipes fire once`() {
        drag(3, 0f, -120f)
        lift()
        drag(4, 120f, 10f)
        lift()
        assertEquals(listOf("swipe3UP", "swipe4RIGHT"), log.events)
    }

    @Test
    fun `a late fourth finger does not swipe again`() {
        drag(3, 0f, 60f)
        touch(fingers(4, 0f, 60f))
        touch(fingers(4, 0f, 160f))
        lift()
        assertEquals(listOf("swipe3DOWN"), log.events)
    }

    @Test
    fun `a second finger after a tap lets the button go first`() {
        tap(1)
        touch(fingers(2))
        assertEquals(listOf("down1", "up1"), log.events)
    }

    @Test
    fun `a cancelled gesture is not a tap`() {
        touch(fingers(3))
        pad.cancel()
        assertTrue(log.events.isEmpty())
        tap(1)
        pad.cancel()
        assertEquals(listOf("down1", "up1"), log.events)
    }

    @Test
    fun `swipe shortcuts`() {
        val win = HostSystem.WINDOWS
        assertEquals(Keystroke(MODIFIER_LEFT_GUI, HidKeys.TAB), swipeKeystroke(win, 3, SwipeDirection.UP))
        assertEquals(Keystroke(MODIFIER_LEFT_GUI, HidKeys.D), swipeKeystroke(win, 4, SwipeDirection.DOWN))
        assertEquals(Keystroke(MODIFIER_LEFT_ALT, HidKeys.TAB), swipeKeystroke(win, 3, SwipeDirection.LEFT))
        assertEquals(Keystroke(MODIFIER_LEFT_GUI or MODIFIER_LEFT_CTRL, HidKeys.ARROW_RIGHT), swipeKeystroke(win, 4, SwipeDirection.LEFT))
        assertEquals(Keystroke(MODIFIER_LEFT_CTRL, HidKeys.ARROW_LEFT), swipeKeystroke(HostSystem.MAC, 3, SwipeDirection.RIGHT))
        assertEquals(Keystroke(MODIFIER_LEFT_CTRL, HidKeys.ARROW_UP), swipeKeystroke(HostSystem.MAC, 4, SwipeDirection.UP))
    }
}
