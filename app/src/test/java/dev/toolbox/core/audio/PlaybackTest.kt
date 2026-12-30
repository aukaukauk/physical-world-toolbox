package dev.toolbox.core.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTest {
    @Test fun acceptedPrefixesAreNeverRegeneratedOrSkipped() {
        val random = Random(75)
        for (channels in 1..2) repeat(500) {
            val audio = FloatArray(channels * random.nextInt(1, 800)) { it + .5f }
            val accepted = FloatArray(audio.size)
            var sent = 0
            val result = writePcm(audio.size, channels) { offset, remaining ->
                assertEquals(sent, offset)
                assertEquals(audio.size - sent, remaining)
                val n = random.nextInt(1, remaining / channels + 1) * channels
                audio.copyInto(accepted, sent, offset, offset + n)
                sent += n
                n
            }
            assertEquals(audio.size, result)
            assertArrayEquals(audio, accepted, 0f)
        }
    }

    @Test fun zeroErrorsAndMisalignedFramesDoNotAdvanceTheClock() {
        for (n in listOf(0, -6, 1, 480)) {
            var calls = 0
            val result = writePcm(480, 2) { offset, remaining ->
                calls++
                if (calls == 1) {
                    160
                } else {
                    assertEquals(2, calls)
                    assertEquals(160, offset)
                    assertEquals(320, remaining)
                    n
                }
            }
            assertEquals(n.coerceAtMost(0), result)
            assertEquals(2, calls)
        }
    }

    @Test fun aSlowReleaseCannotOverlapTwoRestarts() {
        val gate = PlaybackGate()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val previous = thread {
            gate.play(1000) {
                started.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            repeat(2) { assertFalse(gate.play(0) { error("旧设备仍在用") }) }
        } finally {
            release.countDown()
            previous.join(5000)
        }
        assertFalse(previous.isAlive)
        assertTrue(runCatching { gate.play(0) { error("驱动退出") } }.isFailure)
        assertTrue(gate.play(0) {})
    }
}
