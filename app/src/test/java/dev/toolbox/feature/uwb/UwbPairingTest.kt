package dev.toolbox.feature.uwb

import dev.toolbox.feature.uwb.UwbPairing.InputError
import dev.toolbox.feature.uwb.UwbPairing.PairingCode
import dev.toolbox.feature.uwb.UwbPairing.Parsed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class UwbPairingTest {

    private fun ok(p: Parsed<ByteArray>): ByteArray = (p as Parsed.Ok).value
    private fun error(p: Parsed<*>): InputError = (p as Parsed.Invalid).error

    @Test
    fun `address parses with separators and lower case`() {
        assertArrayEquals(byteArrayOf(0xA1.toByte(), 0xB2.toByte()), ok(UwbPairing.parseAddress("a1:b2")))
        assertArrayEquals(byteArrayOf(0xA1.toByte(), 0xB2.toByte()), ok(UwbPairing.parseAddress(" A1-B2 ")))
        assertEquals(8, ok(UwbPairing.parseAddress("0011 2233 4455 6677")).size)
    }

    @Test
    fun `address errors`() {
        assertEquals(InputError.EMPTY, error(UwbPairing.parseAddress("  ")))
        assertEquals(InputError.BAD_CHARACTERS, error(UwbPairing.parseAddress("A1G2")))
        assertEquals(InputError.BAD_LENGTH, error(UwbPairing.parseAddress("A1B")))
        assertEquals(InputError.BAD_LENGTH, error(UwbPairing.parseAddress("A1B2C3")))
        val local = byteArrayOf(0xA1.toByte(), 0xB2.toByte())
        assertEquals(InputError.SAME_AS_LOCAL, error(UwbPairing.parseAddress("a1b2", local)))
    }

    @Test
    fun `pairing code round trip`() {
        val code = PairingCode("A1B2", channel = 9, preamble = 10, sessionCode = 482)
        val text = UwbPairing.formatPairingCode(code)
        assertEquals("A1B2 0910 0482", text)
        assertEquals(Parsed.Ok(code), UwbPairing.parsePairingCode(text))
        assertEquals(Parsed.Ok(code), UwbPairing.parsePairingCode("a1b2-09-10-0482"))
        assertArrayEquals(byteArrayOf(0xA1.toByte(), 0xB2.toByte()), code.address)
    }

    @Test
    fun `pairing code with extended address`() {
        val code = PairingCode("0011223344556677", channel = 5, preamble = 25, sessionCode = 9999)
        val text = UwbPairing.formatPairingCode(code)
        assertEquals("0011 2233 4455 6677 0525 9999", text)
        assertEquals(Parsed.Ok(code), UwbPairing.parsePairingCode(text))
    }

    @Test
    fun `pairing code errors`() {
        assertEquals(InputError.EMPTY, error(UwbPairing.parsePairingCode("")))
        assertEquals(InputError.BAD_LENGTH, error(UwbPairing.parsePairingCode("A1B2 0910 48")))
        assertEquals(InputError.BAD_LENGTH, error(UwbPairing.parsePairingCode("0910 4821")))
        assertEquals(InputError.BAD_CHARACTERS, error(UwbPairing.parsePairingCode("A1B2 09A0 4821")))
        assertEquals(InputError.BAD_CHARACTERS, error(UwbPairing.parsePairingCode("A1B2 0910 48Z1")))
        assertEquals(InputError.BAD_CHANNEL, error(UwbPairing.parsePairingCode("A1B2 0710 4821")))
        assertEquals(InputError.BAD_PREAMBLE, error(UwbPairing.parsePairingCode("A1B2 0913 4821")))
        assertEquals(InputError.BAD_PREAMBLE, error(UwbPairing.parsePairingCode("A1B2 0933 4821")))
        val local = byteArrayOf(0xA1.toByte(), 0xB2.toByte())
        assertEquals(InputError.SAME_AS_LOCAL, error(UwbPairing.parsePairingCode("A1B2 0910 4821", local)))
    }

    @Test
    fun `channels and preambles`() {
        assertTrue(5 in UwbPairing.VALID_CHANNELS)
        assertTrue(9 in UwbPairing.VALID_CHANNELS)
        assertFalse(7 in UwbPairing.VALID_CHANNELS)
        assertTrue(UwbPairing.isValidPreamble(9))
        assertTrue(UwbPairing.isValidPreamble(12))
        assertTrue(UwbPairing.isValidPreamble(25))
        assertTrue(UwbPairing.isValidPreamble(32))
        assertFalse(UwbPairing.isValidPreamble(13))
        assertFalse(UwbPairing.isValidPreamble(24))
    }

    @Test
    fun `session derivation is deterministic and differs between codes`() {
        assertEquals(UwbPairing.sessionId(4821), UwbPairing.sessionId(4821))
        assertArrayEquals(UwbPairing.sessionKeyInfo(4821), UwbPairing.sessionKeyInfo(4821))
        assertNotEquals(UwbPairing.sessionId(4821), UwbPairing.sessionId(4822))
        assertFalse(UwbPairing.sessionKeyInfo(4821).contentEquals(UwbPairing.sessionKeyInfo(4822)))
        for (code in listOf(0, 1, 4821, 9999)) {
            assertTrue(UwbPairing.sessionId(code) > 0)
            val key = UwbPairing.sessionKeyInfo(code)
            assertEquals(8, key.size)
            assertEquals(0x08.toByte(), key[0])
            assertEquals(0x07.toByte(), key[1])
        }
    }

    @Test
    fun `session ids are spread over all codes`() {
        val ids = (0 until UwbPairing.SESSION_CODE_LIMIT).map(UwbPairing::sessionId).toSet()
        assertEquals(UwbPairing.SESSION_CODE_LIMIT, ids.size)
    }

    @Test
    fun `random session codes stay in range`() {
        val random = Random(7)
        repeat(1000) { assertTrue(UwbPairing.randomSessionCode(random) in 0 until UwbPairing.SESSION_CODE_LIMIT) }
        assertEquals("0042", UwbPairing.formatSessionCode(42))
    }

    @Test
    fun `input filter keeps hex and separators`() {
        assertEquals("A1B2 0910", UwbPairing.filterInput("a1b2 0910"))
        assertEquals("A1B2", UwbPairing.filterInput("a1，b2！"))
        assertEquals(UwbPairing.MAX_INPUT_CHARS, UwbPairing.filterInput("F".repeat(100)).length)
    }

    @Test
    fun `hex and grouping`() {
        assertEquals("00FF7F", UwbPairing.hex(byteArrayOf(0, -1, 0x7F)))
        assertEquals("0011 2233", UwbPairing.group("00112233"))
        assertEquals("A1B2", UwbPairing.group("A1B2"))
    }
}
