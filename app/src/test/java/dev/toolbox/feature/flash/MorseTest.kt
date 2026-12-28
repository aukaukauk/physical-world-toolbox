package dev.toolbox.feature.flash

import dev.toolbox.core.camera.LightEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MorseTest {

    /** 一轮里「亮几个单位、灭几个单位」的序列，便于对照标准。 */
    private fun durations(message: MorseMessage): List<Long> {
        val round = Morse.edges(message, 1L).take(message.marks.size * 2).toList()
        return round.zipWithNext { a, b -> b.atNanos - a.atNanos } + (message.units - round.last().atNanos)
    }

    @Test
    fun parisIsFiftyUnits() {
        // PARIS 标准：「PARIS 」一个词正好 50 个单位，这是「词/分」的定义
        assertEquals(50, Morse.compose("PARIS").units)
    }

    @Test
    fun unitFromWordsPerMinute() {
        assertEquals(240_000_000L, Morse.unitNanos(5))
        assertEquals(150_000_000L, Morse.unitNanos(8))
        assertEquals(100_000_000L, Morse.unitNanos(12))
    }

    @Test
    fun letterTimingFollowsItu() {
        // A = · −，然后 B = − · · ·
        val message = Morse.compose("AB")
        // 亮 1、灭 1、亮 3、灭 3（字间隔）、亮 3、灭 1、亮 1、灭 1、亮 1、灭 1、亮 1，最后补到词间隔 7
        assertEquals(listOf(1L, 1, 3, 3, 3, 1, 1, 1, 1, 1, 1, 7), durations(message))
        assertEquals(listOf(0, 0, 1, 1, 1, 1), message.marks.map { it.letter })
    }

    @Test
    fun wordGapIsSevenUnits() {
        // E E：亮 1，字间隔被换成词间隔 7，亮 1，结尾词间隔 7
        val message = Morse.compose("E E")
        assertEquals(listOf(1L, 7, 1, 7), durations(message))
        // 下标指向原文里的字（空格占一个位置）
        assertEquals(listOf(0, 2), message.marks.map { it.letter })
        assertEquals(3, message.letters.size)
    }

    @Test
    fun sosIsSentWithoutLetterGapsButShownAsThreeLetters() {
        for (text in listOf("SOS", "sos", " SOS ")) {
            val message = Morse.compose(text)
            // · · · − − − · · ·，元素之间都是 1 个单位
            assertEquals(listOf(1L, 1, 1, 1, 1, 1, 3, 1, 3, 1, 3, 1, 1, 1, 1, 1, 1, 7), durations(message))
            assertEquals(30, message.units)
            assertEquals(listOf("S", "O", "S"), message.letters.map { it.text })
        }
        // 不止 SOS 时逐字发：S 和 O 之间是字间隔 3
        val twice = Morse.compose("SOS SOS")
        assertEquals(7, twice.letters.size)
        assertEquals(3L, durations(twice)[5])
    }

    @Test
    fun repeatsWithoutDrift() {
        val unit = 10L
        val message = Morse.compose("SOS")
        val edges = Morse.edges(message, unit).take(18 * 1000).toList()
        // 第 1000 轮的第一个边沿正好在 999 × 一轮
        assertEquals(LightEdge(999 * message.units * unit, on = true, index = 0), edges[18 * 999])
        // 亮灭严格交替，每一对是同一个点划
        edges.forEachIndexed { i, e -> assertEquals(i % 2 == 0, e.on) }
        assertEquals((0..8).flatMap { listOf(it, it) }, edges.take(18).map { it.index })
    }

    @Test
    fun sanitizeKeepsSupportedCharacters() {
        assertEquals("HELLO WORLD", Morse.sanitize("hello   world"))
        assertEquals("A1?", Morse.sanitize("a1?中文#"))
        assertEquals("AB", Morse.sanitize(" ab"))
        assertEquals(Morse.MAX_LENGTH, Morse.sanitize("a".repeat(100)).length)
        assertTrue(Morse.encode("   ").isEmpty())
        assertTrue(Morse.edges(Morse.compose(""), 1L).none())
    }
}
