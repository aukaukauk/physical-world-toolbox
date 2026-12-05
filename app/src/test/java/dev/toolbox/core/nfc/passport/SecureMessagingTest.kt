package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SecureMessagingTest {
    private val ksEnc = "979EC13B1CBFE9DCD01AB0FED307EAE5".hexToByteArray()
    private val ksMac = "F1CB1F1FB5ADF208806B89DC579DC1F8".hexToByteArray()
    private val ssc = "887022120C06C226".hexToByteArray()

    /** 按顺序回放；应答写「断开」时抛 IOException。 */
    private fun channel(vararg exchanges: Pair<String, String>): SecureChannel {
        val remaining = exchanges.iterator()
        val transport = ApduTransport { actual ->
            val (command, response) = remaining.next()
            assertArrayEquals(command.hexToByteArray(), actual)
            if (response == "断开") throw IOException()
            response.hexToByteArray()
        }
        return SecureChannel(transport, ksEnc, ksMac, ssc)
    }

    @Test fun `select and two reads follow the ICAO worked example`() {
        val c = channel(
            SELECT to "990290008E08FA855A5D4C50A8ED9000",
            READ_4 to "8709019FF0EC34F9922651990290008E08AD55CC17140B2DED9000",
            READ_18 to "871901FB9235F4E4037F2327DCC8964F1F9B8C30F42C8E2FFF224A990290008E08C8B2787EAEA07D749000",
        )
        assertEquals(0x9000, c.select(0x011E))
        val head = c.readBinary(0, 4)
        assertEquals(0x9000, head.sw)
        assertArrayEquals("60145F01".hexToByteArray(), head.data)
        val rest = c.readBinary(4, 18)
        assertArrayEquals("04303130365F36063034303030305C026175".hexToByteArray(), rest.data)
    }

    @Test fun `a changed response MAC is an SM error`() {
        val c = channel(SELECT to "990290008E08FA855A5D4C50A8EC9000")
        assertSmError(null) { c.select(0x011E) }
    }

    @Test fun `a bare status word is an SM error that keeps the status word`() {
        val c = channel(SELECT to "6988")
        assertSmError(0x6988) { c.select(0x011E) }
    }

    @Test fun `a broken link is reported as lost`() {
        val c = channel(SELECT to "断开")
        try {
            c.select(0x011E)
            fail("应当断开")
        } catch (_: ApduLostException) {
        }
    }

    private fun assertSmError(sw: Int?, block: () -> Unit) {
        try {
            block()
            fail("应当是安全报文错误")
        } catch (e: PassportException) {
            assertEquals(PassportFailure.SM_ERROR, e.reason)
            if (sw == null) assertNull(e.sw) else assertEquals(sw, e.sw)
        }
    }

    private companion object {
        const val SELECT = "0CA4020C158709016375432908C044F68E08BF8B92D635FF24F800"
        const val READ_4 = "0CB000000D9701048E08ED6705417E96BA5500"
        const val READ_18 = "0CB000040D9701128E082EA28A70F3C7B53500"
    }
}
