package dev.toolbox.core.nfc.apdu

import dev.toolbox.core.hex4
import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ApduTest {
    /** 按顺序回放：每条期望的命令配一条应答；应答写「断开」时抛 IOException。 */
    private fun replay(vararg exchanges: Pair<String, String>): Pair<ApduTransport, () -> Unit> {
        val remaining = exchanges.iterator()
        val transport = ApduTransport { actual ->
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：${actual.toHexString()}")
            val (command, response) = remaining.next()
            assertArrayEquals(command.hexToByteArray(), actual)
            if (response == "断开") throw IOException()
            response.hexToByteArray()
        }
        return transport to { assertTrue("还有没发出的命令", !remaining.hasNext()) }
    }

    @Test fun `plain reply splits data and status word`() {
        val (t, done) = replay("80CA9F3600" to "9F360200259000")
        val reply = t.send("80CA9F3600".hexToByteArray())
        done()
        assertArrayEquals("9F36020025".hexToByteArray(), reply.data)
        assertEquals(0x9000, reply.sw)
        assertTrue(reply.ok)
    }

    @Test fun `61xx fetches the rest with GET RESPONSE and joins it`() {
        val (t, done) = replay(
            "00A404000E325041592E5359532E444446303100" to "6F106110",
            "00C0000010" to "840E325041592E5359532E44444630319000",
        )
        val reply = t.send("00A404000E325041592E5359532E444446303100".hexToByteArray())
        done()
        assertArrayEquals("6F10840E325041592E5359532E4444463031".hexToByteArray(), reply.data)
        assertEquals(0x9000, reply.sw)
    }

    @Test fun `6Cxx resends with the length the card asked for`() {
        val (t, done) = replay(
            "00B2010C00" to "6C15",
            "00B2010C15" to "70135A0862000000000012349000",
        )
        val reply = t.send("00B2010C00".hexToByteArray())
        done()
        assertEquals(0x9000, reply.sw)
        assertEquals(0x70, reply.data[0].toInt() and 0xFF)
    }

    @Test fun `error status words come back as they are`() {
        val (t, done) = replay("80CA9F7900" to "6A88")
        val reply = t.send("80CA9F7900".hexToByteArray())
        done()
        assertEquals(0, reply.data.size)
        assertEquals(0x6A88, reply.sw)
        assertEquals("6A88", hex4(reply.sw))
    }

    @Test fun `transport failure becomes ApduLostException`() {
        val (t, _) = replay("00B2010C00" to "断开")
        try {
            t.send("00B2010C00".hexToByteArray())
            fail("应当抛 ApduLostException")
        } catch (e: ApduLostException) {
            assertTrue(e.cause is IOException)
        }
    }

    @Test fun `a reply shorter than two bytes counts as lost`() {
        val (t, _) = replay("00B2010C00" to "90")
        try {
            t.send("00B2010C00".hexToByteArray())
            fail("应当抛 ApduLostException")
        } catch (_: ApduLostException) {
        }
    }

    @Test fun `cancellation is not wrapped`() {
        val t = ApduTransport { throw CancellationException("stop") }
        try {
            t.send("00".hexToByteArray())
            fail("应当原样抛出取消")
        } catch (_: CancellationException) {
        }
    }

    @Test fun `endless continuation gives up after eight rounds`() {
        var calls = 0
        val t = ApduTransport {
            calls++
            "6101".hexToByteArray()
        }
        try {
            t.send("00B2010C00".hexToByteArray())
            fail("应当抛 ApduLostException")
        } catch (_: ApduLostException) {
        }
        assertEquals(8, calls)
    }
}
