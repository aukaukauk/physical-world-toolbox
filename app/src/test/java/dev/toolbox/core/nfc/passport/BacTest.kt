package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.transit.ApduTransport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BacTest {
    /** 按顺序回放：每条期望的命令配一条应答。 */
    private fun replay(vararg exchanges: Pair<String, String>): Pair<ApduTransport, () -> Unit> {
        val remaining = exchanges.iterator()
        val transport = ApduTransport { actual ->
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：${actual.toHexString()}")
            val (command, response) = remaining.next()
            assertArrayEquals(command.hexToByteArray(), actual)
            response.hexToByteArray()
        }
        return transport to { assertTrue("还有没发出的命令", !remaining.hasNext()) }
    }

    private fun authenticate(cardReply: String): BacSession {
        val (t, done) = replay(
            "0084000008" to "4608F919887022129000",
            "0082000028" + E_IFD + M_IFD + "28" to cardReply,
        )
        return Bac.authenticate(t, KEY, RANDOM).also { done() }
    }

    @Test fun `mutual authentication yields the ICAO session keys`() {
        val session = authenticate(CARD_REPLY + "9000")
        assertArrayEquals("979EC13B1CBFE9DCD01AB0FED307EAE5".hexToByteArray(), session.ksEnc)
        assertArrayEquals("F1CB1F1FB5ADF208806B89DC579DC1F8".hexToByteArray(), session.ksMac)
        assertArrayEquals("887022120C06C226".hexToByteArray(), session.ssc)
    }

    @Test fun `a changed byte in the card reply is rejected`() {
        val tampered = CARD_REPLY.substring(0, 10) + "00" + CARD_REPLY.substring(12)
        assertRejected { authenticate(tampered + "9000") }
    }

    @Test fun `a refused external authenticate is rejected with its status word`() {
        val e = assertRejected { authenticate("6300") }
        assertEquals(0x6300, e.sw)
    }

    @Test fun `a chip that gives no challenge is rejected`() {
        val (t, _) = replay("0084000008" to "6985")
        val e = assertRejected { Bac.authenticate(t, KEY, RANDOM) }
        assertEquals(0x6985, e.sw)
    }

    private fun assertRejected(block: () -> Unit): PassportException {
        try {
            block()
        } catch (e: PassportException) {
            assertEquals(PassportFailure.BAC_REJECTED, e.reason)
            return e
        }
        fail("应当被拒")
        throw AssertionError()
    }

    companion object {
        const val KEY = "L898902C<369080619406236"
        val RANDOM = ("781723860C06C226" + "0B795240CB7049B01C19B33E32804F0B").hexToByteArray()
        const val E_IFD = "72C29C2371CC9BDB65B779B8E8D37B29ECC154AA56A8799FAE2F498F76ED92F2"
        const val M_IFD = "5F1448EEA8AD90A7"
        const val CARD_REPLY = "46B9342A41396CD7386BF5803104D7CEDC122B9132139BAF2EEDC94EE178534F2F2D235D074D7449"
    }
}
