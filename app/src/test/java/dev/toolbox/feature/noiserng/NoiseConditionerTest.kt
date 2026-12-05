package dev.toolbox.feature.noiserng

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class NoiseConditionerTest {

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.US_ASCII))

    @Test
    fun `sha256 standard vectors`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(sha256("")))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(sha256("abc")))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(sha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq")),
        )
    }

    @Test
    fun `output and display blocks are derived separately`() {
        val d = sha256("abc")
        assertEquals("6dc15cfb2f43a158f173e0072825edb0edb589a10c686971b1089bb0a226e795", hex(NoiseBlocks.derive(NoiseBlocks.OUT, d, 0)))
        assertEquals("20c1d4f8c8a9ccad7bf484501ff0fed35ba197f2666d03f66e8c790c4a8a37ed", hex(NoiseBlocks.derive(NoiseBlocks.OUT, d, 1)))
        assertEquals("5a8805430c10614e272375a9f766c8c30c2501d9626bacd822a136dc50230f2b", hex(NoiseBlocks.derive(NoiseBlocks.VIS, d, 0)))
        assertEquals("ec21e208fa0c3e4af7531e797150e3d4cee8ed0049194d37872d6ef5048669d8", hex(NoiseBlocks.derive(NoiseBlocks.VIS, d, 1)))
    }

    @Test
    fun `pool hashes one byte per symbol tagged with its lane`() {
        val pool = EntropyPool()
        repeat(4) { for (symbol in 0..3) pool.absorb((NoiseSource.MIC.firstLaneTag shl 4) or symbol, 0, NoiseSource.MIC) }
        assertEquals("666fc7cb940d326b19857c4940c2cbfb77fc826a846b4cd4414f0e8606b3e736", hex(pool.finish()))
    }

    /** 送 [count] 个符号、每个计入 [credit]，返回出块时是第几个符号（从 1 数）。 */
    private fun feed(pool: EntropyPool, count: Int, credit: Int, source: NoiseSource = NoiseSource.MIC): List<Int> {
        val at = mutableListOf<Int>()
        for (i in 1..count) {
            pool.absorb(0x10, credit, source)
            if (pool.ready) {
                at += i
                pool.finish()
            }
        }
        return at
    }

    @Test
    fun `a block every 512 bits of credit`() {
        assertEquals(8, feed(EntropyPool(), 4096, 1000).size)
        assertEquals(listOf(1024), feed(EntropyPool(), 1024, 500))
        val pool = EntropyPool()
        assertEquals(emptyList<Int>(), feed(pool, 1024, 400))
        assertEquals(409_600L, pool.creditMilli)
        // 再来 256 个：正好在全部第 1280 个符号出第一块
        assertEquals(listOf(256), feed(pool, 256, 400))
        assertEquals(0L, pool.creditMilli)
    }

    @Test
    fun `revoking drops the credit but not the bytes`() {
        val pool = EntropyPool()
        feed(pool, 700, 500, NoiseSource.ACCELEROMETER)
        feed(pool, 10, 1000, NoiseSource.MIC)
        assertEquals(350_000L, pool.pendingOf(NoiseSource.ACCELEROMETER))
        assertEquals(350_000L, pool.revoke(NoiseSource.ACCELEROMETER))
        assertEquals(0L, pool.pendingOf(NoiseSource.ACCELEROMETER))
        assertEquals(10_000L, pool.pendingOf(NoiseSource.MIC))
        assertEquals(10_000L, pool.creditMilli)
        assertFalse(pool.ready)
        assertNotEquals(hex(EntropyPool().finish()), hex(pool.finish()))
        assertEquals(0L, pool.pendingOf(NoiseSource.MIC))
    }

    private fun block(first: Int = 0xB0, fill: Int = 0x5A) = ByteArray(NoiseParams.BLOCK_BYTES) { if (it == 0) first.toByte() else fill.toByte() }

    @Test
    fun `buffer hands out bits high first and clears them`() {
        val buffer = BitBuffer()
        val b = block()
        assertTrue(buffer.offer(b))
        assertTrue(b.all { it.toInt() == 0 })
        assertEquals(256, buffer.availableBits)
        assertEquals(0L, buffer.take(0))
        assertEquals(5L, buffer.take(3))
        // 取了 3 位：这个字节剩下的 5 位还在，取过的已清零
        assertEquals(0x10, buffer.rawCopy()[0].toInt() and 0xFF)
        assertEquals(16L, buffer.take(5))
        assertEquals(0, buffer.rawCopy()[0].toInt())
        assertEquals(248, buffer.availableBits)
        assertEquals(0x5A5A5A5AL, buffer.take(32))
        // 不够时什么也不取
        while (buffer.availableBits >= 63) buffer.take(63)
        val left = buffer.availableBits
        assertNull(buffer.take(left + 1))
        assertEquals(left, buffer.availableBits)
    }

    @Test
    fun `buffer keeps at most 64 blocks`() {
        val buffer = BitBuffer()
        repeat(64) { assertTrue(buffer.offer(block())) }
        assertTrue(buffer.full)
        val extra = block(first = 0xFF)
        assertFalse(buffer.offer(extra))
        assertTrue(extra.all { it.toInt() == 0 })
        assertEquals(16_384, buffer.availableBits)
        assertEquals(0xB0L, buffer.take(8))
        buffer.wipe()
        assertEquals(0, buffer.availableBits)
        assertArrayEquals(ByteArray(NoiseParams.BUFFER_BYTES), buffer.rawCopy())
        assertNull(buffer.take(1))
    }

    @Test
    fun `buffer wraps around`() {
        val buffer = BitBuffer(capacityBytes = 64)
        assertTrue(buffer.offer(block(first = 0x01)))
        assertTrue(buffer.offer(block(first = 0x02)))
        assertFalse(buffer.offer(block()))
        repeat(32) { buffer.take(8) }
        assertTrue(buffer.offer(block(first = 0x03)))
        assertEquals(0x02L, buffer.take(8))
        repeat(31) { buffer.take(8) }
        assertEquals(0x03L, buffer.take(8))
    }
}
