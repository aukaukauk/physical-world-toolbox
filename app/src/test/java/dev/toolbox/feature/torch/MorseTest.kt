package dev.toolbox.feature.torch

import dev.toolbox.core.camera.LightEdge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MorseTest {

    /** 把边沿换回「亮几个单位、灭几个单位」的序列，便于对照标准。 */
    private fun durations(edges: List<LightEdge>, unit: Long, totalUnits: Long? = null): List<Long> {
        val out = mutableListOf<Long>()
        for (i in 0 until edges.size - 1) out += (edges[i + 1].atNanos - edges[i].atNanos) / unit
        if (totalUnits != null) out += totalUnits - edges.last().atNanos / unit
        return out
    }

    @Test
    fun parisIsFiftyUnits() {
        // PARIS 标准：「PARIS 」一个词正好 50 个单位，这是「词/分」的定义
        assertEquals(50, Morse.lengthUnits(Morse.encode("PARIS")))
    }

    @Test
    fun unitFromWordsPerMinute() {
        assertEquals(240_000_000L, Morse.unitNanos(5))
        assertEquals(150_000_000L, Morse.unitNanos(8))
        assertEquals(100_000_000L, Morse.unitNanos(12))
    }

    @Test
    fun letterTimingFollowsItu() {
        val unit = 1_000L
        // A = · −，然后 B = − · · ·
        val edges = Morse.edges(Morse.encode("AB"), unit, repeat = false).toList()
        // 亮 1、灭 1、亮 3、灭 3（字间隔）、亮 3、灭 1、亮 1、灭 1、亮 1、灭 1、亮 1，最后补到词间隔 7
        val total = Morse.lengthUnits(Morse.encode("AB")).toLong()
        assertEquals(listOf(1L, 1, 3, 3, 3, 1, 1, 1, 1, 1, 1, 7), durations(edges, unit, total))
        assertTrue(edges.first().on)
        assertEquals(0, edges.first().index)
        assertEquals(1, edges.last().index)
    }

    @Test
    fun wordGapIsSevenUnits() {
        val unit = 1L
        // E E：亮 1，字间隔被换成词间隔 7，亮 1，结尾词间隔 7
        val edges = Morse.edges(Morse.encode("E E"), unit, repeat = false).toList()
        assertEquals(listOf(1L, 7, 1, 7), durations(edges, unit, Morse.lengthUnits(Morse.encode("E E")).toLong()))
        // 下标指向原文里的字（空格占一个位置）
        assertEquals(listOf(0, 0, 2, 2), edges.map { it.index })
    }

    @Test
    fun sosIsOneProsignWithoutLetterGaps() {
        val edges = Morse.edges(Morse.SOS, 1L, repeat = false).toList()
        val d = durations(edges, 1L, Morse.lengthUnits(Morse.SOS).toLong())
        // · · · − − − · · ·，元素之间都是 1 个单位
        assertEquals(listOf(1L, 1, 1, 1, 1, 1, 3, 1, 3, 1, 3, 1, 1, 1, 1, 1, 1, 7), d)
        assertEquals(30, Morse.lengthUnits(Morse.SOS))
    }

    @Test
    fun repeatingContinuesWithWordGapAndNoDrift() {
        val unit = 10L
        val round = Morse.lengthUnits(Morse.SOS) * unit
        val edges = Morse.edges(Morse.SOS, unit, repeat = true).take(18 * 1000).toList()
        // 第 1000 轮的第一个边沿正好在 999 × 一轮
        assertEquals(999 * round, edges[18 * 999].atNanos)
        assertTrue(edges[18 * 999].on)
        // 亮灭严格交替
        edges.forEachIndexed { i, e -> assertEquals(i % 2 == 0, e.on) }
    }

    @Test
    fun sanitizeKeepsSupportedCharacters() {
        assertEquals("HELLO WORLD", Morse.sanitize("hello   world"))
        assertEquals("A1?", Morse.sanitize("a1?中文#"))
        assertEquals("AB", Morse.sanitize(" ab"))
        assertEquals(Morse.MAX_LENGTH, Morse.sanitize("a".repeat(100)).length)
        assertTrue(Morse.encode("   ").isEmpty())
        assertTrue(Morse.edges(Morse.encode(""), 1L, repeat = true).none())
    }

    @Test
    fun messageSendsSosAsProsign() {
        assertEquals(Morse.SOS, Morse.message("sos"))
        assertEquals(Morse.SOS, Morse.message(" SOS "))
        // 不止 SOS 时逐字发：S、O、S、空格、S、O、S
        assertEquals(7, Morse.message("SOS SOS").size)
        assertEquals(Morse.encode("OK"), Morse.message("OK"))
    }

    @Test
    fun displayUsesDotsAndMinus() {
        assertEquals("· −", Morse.display(".-"))
    }

    @Test
    fun uiStateSymbolsFollowMode() {
        assertEquals(Morse.SOS, TorchUiState(mode = TorchMode.MORSE, morseText = "SOS").symbols)
        assertEquals(2, TorchUiState(mode = TorchMode.MORSE, morseText = "OK").symbols.size)
        assertTrue(TorchUiState(mode = TorchMode.MORSE, morseText = "").let { !it.canStart })
        assertTrue(TorchUiState(mode = TorchMode.STEADY).canStart)
        assertEquals(false, TorchUiState(hasFlash = false).canStart)
        assertEquals("K", TorchUiState(mode = TorchMode.MORSE, morseText = "OK", sendingIndex = 1).sending?.text)
    }
}
