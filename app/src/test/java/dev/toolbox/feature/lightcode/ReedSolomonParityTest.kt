package dev.toolbox.feature.lightcode

import com.google.zxing.common.reedsolomon.GenericGF
import com.google.zxing.common.reedsolomon.ReedSolomonEncoder
import org.junit.Assert.assertArrayEquals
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
}
