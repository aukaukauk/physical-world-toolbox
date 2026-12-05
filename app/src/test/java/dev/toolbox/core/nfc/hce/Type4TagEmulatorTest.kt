package dev.toolbox.core.nfc.hce

import org.junit.Assert.assertEquals
import org.junit.Test

class Type4TagEmulatorTest {
    private fun hex(s: String) = s.hexToByteArray()
    private fun ByteArray.text() = toHexString().uppercase()

    /** NDEF 文件：长度 0x0010 + 一条 https://example.com 的网址记录。 */
    private val file = hex("0010D1010C55046578616D706C652E636F6D")

    private var reads = 0
    private val tag = Type4TagEmulator(file) { reads++ }

    private fun send(apdu: String) = tag.process(hex(apdu)).text()

    private fun selectApp() = assertEquals("9000", send("00A4040007D276000085010100"))
    private fun selectNdef() = assertEquals("9000", send("00A4000C02E104"))

    @Test fun `the android reader sequence reads the capability container and the message`() {
        selectApp()
        assertEquals("9000", send("00A4000C02E103"))
        assertEquals("000F20003B00340406E104080000FF9000", send("00B000000F"))
        selectNdef()
        assertEquals("00109000", send("00B0000002"))
        assertEquals(0, reads)
        assertEquals("D1010C55046578616D706C652E636F6D9000", send("00B0000210"))
        assertEquals(1, reads)
    }

    @Test fun `selecting a file before the application is refused`() {
        assertEquals("6985", send("00A4000C02E103"))
    }

    @Test fun `another application id is not found`() {
        assertEquals("6A82", send("00A4040007A000000003101000"))
    }

    @Test fun `another application id deselects ours`() {
        selectApp()
        assertEquals("6A82", send("00A4040007A000000003101000"))
        assertEquals("6985", send("00A4000C02E104"))
    }

    @Test fun `an unknown file is not found`() {
        selectApp()
        assertEquals("6A82", send("00A4000C02E105"))
    }

    @Test fun `select with a length that does not match lc is refused`() {
        assertEquals("6700", send("00A4040007D27600008501"))
        assertEquals("6700", send("00A4040007D27600008501010000"))
        assertEquals("6700", send("00A40400"))
    }

    @Test fun `p2 of a select is not checked`() {
        assertEquals("9000", send("00A4040007D2760000850101"))
        assertEquals("9000", send("00A4000002E104"))
    }

    @Test fun `reading without a selected file is refused`() {
        assertEquals("6986", send("00B0000002"))
        selectApp()
        assertEquals("6986", send("00B0000002"))
    }

    @Test fun `an offset past the end is refused`() {
        selectApp()
        selectNdef()
        assertEquals("6B00", send("00B0001302"))
    }

    @Test fun `reading at the end gives nothing and does not count`() {
        selectApp()
        selectNdef()
        assertEquals("9000", send("00B0001210"))
        assertEquals(0, reads)
    }

    @Test fun `le of zero or no le reads the whole file`() {
        selectApp()
        selectNdef()
        assertEquals(file.text() + "9000", send("00B0000000"))
        assertEquals(file.text() + "9000", send("00B00000"))
    }

    @Test fun `reading the whole file at once counts as a read`() {
        selectApp()
        selectNdef()
        send("00B0000012")
        assertEquals(1, reads)
    }

    @Test fun `reading the capability container to its end does not count`() {
        selectApp()
        send("00A4000C02E103")
        send("00B000000F")
        assertEquals(0, reads)
    }

    @Test fun `writes are refused`() {
        selectApp()
        selectNdef()
        assertEquals("6982", send("00D60000020000"))
    }

    @Test fun `unknown instruction and class`() {
        assertEquals("6D00", send("00CA000000"))
        assertEquals("6E00", send("80A4040007D276000085010100"))
    }

    @Test fun `too short a command`() {
        assertEquals("6700", send("00A404"))
    }

    @Test fun `reset clears the selection`() {
        selectApp()
        selectNdef()
        tag.reset()
        assertEquals("6986", send("00B0000002"))
    }

    @Test fun `one approach counts once and a new approach counts again`() {
        selectApp()
        selectNdef()
        send("00B0000012")
        send("00B0000002")
        send("00B0000210")
        assertEquals(1, reads)
        tag.reset()
        selectApp()
        selectNdef()
        send("00B0000012")
        assertEquals(2, reads)
    }

    @Test fun `the capability container advertises the size limit`() {
        val cc = CC_FILE
        assertEquals(15, cc.size)
        assertEquals(NDEF_FILE_MAX_BYTES, ((cc[11].toInt() and 0xFF) shl 8) or (cc[12].toInt() and 0xFF))
    }
}
