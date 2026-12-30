package dev.toolbox.feature.hearing

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class HearingBranchTest {
    @Test
    fun `a saved question can branch without sharing later responses`() {
        val rng = Random(1443)
        repeat(150) {
            var path = HearingSearch()
            val copies = mutableListOf<HearingSearch>()
            val replies = mutableListOf<HearingReply>()
            while (!path.finished) {
                copies.add(path)
                val decision = HearingReply.entries.random(rng)
                replies.add(decision)
                path = path.answer(decision)
            }
            copies.add(path)
            // 强制从整份历史重算；打乱调用次序以后，每个前缀也应走向同一题。
            for (i in replies.indices.shuffled(rng)) {
                val saved = copies[i]
                val expected = copies[i + 1]
                assertEquals(expected, saved.copy().answer(replies[i]))
                assertEquals(expected, saved.answer(replies[i]))
                val alternative = HearingReply.entries[(replies[i].ordinal + 1) % 3]
                assertEquals(saved.copy().answer(alternative), saved.answer(alternative))
                assertEquals(expected, saved.answer(replies[i]))
            }
        }
    }

    @Test
    fun `an independent estimate survives later questions on the same thread`() {
        val answers = List(18) { i -> HearingAnswer(8222 + i * 617, HearingReply.entries[i % 3]) }
        val first = HearingEstimate.of(answers)
        val quantiles = (0..100).map { first.quantile(it / 100.0) }
        var next = HearingSearch()
        while (!next.finished) next = next.answer(HearingReply.CORRECT)
        HearingEstimate.of(emptyList())
        assertEquals(quantiles, (0..100).map { first.quantile(it / 100.0) })
    }
}
