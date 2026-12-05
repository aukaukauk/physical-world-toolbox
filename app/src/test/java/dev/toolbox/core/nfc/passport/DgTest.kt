package dev.toolbox.core.nfc.passport

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DgTest {
    private val today = LocalDate.of(2026, 12, 5)

    @Test fun `DG1 unwraps the MRZ and splits it`() {
        assertEquals("615B5F1F58", dg1Bytes(MrzTest.SAMPLE).copyOf(5).toHexString().uppercase())
        val dg1 = parseDg1(dg1Bytes(MrzTest.SAMPLE), today)!!
        assertEquals(MrzTest.SAMPLE, dg1.mrz)
        assertEquals(2, dg1.lines.size)
        assertEquals("ERIKSSON", dg1.fields!!.surname)
        assertEquals("L898902C3", dg1.fields.number)
    }

    @Test fun `a card layout keeps only the lines`() {
        val text = "I<UTOD231458907".padEnd(30, '<') + "7408122F1204159UTO".padEnd(29, '<') + "6" + "ERIKSSON<<ANNA<MARIA".padEnd(30, '<')
        val dg1 = parseDg1(dg1Bytes(text), today)!!
        assertNull(dg1.fields)
        assertEquals(3, dg1.lines.size)
    }

    @Test fun `DG1 without an MRZ is not parsed`() {
        assertNull(parseDg1("61035F1F00".hexToByteArray(), today))
        assertNull(parseDg1("6203010203".hexToByteArray(), today))
        assertNull(parseDg1("615B".hexToByteArray(), today))
    }

    @Test fun `the first JPEG marker locates the photo`() {
        val dg2 = "7582000A" + "7F61" + "0102" + "FFD8FFE000104A46"
        assertEquals(FaceImage(FaceImageFormat.JPEG, 8), findFaceImage(dg2.hexToByteArray()))
    }

    @Test fun `JPEG 2000 file and codestream markers are recognised`() {
        val jp2 = "0102030000000C6A5020200D0A870A0000"
        assertEquals(FaceImage(FaceImageFormat.JP2, 3), findFaceImage(jp2.hexToByteArray()))
        val j2k = "0102FF4FFF51002F"
        assertEquals(FaceImage(FaceImageFormat.J2K, 2), findFaceImage(j2k.hexToByteArray()))
    }

    @Test fun `the earliest marker wins`() {
        val both = "00FF4FFF51FFD8FF"
        assertEquals(FaceImageFormat.J2K, findFaceImage(both.hexToByteArray())!!.format)
        assertNotNull(findFaceImage("FFD8FF".hexToByteArray()))
    }

    @Test fun `no marker means no photo`() {
        assertNull(findFaceImage("7582000401020304".hexToByteArray()))
        assertNull(findFaceImage(ByteArray(0)))
    }

    companion object {
        fun dg1Bytes(mrz: String): ByteArray {
            val text = mrz.toByteArray(Charsets.US_ASCII)
            return Der.tlv(0x61, Der.tlv(0x5F1F, text))
        }
    }
}
