package dev.toolbox.feature.usb

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalHistoryTest {
    @Test fun `old snapshots survive edits eviction page boundaries and clearing`() {
        for (limit in listOf(1, 2, 7, 15, 16, 17, 31, 32, 33, 500)) {
            val buffer = TerminalBuffer(limit)
            val expected = ArrayDeque<TerminalLine>()
            val held = ArrayList<Pair<List<TerminalLine>, List<TerminalLine>>>()
            var id = 0L
            repeat(1100) { i ->
                if (i == 875) {
                    buffer.clear()
                    expected.clear()
                    assertTrue(buffer.snapshot().isEmpty())
                }
                val text = "测量🍃$i"
                buffer.receive(text.toByteArray(), TerminalMode.TEXT)
                if (expected.size == limit) expected.removeFirst()
                expected.addLast(TerminalLine(id, LineKind.RX, text))
                val before = buffer.snapshot()
                assertSame(before, buffer.snapshot())
                assertEquals(expected, before)
                val extra = "完成"
                buffer.receive((extra + "\r\n").toByteArray(), TerminalMode.TEXT)
                expected[expected.lastIndex] = TerminalLine(id++, LineKind.RX, text + extra)
                val after = buffer.snapshot()
                assertEquals(text, before.last().text)
                assertNotEquals(before, after)
                assertEquals(after, expected)
                if (i % 31 == 0) {
                    held.add(after to expected.toList())
                    assertThrows(IndexOutOfBoundsException::class.java) { after[-1] }
                    assertThrows(IndexOutOfBoundsException::class.java) { after[limit.coerceAtMost(after.size)] }
                }
            }
            buffer.clear()
            for ((old, rows) in held) {
                assertEquals(old, rows)
                assertEquals(rows, old)
                assertEquals(rows.hashCode(), old.hashCode())
            }
        }
    }

    @Test fun `equality does not confuse unrelated histories with the same last row`() {
        val one = TerminalBuffer()
        val two = TerminalBuffer()
        one.receive("one\nlast".toByteArray(), TerminalMode.TEXT)
        two.receive("two\nlast".toByteArray(), TerminalMode.TEXT)
        val prior = one.snapshot()
        assertFalse(prior == two.snapshot())
        one.receive("\u001b[1Glast".toByteArray(), TerminalMode.TEXT)
        assertEquals(prior, one.snapshot())
        one.receive("\u001b[1G\u001b[31mlast".toByteArray(), TerminalMode.TEXT)
        assertNotEquals(prior, one.snapshot())
        assertTrue(prior.last().spans.isEmpty())
    }

    @Test fun `split hex packets and notices do not mutate a shared partial page`() {
        val buffer = TerminalBuffer()
        repeat(31) { buffer.sent("send $it") }
        buffer.receive(byteArrayOf(1), TerminalMode.HEX)
        val partial = buffer.snapshot()
        buffer.receive(ByteArray(9) { (it + 2).toByte() }, TerminalMode.HEX)
        val full = buffer.snapshot()
        buffer.info(TerminalEvent.CLOSED, "closed")
        buffer.receive("\u001b[2J温度".toByteArray(), TerminalMode.TEXT)
        assertEquals("01", partial.last().text)
        assertEquals("01 02 03 04 05 06 07 08", full[31].text)
        assertEquals("09 0A", full.last().text)
        assertEquals("温度", buffer.snapshot().single().text)
    }

    @Test fun `group sharing matches independent rebuilding through scroll zoom and tail updates`() {
        val buffer = TerminalBuffer()
        val rng = Random(8117)
        var fast = TerminalBlocks()
        var slow = TerminalBlocks()
        var prior = emptyList<TerminalLine>()
        repeat(2250) { k ->
            // 先让五百行逐条到达，覆盖长时间回看的最坏分组，再加入清屏和不规则批次。
            when {
                k < 1100 -> buffer.receive("value $k\n".toByteArray(), TerminalMode.TEXT)
                k % 359 == 0 -> buffer.clear()
                k % 101 == 0 -> buffer.receive(ByteArray(5488) { it.toByte() }, TerminalMode.HEX)
                k % 39 == 0 -> buffer.sent("T".repeat(128))
                k % 21 == 0 -> buffer.info(TerminalEvent.CODING_CHANGED)
                k % 5 == 0 -> buffer.receive("\u001b[1G\u001b[K输入 $k".toByteArray(), TerminalMode.TEXT)
                else -> repeat(rng.nextInt(1, 6)) {
                    val width = if (k % 91 == 0) 73 else rng.nextInt(15)
                    buffer.receive(("列".repeat(width) + " $k\n").toByteArray(), TerminalMode.TEXT)
                }
            }
            val lines = buffer.snapshot()
            val pinned = k < 501 || (k >= 1100 && k / 37 % 2 == 0)
            val anchor = if (k >= 1100 && k % 17 == 0 && lines.isNotEmpty()) lines.random(rng).id else null
            if (k > 1100 && k % 83 == 0 && prior.isNotEmpty()) {
                fast = fast.next(prior, pinned)
                slow = slow.next(prior.toList(), pinned)
            }
            fast = fast.next(lines, pinned, anchor)
            slow = slow.next(lines.toList(), pinned, anchor)
            assertEquals(slow.longest, fast.longest)
            assertEquals(slow.reversed.size, fast.reversed.size)
            for (i in fast.reversed.indices) {
                val left = fast.reversed[i]
                val right = slow.reversed[i]
                assertEquals(right.key, left.key)
                assertEquals(right.lines, left.lines)
                left.heights.fill(23)
                right.heights.fill(23)
            }
            val offset = rng.nextInt(47)
            val index = rng.nextInt(fast.reversed.size + 1)
            assertEquals(slow.position(index, offset), fast.position(index, offset))
            if (k % 91 == 0) prior = lines
        }
    }
}
