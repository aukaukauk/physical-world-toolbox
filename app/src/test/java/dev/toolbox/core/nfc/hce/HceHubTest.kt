package dev.toolbox.core.nfc.hce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HceHubTest {
    private fun hex(s: String) = s.hexToByteArray()
    private fun HceHub.send(apdu: String) = process(hex(apdu)).toHexString().uppercase()

    private val file = hex("0010D1010C55046578616D706C652E636F6D")

    private fun HceHub.readAll() {
        assertEquals("9000", send("00A4040007D276000085010100"))
        assertEquals("9000", send("00A4000C02E104"))
        send("00B0000012")
    }

    @Test fun `without a file every command is not found`() {
        val hub = HceHub()
        assertFalse(hub.armed)
        assertEquals("6A82", hub.send("00A4040007D276000085010100"))
        assertEquals("6A82", hub.send("00B0000002"))
    }

    @Test fun `a full read after arming counts once`() {
        val hub = HceHub()
        hub.arm(file)
        assertTrue(hub.armed)
        hub.readAll()
        hub.send("00B0000012")
        assertEquals(1, hub.reads.value)
    }

    @Test fun `deactivation starts a new approach`() {
        val hub = HceHub()
        hub.arm(file)
        hub.readAll()
        hub.deactivated()
        assertEquals("6986", hub.send("00B0000002"))
        hub.readAll()
        assertEquals(2, hub.reads.value)
    }

    @Test fun `after disarming every command is not found again`() {
        val hub = HceHub()
        hub.arm(file)
        hub.disarm()
        assertEquals("6A82", hub.send("00A4040007D276000085010100"))
        hub.deactivated()
    }

    @Test fun `reads can be reset`() {
        val hub = HceHub()
        hub.arm(file)
        hub.readAll()
        hub.resetReads()
        assertEquals(0, hub.reads.value)
    }

    @Test fun `the armed file is a copy`() {
        val hub = HceHub()
        val mine = file.copyOf()
        hub.arm(mine)
        mine.fill(0)
        hub.send("00A4040007D276000085010100")
        hub.send("00A4000C02E104")
        assertEquals("00109000", hub.send("00B0000002"))
    }
}
