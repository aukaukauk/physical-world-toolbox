package dev.toolbox.feature.noiserng

import dev.toolbox.core.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultDotsTest {
    private val any = DrawRequest.Integer(-1_000_000, 1_000_000)

    private fun rows(request: DrawRequest, vararg values: Long): List<String>? =
        ResultDots.of(request, values.toList())?.toList()?.chunked(ResultDots.SIDE)?.map { row -> row.joinToString("") { if (it) "#" else "." } }

    @Test
    fun `every number of up to three digits fits and looks different`() {
        val shapes = (-99L..999L).map { v -> rows(any, v).also { assertNotNull("$v", it) } }
        assertEquals(shapes.size, shapes.toSet().size)
    }

    @Test
    fun `numbers sit in the middle of the grid`() {
        for (v in -99L..999L) {
            val lit = rows(any, v)!!
            val columns = (0 until ResultDots.SIDE).filter { c -> lit.any { it[c] == '#' } }
            val left = columns.first()
            val right = ResultDots.SIDE - 1 - columns.last()
            // 「7」「1」本身一边留空，最多差一两格
            assertTrue("$v: $left, $right", left - right in -2..2)
        }
    }

    @Test
    fun `two digits use the big shapes and three the small ones`() {
        assertEquals(12, rows(any, 67)!!.count { '#' in it })
        assertEquals(10, rows(any, 100)!!.count { '#' in it })
    }

    @Test
    fun `longer results are written out instead`() {
        assertNull(rows(any, 1000))
        assertNull(rows(any, -100))
        assertNull(rows(DrawRequest.Integer(1, 9, 2), 1, 2))
        assertNull(rows(DrawRequest.Hex(8), *LongArray(8)))
        assertNull(rows(DrawRequest.Password(6, PasswordCharset.DIGITS), *LongArray(6)))
    }

    @Test
    fun `both sides of the coin have a shape`() {
        assertEquals(14, rows(DrawRequest.Coin, 1)!!.count { '#' in it })
        assertEquals(14, rows(DrawRequest.Coin, 0)!!.count { '#' in it })
        assertTrue(rows(DrawRequest.Coin, 1) != rows(DrawRequest.Coin, 0))
    }

    @Test
    fun `the coin shows letters in English`() {
        val chinese = listOf(1L, 0L).map { rows(DrawRequest.Coin, it) }
        try {
            AppLanguage.english = true
            val english = listOf(1L, 0L).map { rows(DrawRequest.Coin, it) }
            assertEquals(4, (chinese + english).toSet().size)
            english.forEach { assertEquals(14, it!!.count { row -> '#' in row }) }
        } finally {
            AppLanguage.english = false
        }
    }

    @Test
    fun `written results go from one line to one item per line`() {
        assertEquals(listOf("5  −6  7", "5  −6\n7", "5\n−6\n7"), ResultLines.candidates(DrawRequest.Integer(-9, 9, 3), listOf(5, -6, 7)))
        assertEquals(listOf("00000000 00000000", "00000000\n00000000"), ResultLines.candidates(DrawRequest.Hex(8), List(8) { 0L }))
        val request = DrawRequest.Password(7, PasswordCharset.DIGITS)
        val lines = ResultLines.candidates(request, List(7) { it.toLong() })
        assertEquals(listOf(listOf(7), listOf(4, 3), listOf(3, 3, 1)), lines.map { t -> t.split("\n").map { it.length } })
        lines.forEach { assertEquals(lines[0], it.replace("\n", "")) }
    }

    @Test
    fun `the fewest readable lines win`() {
        assertEquals(1, ResultLines.pick(listOf(14, 22, 28), readable = 20))
        assertEquals(1, ResultLines.pick(listOf(11, 16, 13), readable = 20))
        assertEquals(0, ResultLines.pick(listOf(25, 28), readable = 20))
    }
}
