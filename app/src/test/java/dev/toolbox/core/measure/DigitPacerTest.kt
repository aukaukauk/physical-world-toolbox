package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 数字多久换一次。 */
class DigitPacerTest {
    /** 每 16 毫秒来一个读数，返回各次换数字的时刻和写的字。 */
    private fun play(pace: DigitPace, millis: Int, text: (Int) -> String?): List<Pair<Int, String?>> {
        val pacer = DigitPacer(pace)
        val changes = mutableListOf<Pair<Int, String?>>()
        for (t in 0..millis step 16) {
            val was = pacer.shown
            pacer.offer(text(t), t.toLong())
            if (pacer.shown != was) changes += t to pacer.shown
        }
        return changes
    }

    private fun gaps(changes: List<Pair<Int, String?>>) = changes.zipWithNext { a, b -> b.first - a.first }
    private fun tenth(v: Double) = String.format(Locale.ROOT, "%.1f°", v)

    @Test
    fun `slow drift changes four times a second, a quick turn ten times`() {
        val slow = gaps(play(DigitPace.MAIN, 3000) { tenth(it / 1000.0) })
        assertTrue("$slow", slow.isNotEmpty() && slow.all { it in 250..272 })
        val quick = gaps(play(DigitPace.MAIN, 3000) { tenth(it / 20.0) })
        assertTrue("$quick", quick.all { it in 100..116 })
    }

    @Test
    fun `small readings never go faster than four times a second`() {
        val gaps = gaps(play(DigitPace.CALM, 3000) { tenth(it / 5.0) })
        assertTrue("$gaps", gaps.all { it in 250..272 })
    }

    @Test
    fun `noise around a sound level stays slow, a clap comes through`() {
        val noise = gaps(play(DigitPace.NOISY, 3000) { String.format(Locale.ROOT, "%.1f", 46.0 + (it / 16 % 7) * 0.3) })
        assertTrue("$noise", noise.all { it >= 250 })
        val pacer = DigitPacer(DigitPace.NOISY)
        pacer.offer("46.0", 0)
        assertEquals(0L, pacer.offer("78.4", 120))
        assertEquals("78.4", pacer.shown)
    }

    @Test
    fun `a change after a quiet while shows at once`() {
        val pacer = DigitPacer(DigitPace.MAIN)
        pacer.offer("12.3", 0)
        assertEquals(0L, pacer.offer("12.4", 260))
        assertEquals("12.4", pacer.shown)
    }

    @Test
    fun `the last digit does not flicker between two values`() {
        val changes = play(DigitPace.MAIN, 3000) { if (it / 48 % 2 == 0) "0.3" else "0.4" }
        assertTrue("$changes", gaps(changes.drop(1)).all { it >= 750 })
    }

    @Test
    fun `the value it stops at is the one shown`() {
        for (pace in DigitPace.entries) {
            val pacer = DigitPacer(pace)
            pacer.offer("1", 0)
            pacer.offer("2", 300)
            var now = 310L
            var wait = pacer.offer("1", now)
            while (wait > 0) {
                now += wait
                wait = pacer.offer("1", now)
            }
            assertEquals("1", pacer.shown)
            assertTrue(now <= 300 + DigitPacer.HOLD_MILLIS)
        }
    }

    @Test
    fun `words around the number count as a quick change`() {
        val pacer = DigitPacer(DigitPace.MAIN)
        pacer.offer("A4", 0)
        assertEquals(0L, pacer.offer("B4", 100))
        assertEquals(0L, pacer.offer("9990", 200))
        assertEquals(0L, pacer.offer("10.0k", 300))
        assertEquals("10.0k", pacer.shown)
    }

    @Test
    fun `crossing zero is a small step, not a jump`() {
        val pacer = DigitPacer(DigitPace.MAIN)
        pacer.offer("0.1°", 0)
        assertEquals(150L, pacer.offer("−0.1°", 100))
    }

    @Test
    fun `losing the reading starts over`() {
        val pacer = DigitPacer(DigitPace.MAIN)
        pacer.offer("5", 0)
        assertEquals(0L, pacer.offer(null, 10))
        assertEquals(null, pacer.shown)
        assertEquals(0L, pacer.offer("6", 20))
        assertEquals("6", pacer.shown)
    }

    @Test
    fun `a stopwatch runs freely`() {
        val changes = play(DigitPace.DIRECT, 160) { String.format(Locale.ROOT, "%.3f", it / 1000.0) }
        assertEquals(11, changes.size)
    }
}
