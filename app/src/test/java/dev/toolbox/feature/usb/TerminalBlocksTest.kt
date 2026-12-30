package dev.toolbox.feature.usb

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalBlocksTest {
    private fun line(id: Int) = TerminalLine(id.toLong(), LineKind.RX, "测量 $id")

    @Test fun `same closed rows reuse a block and editing the last line invalidates only its block`() {
        val input = List(500, ::line)
        val old = TerminalBlocks().next(input, pinned = true)
        val update = input.dropLast(1) + input.last().copy(text = "新值")
        val next = old.next(update, pinned = true)
        assertEquals("新值", next.reversed.first().lines.last().text)
        assertEquals("测量 499", old.reversed.first().lines.last().text)
        for (i in 1..old.reversed.lastIndex) assertSame(old.reversed[i], next.reversed[i])
        val shifted = next.next(update.drop(1) + line(500), pinned = true)
        assertEquals(63, shifted.reversed.size)
        assertEquals(500, shifted.reversed.sumOf { it.lines.size })
        assertEquals(1L, shifted.reversed.last().lines.first().id)
        assertSame(next.reversed[2], shifted.reversed[2])
    }

    @Test fun `width follows only received rows through tail edits and eviction`() {
        var blocks = TerminalBlocks()
        var lines = List(40, ::line)
        repeat(200) { i ->
            val next = if (i % 7 == 0) lines.last().copy(text = "进度".repeat(60)) else line(40 + i)
            lines = if (i % 7 == 0) lines.dropLast(1) + next else lines.drop(1) + next
            if (i % 11 == 0) lines = lines.dropLast(1) + next.copy(kind = LineKind.TX, text = "x".repeat(500))
            blocks = blocks.next(lines, pinned = i / 23 % 2 == 0)
            assertEquals(lines.maxOf { if (it.kind == LineKind.RX) it.columns else 0 }, blocks.longest)
            assertEquals(lines, blocks.reversed.asReversed().flatMap { it.lines })
        }
        assertEquals(0, blocks.next(emptyList(), pinned = false).longest)
    }

    @Test fun `reverse position agrees for every pixel including wrapped and blank lines`() {
        for (origin in 0..7) {
            var blocks = TerminalBlocks().next(List(31) { line(it + origin) }, pinned = true)
            for (extra in 0..5) {
                blocks = blocks.next(List(31) { line(it + origin + extra) }, pinned = false)
                assertEquals(TerminalBlocks.Position(0, 2), blocks.position(0, 2))
                var below = 0
                for ((index, group) in blocks.reversed.withIndex()) {
                    var cut = 0
                    for (i in group.lines.indices.reversed()) {
                        val height = (group.lines[i].id.toInt() % 5 + 1) * 17
                        group.heights[i] = height
                        repeat(height) { y ->
                            assertEquals(TerminalBlocks.Position(below, y, group.lines[i].id), blocks.position(index + 1, cut + y))
                        }
                        below++
                        cut += height
                    }
                }
                assertEquals(31, below)
            }
        }
    }

    @Test fun `resizing anchors the same row even if heights change in the middle of a group`() {
        val lines = List(33) { line(37 + it) }
        val old = TerminalBlocks().next(lines, pinned = true)
        old.reversed.forEach { it.heights.fill(19) }
        for ((index, group) in old.reversed.withIndex()) {
            for ((n, line) in group.lines.asReversed().withIndex()) {
                val p = old.position(index + 1, 19 * n + 7)
                assertEquals(line.id, p.anchor)
                val next = old.next(lines + this.line(70), pinned = false, anchor = p.anchor)
                val same = next.reversed.indexOfFirst { it.lines.last().id == line.id }
                assertTrue(same >= 0)
                next.reversed.forEach { it.heights.fill(51) }
                assertEquals(p.below + 1, next.position(same + 1, p.cut).below)
                assertEquals(p.cut, next.position(same + 1, p.cut).cut)
                assertEquals(next.reversed.size, next.reversed.map { it.key }.distinct().size)
                old.reversed.forEach { it.heights.fill(19) }
            }
        }
    }

    @Test fun `appending while scrolled never moves the anchored line within its lazy item`() {
        val rng = Random(28470)
        var start = 0
        var lines = List(500, ::line)
        var blocks = TerminalBlocks().next(lines, pinned = true)
        repeat(1_000) { step ->
            val before = blocks.reversed.random(rng)
            val anchor = before.lines.random(rng)
            val offset = before.lines.lastIndex - before.lines.indexOf(anchor)
            val size = rng.nextInt(1, 33)
            val next = start + lines.size
            start += size
            lines = lines.drop(size) + List(size) { line(next + it) }
            blocks = blocks.next(lines, pinned = false)
            if (anchor.id >= start) {
                val same = blocks.reversed.single { it.key == before.key }
                assertSame(anchor, same.lines[same.lines.lastIndex - offset])
            }
            assertEquals(lines, blocks.reversed.asReversed().flatMap { it.lines })
            assertEquals(blocks.reversed.size, blocks.reversed.map { it.key }.distinct().size)
            if (step % 64 == 0) {
                blocks = blocks.next(lines, pinned = true)
                assertTrue(blocks.reversed.size in 63..64)
            }
        }
        assertTrue(blocks.next(emptyList(), pinned = false).reversed.isEmpty())
    }
}
