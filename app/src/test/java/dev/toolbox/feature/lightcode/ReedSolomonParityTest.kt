package dev.toolbox.feature.lightcode

import com.google.zxing.common.reedsolomon.GenericGF
import com.google.zxing.common.reedsolomon.ReedSolomonDecoder
import com.google.zxing.common.reedsolomon.ReedSolomonEncoder
import com.google.zxing.common.reedsolomon.ReedSolomonException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class ReedSolomonParityTest {
    @Test
    fun `parity symbols are the same as those from zxing`() {
        val zxing = ReedSolomonEncoder(GenericGF.AZTEC_DATA_12)
        val random = Random(5)
        for (count in listOf(2, 7, 64, DotCodeCodec.paritySymbols)) {
            val parity = ReedSolomonParity(count)
            repeat(20) { round ->
                val words = IntArray(DotCodeCodec.symbols) { i ->
                    when {
                        i >= DotCodeCodec.symbols - count -> 0
                        // 开头一长串 0、全 0 也要对
                        round == 0 || round == 1 && i < 400 -> 0
                        else -> random.nextInt(4096)
                    }
                }
                val expected = words.copyOf().also { zxing.encode(it, count) }
                parity.fill(words)
                assertArrayEquals("$count parity, round $round", expected, words)
            }
        }
    }

    @Test
    fun `corrects the same words as zxing and gives up on the same ones`() {
        val zxing = ReedSolomonDecoder(GenericGF.AZTEC_DATA_12)
        val count = DotCodeCodec.paritySymbols
        val decoder = ReedSolomonDecoder4096(count)
        val random = Random(9)
        for (errors in listOf(0, 1, 2, 60, count / 2 - 1, count / 2, count / 2 + 1, count, DotCodeCodec.symbols)) {
            repeat(5) {
                val words = IntArray(DotCodeCodec.symbols) { random.nextInt(4096) }
                ReedSolomonParity(count).fill(words)
                (words.indices).shuffled(random).take(errors).forEach { words[it] = words[it] xor random.nextInt(1, 4096) }
                val expected = words.copyOf()
                val fixed = try {
                    zxing.decode(expected, count)
                    true
                } catch (_: ReedSolomonException) {
                    false
                }
                val damaged = words.copyOf()
                assertEquals("$errors errors", fixed, decoder.decode(words))
                assertArrayEquals("$errors errors", if (fixed) expected else damaged, words)
            }
        }
    }
}
