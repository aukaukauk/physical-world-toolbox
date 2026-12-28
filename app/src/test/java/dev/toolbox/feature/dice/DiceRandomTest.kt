package dev.toolbox.feature.dice

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.feature.noiserng.NoiseSource
import dev.toolbox.feature.noiserng.SensorInput
import java.io.File
import java.math.BigInteger
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceRandomTest {
    @Test
    fun `one key gives remainders and hands the quotient on`() {
        // 3 + 6 × (1 + 20 × 99)：依次是 d6 的 3、d20 的 1、d100 的 99
        val key = DiceKey(BigInteger.valueOf(3L + 6 * (1 + 20 * 99)))
        assertEquals(listOf(3, 1, 99), listOf(6, 20, 100).map(key::next))
    }

    @Test
    fun `every byte string is a different key`() {
        assertEquals(BigInteger.valueOf(0x01FF00), DiceKey.of(listOf(1L, 255L, 0L)))
        assertEquals(BigInteger.ONE.shiftLeft(256) - BigInteger.ONE, DiceKey.of(List(32) { 255L }))
    }

    @Test
    fun `every face comes up equally often on every die of a throw`() {
        val random = Random(5)
        val counts = Array(12) { IntArray(20) }
        repeat(20_000) {
            val key = DiceKey(BigInteger(256, random))
            for (die in counts) die[key.next(20)]++
        }
        // 每面期望 1000，标准差约 31
        assertTrue(counts.all { die -> die.all { it in 850..1150 } })
    }

    @Test
    fun `a key is made only when a throw asks for one`() = runBlocking {
        val now = AtomicLong(1)
        // 每条读数算过了 1 毫秒，跑得比真的快
        fun noise(seed: Long) = SensorInput(
            flow {
                val r = Random(seed)
                while (true) {
                    val t = now.addAndGet(1_000_000)
                    emit(SensorReading(FloatArray(3) { r.nextInt(64) / 64f }, t, SensorAccuracy.HIGH, null))
                    if (t / 1_000_000 % 50 < 2) delay(1)
                }
            },
            1 / 64f,
        )
        val seeds = AtomicInteger()
        val system = Random(3)
        val dice = DiceRandom(
            sensors = mapOf(NoiseSource.ACCELEROMETER to noise(1), NoiseSource.GYROSCOPE to noise(2)),
            seed = { seeds.incrementAndGet(); File("src/main/res/raw/noiserng_seed.bin").readBytes() },
            secureBytes = system::nextBytes,
            clock = now::get,
        )
        val made = Channel<BigInteger>(Channel.UNLIMITED)
        val job = launch { dice.keys.collect(made::send) }
        assertNull(withTimeoutOrNull(300) { made.receive() })
        dice.draw()
        val first = withTimeout(20_000) { made.receive() }
        assertNull(withTimeoutOrNull(300) { made.receive() })
        dice.draw()
        assertNotEquals(first, withTimeout(20_000) { made.receive() })
        assertEquals(1, seeds.get())
        job.cancel()
    }

    @Test
    fun `without sensors a throw still gets its numbers`() = runBlocking {
        val start = System.nanoTime()
        val dice = DiceRandom(
            sensors = emptyMap(),
            seed = { File("src/main/res/raw/noiserng_seed.bin").readBytes() },
            secureBytes = Random(3)::nextBytes,
            clock = { System.nanoTime() - start },
        )
        val made = Channel<BigInteger>(Channel.UNLIMITED)
        val job = launch { dice.keys.collect(made::send) }
        dice.draw()
        assertTrue(withTimeout(6_000) { made.receive() }.bitLength() > 200)
        job.cancel()
    }
}
