package dev.toolbox.feature.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新行来了，终端画面跟不跟到最底下。 */
class TailFollowTest {

    /**
     * 照列表的做法排的假画面，一行一排字。不跟的时候停在原来那一行上，底下多出几行就有几行看不到；
     * 那一行要是已经被挤出缓冲，就停在原来的格数上，内容从眼前流过去。
     */
    private class Screen(private val maxLines: Int = 500) {
        private val tail = TailFollow()
        private var first = 0L
        private var last = -1L
        private var scrolling = false
        private var backToEnd = false
        private var now = 100_000L

        /** 离最底下还有多少像素。 */
        private var position = 0

        val below get() = position / ROW
        val atEnd get() = position == 0

        /** 又来了 [lines] 行，离上一份隔了 [after] 毫秒；数据不断时画面每 50 毫秒刷新一次。 */
        fun receive(lines: Int, after: Long = 50) {
            last += lines
            first = maxOf(first, last - maxLines + 1)
            if (follow(after)) position = 0 else if (below + lines < maxLines) position += lines * ROW
        }

        /** 设备整屏清掉，重新写 [lines] 行：以前的行都认不出了，不跟的时候停在原来的格数上。 */
        fun redraw(lines: Int, after: Long = 50) {
            first = last + 1
            last += lines
            if (follow(after)) position = 0
        }

        private fun follow(after: Long): Boolean {
            now += after
            return tail.shouldFollow(first, last, below, position % ROW, ROW.toFloat(), scrolling, backToEnd, now)
        }

        /** 手指拖着不放：正数往上翻，负数往最底下翻。 */
        fun drag(pixels: Int) {
            val to = (position + pixels).coerceAtLeast(0)
            scrolling = true
            backToEnd = to < position
            position = to
        }

        fun release() {
            scrolling = false
        }
    }

    @Test
    fun `rests at the end and moves along with new lines`() {
        val screen = Screen()
        repeat(100) {
            screen.receive(7)
            assertTrue(screen.atEnd)
        }
    }

    @Test
    fun `stays where it was once scrolled up`() {
        val screen = Screen()
        screen.receive(50)
        screen.drag(10 * ROW)
        screen.receive(3)
        screen.release()
        screen.receive(20)
        screen.receive(1)
        assertEquals(10 + 3 + 20 + 1, screen.below)
    }

    @Test
    fun `follows again after scrolling back to the end`() {
        val screen = Screen()
        screen.receive(50)
        screen.drag(10 * ROW)
        screen.release()
        screen.receive(5)
        screen.drag(-15 * ROW)
        // 手指还没松开也接着跟
        screen.receive(5)
        assertTrue(screen.atEnd)
        screen.release()
        screen.receive(5)
        assertTrue(screen.atEnd)
    }

    @Test
    fun `a nudge of a few pixels does not stop it`() {
        val screen = Screen()
        screen.receive(50)
        screen.drag(ROW - 1)
        // 还拖着的时候不往回拽，松手以后最后一排字还露着才接着跟
        screen.receive(1)
        assertEquals(1, screen.below)

        val still = Screen()
        still.receive(50)
        still.drag(ROW - 1)
        still.release()
        still.receive(1)
        assertTrue(still.atEnd)

        val oneRowUp = Screen()
        oneRowUp.receive(50)
        oneRowUp.drag(ROW)
        oneRowUp.release()
        oneRowUp.receive(1)
        assertEquals(2, oneRowUp.below)
    }

    @Test
    fun `gets back to the end even when lines arrive faster than the finger moves`() {
        val screen = Screen()
        screen.receive(500)
        screen.drag(100 * ROW)
        screen.release()
        screen.receive(20)
        // 每次往回翻 10 行，同时又来 20 行：离最底下只会越来越远
        var rounds = 0
        while (!screen.atEnd && rounds < 50) {
            screen.drag(-10 * ROW)
            screen.receive(20)
            rounds++
        }
        assertTrue("翻了 $rounds 次", screen.atEnd)

        // 跟上以后手指没松，又往上翻：放开，不再拽回去
        screen.drag(3 * ROW)
        repeat(5) { screen.receive(20) }
        assertEquals(3 + 5 * 20, screen.below)
    }

    @Test
    fun `short stops between swipes do not start it over`() {
        val screen = Screen()
        screen.receive(500)
        screen.drag(100 * ROW)
        screen.release()
        screen.receive(20)
        // 滑一下、停半秒、再滑：停的工夫来的行比滑过去的还多
        var swipes = 0
        while (!screen.atEnd && swipes < 50) {
            screen.drag(-10 * ROW)
            screen.receive(20)
            screen.release()
            repeat(10) { screen.receive(20) }
            swipes++
        }
        assertTrue("滑了 $swipes 下", screen.atEnd)
    }

    @Test
    fun `reading on slowly is not cut short`() {
        val screen = Screen()
        screen.receive(100)
        screen.drag(20 * ROW)
        screen.release()
        // 看几秒往下挪两行，早就看过了刚往回滑时的最后一行，底下一直还有没看到的：不拽
        repeat(30) { round ->
            screen.receive(2, after = 2_000)
            screen.drag(-2 * ROW)
            screen.receive(1)
            screen.release()
            assertEquals(20 + round + 1, screen.below)
        }
    }

    @Test
    fun `holding the finger still counts as a stop`() {
        val screen = Screen()
        screen.receive(100)
        screen.drag(5 * ROW)
        // 按着不动看了三秒，再往回挪几行接着看：越过刚开始拖时的最后一行也不拽
        repeat(60) { screen.receive(1) }
        screen.drag(-6 * ROW)
        screen.receive(1)
        assertEquals(5 + 60 - 6 + 1, screen.below)
        screen.drag(-2 * ROW)
        screen.receive(1)
        assertEquals(60 - 2 + 1, screen.below)
    }

    @Test
    fun `a table drawn over and over stays where it was scrolled to`() {
        val screen = Screen()
        repeat(5) { screen.redraw(30) }
        assertTrue(screen.atEnd)
        screen.drag(12 * ROW)
        repeat(5) { screen.redraw(30) }
        // 手指停住时回弹一点点，或者往下挪一行：后面每重画一遍都还在原处
        screen.drag(-2)
        repeat(5) { screen.redraw(30) }
        assertEquals(11, screen.below)
        screen.release()
        repeat(30) { screen.redraw(30, after = 100) }
        screen.drag(-ROW)
        repeat(5) {
            // 一屏分两次收完的也一样
            screen.redraw(18)
            assertEquals(10, screen.below)
            screen.drag(-1)
        }
        // 拖到最底下就接着跟
        screen.drag(-30 * ROW)
        repeat(5) {
            screen.redraw(30)
            assertTrue(screen.atEnd)
        }
    }

    @Test
    fun `scrolling up is not pulled back when everything on screen has been pushed out`() {
        val screen = Screen(maxLines = 500)
        screen.receive(500)
        repeat(30) {
            screen.drag(ROW)
            screen.receive(200)
            assertFalse(screen.atEnd)
        }
    }

    @Test
    fun `a view that opens scrolled up is left alone`() {
        val tail = TailFollow()
        fun ask(last: Long, below: Int) =
            tail.shouldFollow(first = last - 499, last, below, cut = 0, row = 40f, scrolling = true, backToEnd = true, now = 5_000)
        assertFalse(ask(last = 499, below = 40))
        assertFalse(ask(last = 509, below = 50))
    }

    @Test
    fun `asks for nothing when no line was added`() {
        val tail = TailFollow()
        fun ask(last: Long) =
            tail.shouldFollow(first = 0, last, below = 0, cut = 0, row = 40f, scrolling = false, backToEnd = false, now = 5_000)
        assertTrue(ask(3))
        assertFalse(ask(3))
        assertTrue(ask(4))
    }

    private companion object {
        /** 一排字多高，像素。 */
        const val ROW = 40
    }
}
