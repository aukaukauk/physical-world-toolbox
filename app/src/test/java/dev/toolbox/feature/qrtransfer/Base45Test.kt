package dev.toolbox.feature.qrtransfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class Base45Test {

    @Test
    fun `matches the rfc 9285 vectors`() {
        assertEquals("BB8", Base45.encode("AB".toByteArray(Charsets.US_ASCII)))
        assertEquals("%69 VD92EX0", Base45.encode("Hello!!".toByteArray(Charsets.US_ASCII)))
        assertEquals("UJCLQE7W581", Base45.encode("base-45".toByteArray(Charsets.US_ASCII)))
        assertEquals("ietf!", String(Base45.decode("QED8WEX0")!!, Charsets.US_ASCII))
    }

    @Test
    fun `random data round trips for every length up to 600`() {
        val random = Random(45)
        for (n in 0..600) {
            val bytes = random.nextBytes(n)
            val text = Base45.encode(bytes)
            assertEquals(n / 2 * 3 + n % 2 * 2, text.length)
            assertArrayEquals("length $n", bytes, Base45.decode(text))
        }
    }

    @Test
    fun `output only uses the qr alphanumeric characters`() {
        val text = Base45.encode(ByteArray(256) { it.toByte() })
        val allowed = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ \$%*+-./:"
        assertEquals("", text.filterNot { it in allowed })
    }

    @Test
    fun `rejects malformed text`() {
        assertNull(Base45.decode("a"))
        assertNull(Base45.decode("A"))
        assertNull(Base45.decode(":::"))
        assertNull(Base45.decode("::"))
        assertNull(Base45.decode("AB?"))
        assertNull(Base45.decode("中文中"))
    }

    @Test
    fun `largest legal values decode`() {
        assertArrayEquals(byteArrayOf(-1, -1), Base45.decode(Base45.encode(byteArrayOf(-1, -1))))
        assertArrayEquals(byteArrayOf(-1), Base45.decode(Base45.encode(byteArrayOf(-1))))
        assertArrayEquals(ByteArray(0), Base45.decode(""))
    }
}
